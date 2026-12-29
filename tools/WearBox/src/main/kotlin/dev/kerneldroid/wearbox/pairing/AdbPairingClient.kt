// Wearhyst adaptation of WearBox, Copyright (c) 2026 WearBox contributors (Apache-2.0).
package dev.kerneldroid.wearbox.pairing

import android.util.Log
import dev.kerneldroid.wearbox.adb.AdbIdentity
import dev.kerneldroid.wearbox.adb.AdbPublicKey
import dev.kerneldroid.wearbox.adb.AdbTls
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import java.util.Arrays
import javax.net.ssl.SSLSocket

private const val TAG = "WearBox-Pairing"
private const val CONNECT_TIMEOUT_MS = 5000
private const val READ_TIMEOUT_MS = 10000

private val CLIENT_NAME: ByteArray = "adb pair client\u0000".toByteArray(Charsets.UTF_8)
private val SERVER_NAME: ByteArray = "adb pair server\u0000".toByteArray(Charsets.UTF_8)
private val PAIRING_AUTH_INFO: ByteArray = "adb pairing_auth aes-128-gcm key".toByteArray(Charsets.UTF_8)
private const val HKDF_KEY_LENGTH = 16

class AdbPairingClient(private val identity: AdbIdentity) {
    private val publicKey: java.security.interfaces.RSAPublicKey = identity.publicKey
    private val sslContext = AdbTls.newSslContext(identity.privateKey, identity.certificate)

