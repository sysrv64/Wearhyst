// SPDX-License-Identifier: Apache-2.0
// Host-only integration: ephemeral TLS server, actual WearBox entry points, no physical watch.
package dev.kerneldroid.wearbox.qa

import dev.kerneldroid.wearbox.adb.*
import dev.kerneldroid.wearbox.pairing.*
import kotlinx.coroutines.runBlocking
import org.conscrypt.Conscrypt
import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyStore
import java.security.SecureRandom
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.spec.RSAPublicKeySpec
import java.math.BigInteger
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.net.ssl.*

private fun serverContext(identity:AdbIdentity, trustedClient:AdbIdentity):SSLContext {
    val pass=charArrayOf('x')
    val store=KeyStore.getInstance("PKCS12").apply{
        load(null,null);setKeyEntry("ephemeral",identity.privateKey,pass,arrayOf(identity.certificate))
    }
    val keys=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply{init(store,pass)}
    pass.fill(' ')
    val trust=object:X509TrustManager {
        override fun getAcceptedIssuers():Array<X509Certificate> = arrayOf(trustedClient.certificate)
        override fun checkServerTrusted(chain:Array<out X509Certificate>,authType:String){}
        override fun checkClientTrusted(chain:Array<out X509Certificate>,authType:String){
            require(chain.isNotEmpty() && chain[0].publicKey==trustedClient.certificate.publicKey)
        }
    }
    return SSLContext.getInstance("TLSv1.3",Conscrypt.newProvider()).apply{
        init(keys.keyManagers,arrayOf<TrustManager>(trust),SecureRandom())
    }
}

private fun frame(kind:Int,payload:ByteArray)=ByteBuffer.allocate(5+payload.size)
    .order(ByteOrder.LITTLE_ENDIAN).put(kind.toByte()).putInt(payload.size).put(payload).array()

class LoopbackTest {
    @Test fun actualTlsAdbClientDrainsSplitFramesAndReportsLossOnce() {
        val clientKey=AdbIdentity.generate()
        val serverKey=AdbIdentity.generate()
        val context=serverContext(serverKey,clientKey)
        val executor=Executors.newSingleThreadExecutor()
        val server=ServerSocket(0,1,InetAddress.getLoopbackAddress())
        val closed=CountDownLatch(1)
        val losses=AtomicInteger()
        try {
            val future=executor.submit {
                server.accept().use { raw ->
                    raw.soTimeout=5000
                    val initial=AdbWire.read(raw.getInputStream())!!
                    check(initial.command==AdbWire.A_CNXN)
                    AdbWire.write(raw.getOutputStream(),0x534c5453,0x01000000,0,ByteArray(0))
                    check(AdbWire.read(raw.getInputStream())!!.command==0x534c5453)
                    val ssl=context.socketFactory.createSocket(raw,"localhost",server.localPort,true) as SSLSocket
                    ssl.useClientMode=false;ssl.needClientAuth=true;ssl.soTimeout=5000
                    ssl.startHandshake()
                    ssl.use {
                        val input=ssl.inputStream;val output=ssl.outputStream
                        AdbWire.write(output,AdbWire.A_CNXN,AdbWire.A_VERSION,65536,"device::features=shell_v2\u0000".toByteArray())
                        val open=AdbWire.read(input)!!
                        check(open.command==AdbWire.A_OPEN)
                        val hostId=open.arg0
                        AdbWire.write(output,AdbWire.A_OKAY,42,hostId,ByteArray(0))
                        val wire=frame(1,"GW7 часы".toByteArray())+frame(2,"warning".toByteArray())+frame(3,byteArrayOf(0))
                        for(byte in wire){
                            AdbWire.write(output,AdbWire.A_WRTE,42,hostId,byteArrayOf(byte))
                            val ack=AdbWire.read(input)!!
                            check(ack.command==AdbWire.A_OKAY && ack.arg0==hostId && ack.arg1==42)
                        }
                        // The host must close the shell channel, not the transport.
                        val close=AdbWire.read(input)!!
                        check(close.command==AdbWire.A_CLSE)
                        // Close the transport from the remote peer; the reader must notify once.
                    }
                }
            }
            val client=AdbConnection.connect(clientKey,"127.0.0.1",server.localPort){
                losses.incrementAndGet();closed.countDown()
            }
            val result=AdbShell(client).shell("echo real stream")
            assertEquals(ShellResult("GW7 часы","warning",0),result)
            future.get(10,TimeUnit.SECONDS)
            assertTrue(closed.await(10,TimeUnit.SECONDS))
            assertFalse(client.isConnected)
            client.close()
            assertEquals(1,losses.get())
        } finally {
            server.close();executor.shutdownNow()
        }
    }

