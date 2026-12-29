// Wearhyst adaptation of WearBox, Copyright (c) 2026 WearBox contributors (Apache-2.0).
package dev.kerneldroid.wearbox.adb

import android.util.Log
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val TAG = "WearBox-Sync"

class AdbSyncException(message: String, val remoteFailure: Boolean = false) : IOException(message)

class AdbSync(private val connection: AdbConnection) {

    private class ChannelInputStream(private val channel: AdbConnection.Channel) : InputStream() {
        private var currentBuffer: ByteArray? = null
        private var bufferOffset = 0

        override fun read(): Int {
            val single = ByteArray(1)
            val n = read(single, 0, 1)
            return if (n > 0) single[0].toInt() and 0xFF else -1
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (currentBuffer == null || bufferOffset >= currentBuffer!!.size) {
                // A CLSE may arrive after the final OKAY/DONE packet, before
                // the consumer drains it. receive() preserves queued data.
                val msg = channel.receive(30_000) ?: return -1
                if (msg.data.isNotEmpty()) {
                    currentBuffer = msg.data
                    bufferOffset = 0
                }
            }
            val available = currentBuffer!!.size - bufferOffset
            val bytesToRead = minOf(len, available)
            System.arraycopy(currentBuffer!!, bufferOffset, b, off, bytesToRead)
            bufferOffset += bytesToRead
            return bytesToRead
        }

        fun readFully(b: ByteArray, off: Int = 0, len: Int = b.size) {
            var read = 0
            while (read < len) {
                val n = read(b, off + read, len - read)
                if (n < 0) throw EOFException("Unexpected EOF while reading sync stream")
                read += n
            }
        }

        fun readIntLe(): Int {
            val buf = ByteArray(4)
            readFully(buf)
            return ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).int
        }

        fun readString(length: Int): String {
            require(length in 0..65536)
            val buf = ByteArray(length)
            readFully(buf)
            return String(buf, Charsets.UTF_8)
        }
    }

    fun pull(remotePath: String, output: OutputStream) {
        Log.i(TAG, "Pulling remote file: $remotePath")
        val channel = connection.openChannel("sync:")
        if (!channel.awaitOpen(5000)) {
            channel.closeChannel()
            throw IOException("adbd rejected sync service")
        }

        try {
            val pathBytes = remotePath.toByteArray(Charsets.UTF_8)
            val header = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            header.putInt(AdbWire.ID_RECV)
            header.putInt(pathBytes.size)
            channel.write(header.array() + pathBytes)

            val stream = ChannelInputStream(channel)
            val chunkBuffer = ByteArray(64 * 1024)

            while (true) {
                val id = stream.readString(4)
                val arg = stream.readIntLe()

                when (id) {
                    "DATA" -> {
                        var remaining = arg
                        while (remaining > 0) {
                            val toRead = minOf(remaining, chunkBuffer.size)
                            stream.readFully(chunkBuffer, 0, toRead)
                            output.write(chunkBuffer, 0, toRead)
                            remaining -= toRead
                        }
                    }
                    "DONE" -> {
                        Log.i(TAG, "Pull completed successfully: $remotePath")
                        break
                    }
                    "FAIL" -> {
                        val message = stream.readString(arg)
                        Log.e(TAG, "Pull failed from watch: $message")
                        throw AdbSyncException("Remote pull failed: $message", remoteFailure = true)
                    }
                    else -> throw IOException("Unexpected sync response id: $id")
                }
            }
            output.flush()
        } finally {
            channel.closeChannel()
        }
    }

    fun push(remotePath: String, input: InputStream, totalSize: Long = -1) {
        Log.i(TAG, "Pushing file to: $remotePath (size=$totalSize)")
        val channel = connection.openChannel("sync:")
        if (!channel.awaitOpen(5000)) {
            channel.closeChannel()
            throw IOException("adbd rejected sync service")
        }

        try {
            val spec = "$remotePath,33188".toByteArray(Charsets.UTF_8)
            val sendHeader = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            sendHeader.put("SEND".toByteArray(Charsets.US_ASCII))
            sendHeader.putInt(spec.size)
            channel.write(sendHeader.array() + spec)

            val buffer = ByteArray(minOf(65536,connection.maxData-8))
            var read: Int
            while (input.read(buffer).also { read = it } > 0) {
                val dataHeader = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                dataHeader.put("DATA".toByteArray(Charsets.US_ASCII))
                dataHeader.putInt(read)
                channel.write(dataHeader.array() + buffer.copyOf(read))
            }

            val doneHeader = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            doneHeader.put("DONE".toByteArray(Charsets.US_ASCII))
            doneHeader.putInt((System.currentTimeMillis() / 1000).toInt())
            channel.write(doneHeader.array())

            val stream = ChannelInputStream(channel)
            val id = stream.readString(4)
            val arg = stream.readIntLe()

            if (id == "FAIL") {
                val msg = stream.readString(arg)
                throw AdbSyncException("Push failed: $msg", remoteFailure = true)
            } else if (id != "OKAY") {
                throw IOException("Unexpected sync push response: $id")
            }
            Log.i(TAG, "Push completed successfully: $remotePath")
        } finally {
            channel.closeChannel()
        }
    }
}