// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.fastwwf.pack

import java.io.File
import java.io.RandomAccessFile
import java.io.OutputStream
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.interfaces.ECPublicKey

/**
 * APK Signature Scheme v2 using only platform JCA; supports Android Keystore private-key handles.
 * No PEM/PKCS#8 export, no debug key generation, no shell, no Android SDK tools at runtime.
 * Based on the public Android APK v2 specification, not apksigner code.
 */
class JcaApkV2Signer : ApkSigningBackend {
    override fun sign(unsignedApk: File, signedApk: File, identity: SigningIdentity, limits: BuildLimits) {
        require(unsignedApk.canonicalFile != signedApk.canonicalFile && !signedApk.exists())
        require(unsignedApk.length() in 1..limits.maxApkBytes)
        val certificate = identity.certificates.first()
        val key = certificate.publicKey
        val (algorithmId, algorithm) = when (key) {
            is RSAPublicKey -> {
                require(key.modulus.bitLength() in 2048..8192) { "RSA signing key must be 2048–8192 bits" }
                require(identity.privateKey.algorithm.equals("RSA", true)) { "Key/certificate algorithm mismatch" }
                0x0103L to "SHA256withRSA" // RSASSA-PKCS1-v1_5 / SHA-256
            }
            is ECPublicKey -> {
                require(key.params.curve.field.fieldSize == 256) { "Only P-256 EC signing is supported" }
                require(identity.privateKey.algorithm.equals("EC", true)) { "Key/certificate algorithm mismatch" }
                0x0201L to "SHA256withECDSA"
            }
            else -> error("Unsupported signing key algorithm")
        }
        RandomAccessFile(unsignedApk, "r").use { input ->
            val layout = ApkArchive.layout(input)
            require(ApkArchive.signingBlockStart(input, layout) == null) { "APK already signed" }
            val contentDigest = apkV2Digest(input, layout, layout.centralOffset)
            val digestRecord = le32(algorithmId) + lp(contentDigest)
            val digestRecords = lp(lp(digestRecord))
            val certificates = identity.certificates.fold(ByteArray(0)) { out, cert ->
                val encoded = cert.encoded
                require(encoded.size in 1..65536) { "Certificate exceeds bounds" }
                out + lp(encoded)
            }
            val signedData = digestRecords + lp(certificates) + le32(0)
            val signature = Signature.getInstance(algorithm).run {
                initSign(identity.privateKey)
                update(signedData)
                sign()
            }
            require(Signature.getInstance(algorithm).run {
                initVerify(key); update(signedData); verify(signature)
            }) { "Signing key does not match supplied certificate" }
            val signatureRecord = le32(algorithmId) + lp(signature)
            // Value = length-prefixed signer sequence. Each signer contains signed data,
            // a length-prefixed sequence of signature records, and public key DER.
            val signer = lp(signedData) + lp(lp(signatureRecord)) + lp(key.encoded)
            val v2Value = lp(lp(signer))
            val pair = le64(4L + v2Value.size) + le32(0x7109871aL) + v2Value
            val blockSize = pair.size.toLong() + 8 + SIGNING_MAGIC.size
            val block = le64(blockSize) + pair + le64(blockSize) + SIGNING_MAGIC
            require(input.length() + block.size <= limits.maxApkBytes)
            val adjustedEocd = layout.eocd.copyOf()
            adjustedEocd.put32(16, layout.centralOffset + block.size)
            try {
                signedApk.outputStream().buffered(64 * 1024).use { output ->
                    copyRange(input, output, 0, layout.centralOffset)
                    output.write(block)
                    copyRange(input, output, layout.centralOffset, layout.centralSize)
                    output.write(adjustedEocd)
                }
            } catch (e: Throwable) {
                signedApk.delete()
                throw e
            }
        }
    }

    private fun lp(bytes: ByteArray) = le32(bytes.size.toLong()) + bytes

    private fun copyRange(input: RandomAccessFile, output: OutputStream, offset: Long, size: Long) {
        input.seek(offset)
        val buffer = ByteArray(64 * 1024)
        var left = size
        while (left > 0) {
            val n = minOf(left, buffer.size.toLong()).toInt()
            input.readFully(buffer, 0, n); output.write(buffer, 0, n); left -= n
        }
    }
}

    /**
     * APK v2 SHA-256 chunked content digest. Each section starts a new 1 MiB chunk sequence:
     * ZIP records, central directory, EOCD with central directory offset pointing at block start.
     */
internal fun apkV2Digest(input: RandomAccessFile, layout: ApkLayout, blockStart: Long): ByteArray {
        val chunkSize = 1024 * 1024
        fun chunks(size: Long) = (size + chunkSize - 1) / chunkSize
        val count = chunks(blockStart) + chunks(layout.centralSize) + chunks(layout.eocd.size.toLong())
        require(count in 1..0xffffffffL)
        val aggregate = MessageDigest.getInstance("SHA-256")
        aggregate.update(0x5a.toByte()); aggregate.update(le32(count))
        val buf = ByteArray(chunkSize)
        fun addChunk(data: ByteArray, n: Int) {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(0xa5.toByte()); digest.update(le32(n.toLong())); digest.update(data, 0, n)
            aggregate.update(digest.digest())
        }
        fun addSection(offset: Long, length: Long) {
            input.seek(offset)
            var remaining = length
            while (remaining > 0) {
                val n = minOf(remaining, chunkSize.toLong()).toInt()
                input.readFully(buf, 0, n); addChunk(buf, n); remaining -= n
            }
        }
        addSection(0, blockStart)
        addSection(layout.centralOffset, layout.centralSize)
        val signedEocd = layout.eocd.copyOf().apply { put32(16, blockStart) }
        var eocdAt = 0
        while (eocdAt < signedEocd.size) {
            val count = minOf(chunkSize, signedEocd.size - eocdAt)
            signedEocd.copyInto(buf, 0, eocdAt, eocdAt + count)
            addChunk(buf, count); eocdAt += count
        }
        return aggregate.digest()
    }