    @Test fun pairingClientAcceptsGoodCodeAndRejectsWrongOrMalformedPeerInfo() {
        for((code,validPeer,expected) in listOf(
            Triple("482719",true,true),Triple("000000",true,false),Triple("482719",false,false)
        )) {
            val client=AdbIdentity.generate()
            val serverKey=AdbIdentity.generate()
            val context=serverContext(serverKey,client)
            val server=context.serverSocketFactory.createServerSocket(0,1,InetAddress.getLoopbackAddress()) as SSLServerSocket
            server.needClientAuth=true
            val executor=Executors.newSingleThreadExecutor()
            try {
                val future=executor.submit {
                    val ssl=server.accept() as SSLSocket
                    ssl.soTimeout=5000
                    ssl.use {
                        ssl.startHandshake()
                        val exporter=Conscrypt.exportKeyingMaterial(ssl,"adb-label\u0000",null,64)!!
                        val input=DataInputStream(ssl.inputStream);val output=DataOutputStream(ssl.outputStream)
                        fun read(expectedType:Int,max:Int):ByteArray {
                            check(input.readUnsignedByte()==1 && input.readUnsignedByte()==expectedType)
                            val n=input.readInt();check(n in 1..max)
                            return ByteArray(n).also(input::readFully)
                        }
                        fun send(type:Int,data:ByteArray){
                            output.writeByte(1);output.writeByte(type);output.writeInt(data.size)
                            output.write(data);output.flush()
                        }
                        val bob=Spake25519(Spake25519.Role.BOB,"adb pair server\u0000".toByteArray(),"adb pair client\u0000".toByteArray())
                        try {
                            val peer=read(0,32)
                            send(0,bob.generateMessage("482719".toByteArray()+exporter))
                            val material=bob.processMessage(peer)!!
                            val key=PairingCrypto.hkdfSha256(material,"adb pairing_auth aes-128-gcm key".toByteArray(),16)
                            val encrypted=read(1,16384)
                            val clear=PairingCrypto.aes128GcmDecrypt(key,PairingCrypto.nonce(0),encrypted)
                            if(code=="482719") {
                                check(clear!=null && clear.size==8192 && clear[0]==0.toByte())
                                val keyPayload=AdbPublicKey.encodePeerInfoPayload(client.publicKey,client.deviceName)
                                check(clear.copyOfRange(1,1+keyPayload.size).contentEquals(keyPayload))
                            }else check(clear==null)
                            val info=ByteArray(8192)
                            info[0]=if(validPeer)1 else 0
                            "testserial42".toByteArray().copyInto(info,1)
                            send(1,PairingCrypto.aes128GcmEncrypt(key,PairingCrypto.nonce(0),info))
                            key.fill(0)
                        } finally {bob.destroy();exporter.fill(0)}
                    }
                }
                val result=runBlocking { AdbPairingClient(client).pair("127.0.0.1",server.localPort,code) }
                assertEquals("Pair result: ${result.message}",expected,result.success)
                if(expected)assertEquals("testserial42",result.peerDeviceGuid)
                future.get(10,TimeUnit.SECONDS)
            } finally {server.close();executor.shutdownNow()}
        }
    }

    @Test fun adbPublicKeyBytesMatchOfficialPlatformTools() {
        val adb=System.getenv("WEARHYST_ADB") ?: return // Set for the independent oracle.
        val directory=kotlin.io.path.createTempDirectory("wearhyst-keytest").toFile()
        val key=File(directory,"ephemeral")
        try {
            val process=ProcessBuilder(adb,"keygen",key.absolutePath).redirectErrorStream(true).start()
            assertTrue(process.waitFor(10,TimeUnit.SECONDS))
            assertEquals(0,process.exitValue())
            val bytes=Base64.getDecoder().decode(File(directory,"ephemeral.pub").readText().substringBefore(' '))
            val buffer=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            buffer.position(8)
            val n=BigInteger(1,ByteArray(256).also(buffer::get).reversedArray())
            buffer.position(520)
            val exponent=BigInteger.valueOf(buffer.int.toLong() and 0xffffffffL)
            val publicKey=KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(n,exponent)) as java.security.interfaces.RSAPublicKey
            assertArrayEquals(bytes,AdbPublicKey.encode(publicKey))
        } finally {directory.deleteRecursively()}
    }

    @Test fun legacyAuthDigestIsNotHashedAgain() {
        val identity=AdbIdentity.generate()
        val digest=MessageDigest.getInstance("SHA-1").digest("ephemeral AUTH challenge".toByteArray())
        val signature=identity.signToken(digest)
        val raw=Cipher.getInstance("RSA/ECB/PKCS1Padding").apply{init(Cipher.DECRYPT_MODE,identity.publicKey)}.doFinal(signature)
        val prefix=byteArrayOf(0x30,0x21,0x30,0x09,0x06,0x05,0x2b,0x0e,0x03,0x02,0x1a,0x05,0x00,0x04,0x14)
        assertArrayEquals(prefix+digest,raw)
    }
}
