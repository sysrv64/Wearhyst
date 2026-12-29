// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import android.content.Context
import android.security.keystore.*
import android.util.AtomicFile
import java.io.*
import java.math.BigInteger
import java.security.*
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import javax.crypto.*
import javax.crypto.spec.*
import javax.security.auth.x500.X500Principal
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import studio.sysrv.fastwwf.pack.SigningIdentity

class Vault(context:Context,private val purpose:String="faces") {
    private val file=AtomicFile(File(context.noBackupFilesDir,"$purpose.bin"))
    private val random=SecureRandom()
    private val alias=if(purpose=="faces")"wearhyst.local.wrap.v1" else "wearhyst.adb.wrap.v1"
    private fun wrappingKey(create:Boolean):SecretKey {
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (store.getKey(alias,null) as? SecretKey)?.let{return it}
        check(create)
        return KeyGenerator.getInstance("AES","AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }
    private fun fresh():SigningIdentity {
        val pair=KeyPairGenerator.getInstance("RSA").apply{initialize(if(purpose=="faces")3072 else 2048)}.generateKeyPair()
        val name=X500Principal("CN=Wearhyst $purpose")
        val now=System.currentTimeMillis()
        val holder=JcaX509v3CertificateBuilder(name,BigInteger(152,random).add(BigInteger.ONE),
            Date(now-86400000L),Date(now+1262304000000L),name,pair.public)
            .build(JcaContentSignerBuilder("SHA256withRSA").build(pair.private))
        return SigningIdentity(pair.private,listOf(cert(holder.encoded)))
    }
    private fun cert(bytes:ByteArray)=CertificateFactory.getInstance("X.509")
        .generateCertificate(bytes.inputStream()) as X509Certificate
    private fun pack(id:SigningIdentity):ByteArray {
        val out=ByteArrayOutputStream()
        DataOutputStream(out).use {
            for(bytes in listOf(id.privateKey.encoded,id.certificates.first().encoded)) {
                it.writeInt(bytes.size);it.write(bytes)
            }
        }
        return out.toByteArray()
    }
    private fun unpack(raw:ByteArray):SigningIdentity {
        try {
            val input=DataInputStream(raw.inputStream())
            fun part()=ByteArray(input.readInt().also{require(it in 1..16384)}).also(input::readFully)
            val key=KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(part()))
            val cert=cert(part())
            require(input.read()==-1 && (cert.publicKey as RSAPublicKey).modulus.bitLength() in 2048..8192)
            cert.checkValidity();cert.verify(cert.publicKey)
            val challenge=ByteArray(32).also(random::nextBytes)
            val signature=Signature.getInstance("SHA256withRSA")
            signature.initSign(key);signature.update(challenge)
            val proof=signature.sign()
            signature.initVerify(cert);signature.update(challenge);require(signature.verify(proof))
            return SigningIdentity(key,listOf(cert))
        } finally { raw.fill(0) }
    }
    private fun seal(key:SecretKey,raw:ByteArray):ByteArray=try {
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE,key);require(iv.size==12);iv+doFinal(raw)
        }
    } finally {raw.fill(0)}
    private fun unlock(key:SecretKey,bytes:ByteArray)=Cipher.getInstance("AES/GCM/NoPadding").run {
        require(bytes.size in 29..65536)
        init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,bytes,0,12))
        unpack(doFinal(bytes,12,bytes.size-12))
    }
    private fun save(id:SigningIdentity) {
        val key=wrappingKey(true)
        val data=seal(key,pack(id))
        unlock(key,data)
        val out=file.startWrite()
        try {out.write(data);file.finishWrite(out)} catch(e:Exception){file.failWrite(out);throw e}
    }
    @Synchronized fun identity():SigningIdentity {
        if(!file.baseFile.exists())save(fresh())
        return unlock(wrappingKey(false),file.readFully())
    }
    private fun derive(password:CharArray,salt:ByteArray):SecretKey {
        val spec=PBEKeySpec(password,salt,600000,256)
        return try {
            val bytes=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            SecretKeySpec(bytes,"AES").also {bytes.fill(0)}
        } finally {spec.clearPassword();password.fill(' ')}
    }
    fun export(password:CharArray):ByteArray {
        require(password.size>=12)
        val salt=ByteArray(16).also(random::nextBytes)
        return "WHK1".toByteArray()+salt+seal(derive(password,salt),pack(identity()))
    }
    @Synchronized fun restore(password:CharArray,data:ByteArray) {
        require(data.size in 49..65536 && data.copyOf(4).decodeToString()=="WHK1")
        val id=unlock(derive(password,data.copyOfRange(4,20)),data.copyOfRange(20,data.size))
        save(id)
    }
}