    suspend fun pair(host: String, port: Int, pairingCode: String): PairingResult = withContext(Dispatchers.IO) {
        val codeBytes = pairingCode.trim().toByteArray(Charsets.UTF_8)
        var spake: Spake25519? = null
        var sslSocket: SSLSocket? = null
        var rawSocket: Socket? = null
        var exportedSecret: ByteArray? = null
        var boundPassword: ByteArray? = null
        var sharedSecret: ByteArray? = null
        var encryptionKey: ByteArray? = null

        Log.i(TAG, "==> [1/6] Opening TCP connection to $host:$port...")
        try {
            rawSocket = Socket()
            rawSocket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            rawSocket.tcpNoDelay = true
            rawSocket.soTimeout = READ_TIMEOUT_MS

            Log.i(TAG, "==> [2/6] Starting TLS 1.3 Handshake...")
            sslSocket = sslContext.socketFactory.createSocket(rawSocket, host, port, true) as SSLSocket
            sslSocket.soTimeout = READ_TIMEOUT_MS
            sslSocket.startHandshake()
            Log.i(TAG, "TLS Handshake OK. Protocol: ${sslSocket.session.protocol}, Cipher: ${sslSocket.session.cipherSuite}")

            Log.i(TAG, "==> [3/6] Exporting TLS keying material (SPAKE2 password binding)...")
            val exported = AdbTls.exportKeyingMaterial(sslSocket, AdbTls.EXPORT_KEY_SIZE).also { exportedSecret=it }
            val password = ByteArray(codeBytes.size + exported.size).also { boundPassword=it }
            System.arraycopy(codeBytes, 0, password, 0, codeBytes.size)
            System.arraycopy(exported, 0, password, codeBytes.size, exported.size)

            Log.i(TAG, "==> [4/6] Initializing SPAKE25519 exchange as Alice...")
            val ctx = Spake25519(Spake25519.Role.ALICE, CLIENT_NAME, SERVER_NAME)
            spake = ctx
            val myMsg = ctx.generateMessage(password)

            val input = DataInputStream(sslSocket.inputStream)
            val output = DataOutputStream(sslSocket.outputStream)

            Log.d(TAG, "Sending SPAKE2_MSG (${myMsg.size} bytes)...")
            writeHeader(output, PairingPacket.SPAKE2_MSG, myMsg.size)
            output.write(myMsg)
            output.flush()

            Log.d(TAG, "Waiting for SPAKE2_MSG from watch...")
            val theirHeader = readHeader(input)
                ?: return@withContext PairingResult.failure("Invalid packet header from server").also {
                    Log.e(TAG, "Handshake failed: Received empty or invalid packet header from watch.")
                }

            if (theirHeader.type != PairingPacket.SPAKE2_MSG) {
                val errorMsg = "Expected SPAKE2_MSG (type 0), got type ${theirHeader.type}"
                Log.e(TAG, errorMsg)
                return@withContext PairingResult.failure(errorMsg)
            }
            if (theirHeader.payloadSize != Spake25519.MSG_SIZE) {
                val errorMsg = "SPAKE2_MSG payload size mismatch: expected ${Spake25519.MSG_SIZE}, got ${theirHeader.payloadSize}"
                Log.e(TAG, errorMsg)
                return@withContext PairingResult.failure(errorMsg)
            }

            val theirMsg = ByteArray(theirHeader.payloadSize).also { input.readFully(it) }
            val keyMaterial = ctx.processMessage(theirMsg)
                ?: return@withContext PairingResult.failure("SPAKE25519 computation failed (wrong pairing code?)").also {
                    Log.e(TAG, "SPAKE25519 key derivation failed! Incorrect pairing code.")
                }

            Log.i(TAG, "==> [5/6] Deriving AES-128-GCM keys via HKDF...")
            sharedSecret=keyMaterial
            val aesKey = PairingCrypto.hkdfSha256(keyMaterial, PAIRING_AUTH_INFO, HKDF_KEY_LENGTH).also { encryptionKey=it }

            Log.i(TAG, "==> [6/6] Encrypting and sending client PeerInfo...")
            val peerInfo = ByteBuffer.allocate(PairingPacket.PeerInfo.MAX_PEER_INFO_SIZE).order(ByteOrder.BIG_ENDIAN)
            peerInfo.put(PairingPacket.PeerInfo.ADB_RSA_PUB_KEY)
            peerInfo.put(AdbPublicKey.encodePeerInfoPayload(publicKey, identity.deviceName))
            val encryptedPeerInfo = PairingCrypto.aes128GcmEncrypt(aesKey, PairingCrypto.nonce(0), peerInfo.array())

            writeHeader(output, PairingPacket.PEER_INFO, encryptedPeerInfo.size)
            output.write(encryptedPeerInfo)
            output.flush()

            Log.d(TAG, "Waiting for watch PeerInfo response...")
            val peerHeader = readHeader(input)
                ?: return@withContext PairingResult.failure("Null PeerInfo header from server").also {
                    Log.e(TAG, "PeerInfo header is null")
                }

            if (peerHeader.type != PairingPacket.PEER_INFO) {
                val errorMsg = "Expected PEER_INFO (type 1), got ${peerHeader.type}"
                Log.e(TAG, errorMsg)
                return@withContext PairingResult.failure(errorMsg)
            }

            if(peerHeader.payloadSize != PairingPacket.PeerInfo.MAX_PEER_INFO_SIZE + 16)
                return@withContext PairingResult.failure("Invalid encrypted PeerInfo length")
            val theirEncrypted = ByteArray(peerHeader.payloadSize).also { input.readFully(it) }
            val decrypted = PairingCrypto.aes128GcmDecrypt(aesKey, PairingCrypto.nonce(0), theirEncrypted)
                ?: return@withContext PairingResult.failure("PeerInfo decryption/tag verification failed").also {
                    Log.e(TAG, "Failed to decrypt watch PeerInfo!")
                }

            if(decrypted.size != PairingPacket.PeerInfo.MAX_PEER_INFO_SIZE)
                return@withContext PairingResult.failure("Invalid PeerInfo length")
            val theirPeerInfo = PairingPacket.PeerInfo.readFrom(ByteBuffer.wrap(decrypted))
            val deviceGuid = parseDeviceGuid(theirPeerInfo)
                ?: return@withContext PairingResult.failure("Invalid paired device identity")
            PairingResult.success(peerDeviceGuid = deviceGuid)
        } catch(e:CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.e(TAG, "Socket / IO Exception during pairing to $host:$port -> ${e.message}", e)
            PairingResult.failure("IO Error: ${e.message}")
        } catch (e: GeneralSecurityException) {
            Log.e(TAG, "Crypto / TLS Exception during pairing -> ${e.message}", e)
            PairingResult.failure("Crypto Error: ${e.message}")
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error during pairing -> ${e.message}", e)
            PairingResult.failure("Error: ${e.message}")
        } finally {
            runCatching { spake?.destroy() }
            runCatching { sslSocket?.close() }
            runCatching { rawSocket?.close() }
            listOf(exportedSecret,boundPassword,sharedSecret,encryptionKey).forEach { it?.fill(0) }
            Arrays.fill(codeBytes, 0)
        }
    }

    private fun writeHeader(output: DataOutputStream, type: Byte, payloadSize: Int) {
        val buffer = ByteBuffer.allocate(PairingPacket.HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)
        PairingPacket.Header(PairingPacket.CURRENT_HEADER_VERSION, type, payloadSize).writeTo(buffer)
        output.write(buffer.array())
    }

    private fun readHeader(input: DataInputStream): PairingPacket.Header? {
        val bytes = ByteArray(PairingPacket.HEADER_SIZE)
        input.readFully(bytes)
        return PairingPacket.Header.readFrom(ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN))
    }

    private fun parseDeviceGuid(peerInfo: PairingPacket.PeerInfo): String? {
        if (peerInfo.type != PairingPacket.PeerInfo.ADB_DEVICE_GUID) return null
        val data = peerInfo.dataBytes
        val nulIndex = data.indexOf(0)
        val length = if (nulIndex == -1) data.size else nulIndex
        return String(data, 0, length, Charsets.UTF_8).takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,100}")) }
    }
}