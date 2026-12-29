// Wearhyst adaptation of WearBox, Copyright (c) 2026 WearBox contributors (Apache-2.0).
package dev.kerneldroid.wearbox.adb

import android.util.Log
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.CountDownLatch
import javax.net.ssl.SSLSocket

private const val TAG = "WearBox-ADB"

class AdbConnection private constructor(
    private val identity: AdbIdentity,
    private var socket: Socket,
    private var input: InputStream,
    private var output: OutputStream,
    private val onDisconnected: (() -> Unit)? = null,
) {
    var maxData: Int = MAX_DATA
        private set

    private val writeLock = Any()
    private val nextLocalId = AtomicInteger(1)
    private val channels = ConcurrentHashMap<Int, Channel>()
    private val closed = AtomicBoolean(false)

    val isConnected: Boolean
        get() = !closed.get() && socket.isConnected && !socket.isClosed

    fun readerLoop() {
        Log.d(TAG, "Reader loop running.")
        try {
            while (!closed.get()) {
                val message = AdbWire.read(input) ?: break
                when (message.command) {
                    AdbWire.A_OKAY, AdbWire.A_WRTE, AdbWire.A_CLSE -> {
                        val localId = message.arg1
                        val channel = channels[localId]
                        if (channel != null) {
                            channel.onMessage(message)
                        } else {
                            Log.w(TAG, "Received ${message.tag} for unknown localId=$localId (arg0=${message.arg0})")
                        }
                    }
                    else -> Log.d(TAG, "Unhandled command in readerLoop: ${message.tag}")
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Reader loop closed: ${e.javaClass.simpleName}")
        } finally {
            closeInternal(notify = true)
        }
    }

    fun openChannel(service: String): Channel {
        check(isConnected) { "ADB connection closed" }
        val bytes = service.toByteArray(Charsets.UTF_8) + 0
        require(bytes.size <= maxData)
        val localId = nextLocalId.getAndIncrement()
        require(localId > 0)
        val channel = Channel(localId)
        channels[localId] = channel
        try {
            send(AdbWire.A_OPEN, localId, 0, bytes)
        } catch(e: Exception) {
            channel.onClosed()
            throw e
        }
        return channel
    }

    internal fun send(command: Int, arg0: Int, arg1: Int, data: ByteArray) {
        try {
            synchronized(writeLock) {
                check(!closed.get()) { "ADB connection closed" }
                require(data.size <= AdbWire.MAX_PAYLOAD)
                AdbWire.write(output, command, arg0, arg1, data)
            }
        } catch (e: IOException) {
            closeInternal(notify = true)
            throw e
        }
    }

    fun close() = closeInternal(notify = false)

    private fun closeInternal(notify: Boolean) {
        if (!closed.compareAndSet(false,true)) return
        channels.values.forEach { it.onClosed() }
        channels.clear()
        runCatching { socket.close() }
        if (notify) onDisconnected?.invoke()
    }

    inner class Channel internal constructor(val localId: Int) {
        private val queue = ArrayBlockingQueue<AdbWire.Message>(64)
        private val opened = CountDownLatch(1)
        @Volatile var remoteId: Int? = null
            private set
        private val channelClosed = AtomicBoolean(false)
        val isChannelClosed get() = channelClosed.get()
        private val waitingAck = AtomicBoolean(false)
        private val writable = java.util.concurrent.Semaphore(1)

        internal fun onMessage(message: AdbWire.Message) {
            if (isChannelClosed) return
            when (message.command) {
                AdbWire.A_OKAY -> {
                    if (remoteId == null) {
                        require(message.arg0 > 0) { "Invalid ADB channel ID" }
                        remoteId = message.arg0
                        opened.countDown()
                    } else {
                        require(message.arg0 == remoteId) { "Wrong ADB channel" }
                        if (waitingAck.compareAndSet(true,false)) writable.release()
                    }
                }
                AdbWire.A_WRTE -> {
                    require(remoteId != null && message.arg0 == remoteId) { "Wrong ADB channel" }
                    // Delay the ACK until the consumer actually drains the packet.
                    // Never silently drop bytes in a saturated queue.
                    if (!queue.offer(message)) throw IOException("ADB channel receive queue overflow")
                }
                AdbWire.A_CLSE -> {
                    remoteId?.let { remote ->
                        if (message.arg0 == remote && !closed.get())
                            runCatching { send(AdbWire.A_CLSE, localId, remote, ByteArray(0)) }
                    }
                    onClosed()
                }
            }
        }

        internal fun onClosed() {
            if (!channelClosed.compareAndSet(false,true)) return
            channels.remove(localId)
            opened.countDown()
            writable.release()
            queue.offer(CLOSE_SENTINEL)
        }

        fun awaitOpen(timeoutMillis: Long = 5000): Boolean =
            opened.await(timeoutMillis,TimeUnit.MILLISECONDS) && remoteId != null && !isChannelClosed

        /** Drain already received payloads before observing the close sentinel. */
        fun receive(timeoutMillis: Long): AdbWire.Message? {
            val message = if(isChannelClosed) queue.poll() else queue.poll(timeoutMillis,TimeUnit.MILLISECONDS)
            if (message === CLOSE_SENTINEL || message == null) return null
            if (!isChannelClosed && !closed.get() && message.command == AdbWire.A_WRTE) {
                remoteId?.let { send(AdbWire.A_OKAY,localId,it,ByteArray(0)) }
            }
            return message
        }

        fun write(data: ByteArray) {
            val remote = requireNotNull(remoteId)
            require(data.size <= maxData)
            if (!writable.tryAcquire(20,TimeUnit.SECONDS)) throw IOException("ADB channel write timed out")
            check(!isChannelClosed)
            check(waitingAck.compareAndSet(false,true))
            send(AdbWire.A_WRTE,localId,remote,data)
        }

        fun closeChannel() {
            val remote = remoteId
            if(!channelClosed.compareAndSet(false,true))return
            channels.remove(localId)
            opened.countDown();writable.release();queue.offer(CLOSE_SENTINEL)
            if(remote != null && !closed.get())
                runCatching { send(AdbWire.A_CLSE,localId,remote,ByteArray(0)) }
        }
    }

    companion object {
        private val CLOSE_SENTINEL = AdbWire.Message(0, 0, 0, ByteArray(0))
        private const val MAX_DATA = 256 * 1024
        private const val CONNECT_TIMEOUT_MS = 5000L
        private const val A_STLS_COMMAND = 0x534C5453

        fun connect(
            identity: AdbIdentity,
            host: String,
            port: Int,
            onDisconnected: (() -> Unit)? = null,
        ): AdbConnection {
            Log.i(TAG, "Connecting TCP socket to $host:$port...")
            val raw = Socket()
            try {
                raw.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS.toInt())
                raw.tcpNoDelay = true
                raw.keepAlive = true
                raw.soTimeout = 10000
            } catch(t: Throwable) {
                runCatching {raw.close()}
                throw t
            }

            val connection = AdbConnection(
                identity = identity,
                socket = raw,
                input = raw.getInputStream(),
                output = raw.getOutputStream(),
                onDisconnected = onDisconnected,
            )
            try {
                connection.performConnectHandshake(host, port)
            } catch (t: Throwable) {
                Log.e(TAG, "Handshake failed -> ${t.message}", t)
                connection.close()
                throw t
            }
            // Handshake is done. The reader loop must block on reads indefinitely; a non-zero
            // soTimeout would raise SocketTimeoutException after [soTimeout]ms of idle traffic and
            // tear down a perfectly healthy connection. Liveness is handled by the caller's
            // watchdog, not by an idle read timeout.
            connection.socket.soTimeout = 0
            Thread(connection::readerLoop, "adb-reader").apply { isDaemon = true }.start()
            return connection
        }

        private fun AdbConnection.performConnectHandshake(host: String, port: Int) {
            val banner = "host::features=shell_v2,cmd\u0000".toByteArray(Charsets.UTF_8)
            Log.i(TAG, "Sending CNXN packet...")
            send(AdbWire.A_CNXN, AdbWire.A_VERSION, MAX_DATA, banner)

            var message = AdbWire.read(input) ?: throw EOFException("Connection closed by peer")
            Log.d(TAG, "Received initial response: ${message.tag}")

            require(message.command == A_STLS_COMMAND) { "Wireless debugging requires TLS" }
            run {
                Log.i(TAG, "Device requested STLS. Upgrading socket to TLS 1.3...")
                send(A_STLS_COMMAND, 0x01000000, 0, ByteArray(0))

                val sslContext = AdbTls.newSslContext(identity.privateKey, identity.certificate)
                val sslSocket = sslContext.socketFactory.createSocket(socket, host, port, true) as SSLSocket
                sslSocket.soTimeout = 10000
                sslSocket.keepAlive = true
                sslSocket.startHandshake()

                this.socket = sslSocket
                this.input = sslSocket.inputStream
                this.output = sslSocket.outputStream
                Log.i(TAG, "TLS 1.3 Upgrade complete.")

                message = AdbWire.read(input) ?: throw EOFException("Connection closed after TLS upgrade")
            }

            var signed = false
            while (true) {
                when (message.command) {
                    AdbWire.A_CNXN -> {
                        maxData = minOf(MAX_DATA, message.arg1.coerceIn(1024, MAX_DATA))
                        Log.i(TAG, "ADB Connection established! MaxData=$maxData")
                        return
                    }
                    AdbWire.A_AUTH -> when (message.arg0) {
                        AdbWire.ADB_AUTH_TOKEN -> {
                            // The modern wireless port normally authenticates via TLS.
                            // If a firmware also issues an AUTH token, use the paired key;
                            // never announce another key or fall back to unencrypted ADB.
                            if(signed) throw IOException("Paired key rejected; pair again")
                            val signature = identity.signToken(message.data)
                            send(AdbWire.A_AUTH,AdbWire.ADB_AUTH_SIGNATURE,0,signature)
                            signed = true
                            message = AdbWire.read(input) ?: throw EOFException("Connection closed during AUTH")
                        }
                        else -> throw IOException("Unexpected AUTH arg0 ${message.arg0}")
                    }
                    else -> throw IOException("Unexpected message ${message.tag} during handshake")
                }
            }
        }
    }
}