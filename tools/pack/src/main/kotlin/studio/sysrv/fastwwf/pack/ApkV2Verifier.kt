// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.fastwwf.pack

import java.io.File
import java.io.RandomAccessFile
import java.security.Signature

/** Independent cryptographic check of the expected APK v2 signer and content digest. */
internal object ApkV2Verifier {
    private class Reader(private val bytes: ByteArray) {
        private var offset = 0
        val done: Boolean get() = offset == bytes.size
        fun u32(): Long {
            require(offset + 4 <= bytes.size) { "Truncated v2 record" }
            val value = bytes.u32(offset); offset += 4; return value
        }
        fun field(): ByteArray {
            val length = u32()
            require(length <= bytes.size - offset) { "Invalid v2 field length" }
            val result = bytes.copyOfRange(offset, offset + length.toInt())
            offset += length.toInt()
            return result
        }
        fun fields(): List<ByteArray> {
            val out = mutableListOf<ByteArray>()
            while (!done) {
                require(out.size < 32) { "Too many v2 records" }
                out += field()
            }
            return out
        }
    }

    fun verify(apk: File, identity: SigningIdentity) {
        RandomAccessFile(apk, "r").use { f ->
            val layout = ApkArchive.layout(f)
            val start = ApkArchive.signingBlockStart(f, layout) ?: error("Missing APK signing block")
            var cursor = start + 8
            val end = layout.centralOffset - 24
            var value: ByteArray? = null
            while (cursor < end) {
                f.seek(cursor)
                val h = ByteArray(12); f.readFully(h)
                val length = h.u64(0)
                require(length in 4..(end - cursor - 8))
                if (h.u32(8) == 0x7109871aL) {
                    require(value == null && length <= 1024 * 1024) { "Invalid v2 signing block" }
                    val b = ByteArray(length.toInt() - 4); f.readFully(b); value = b
                }
                cursor += 8 + length
            }
            val allSigners = Reader(value ?: error("Expected v2 signature"))
            val signer = Reader(Reader(allSigners.field()).fields().singleOrNull() ?: error("Exactly one APK signer required"))
            require(allSigners.done)
            val signedData = signer.field()
            val signatures = Reader(signer.field()).fields()
            val publicKey = signer.field()
            require(signer.done)
            require(publicKey.contentEquals(identity.certificates.first().publicKey.encoded)) { "Unexpected APK signing public key" }
            val sd = Reader(signedData)
            val digests = Reader(sd.field()).fields()
            val certificates = Reader(sd.field()).fields()
            sd.field() // Additional signed attributes (may be used by external signers).
            require(sd.done)
            require(certificates.size == identity.certificates.size &&
                certificates.zip(identity.certificates).all { (actual, expected) -> actual.contentEquals(expected.encoded) }) {
                "Unexpected APK signing certificate"
            }
            fun records(values: List<ByteArray>): Map<Long, ByteArray> {
                val map = LinkedHashMap<Long, ByteArray>()
                for (bytes in values) {
                    val r = Reader(bytes); val id = r.u32(); val data = r.field()
                    require(r.done && map.put(id, data) == null)
                }
                return map
            }
            val sigById = records(signatures); val digestById = records(digests)
            require(sigById.keys.toList() == digestById.keys.toList()) { "Digest and signature algorithm sets differ" }
            val selected = listOf(0x0103L, 0x0201L).firstOrNull { it in sigById }
                ?: error("Backend must supply a supported SHA-256 v2 signature")
            val jca = if (selected == 0x0103L) "SHA256withRSA" else "SHA256withECDSA"
            require(Signature.getInstance(jca).run {
                initVerify(identity.certificates.first().publicKey); update(signedData); verify(sigById.getValue(selected))
            }) { "APK v2 signature verification failed" }
            require(apkV2Digest(f, layout, start).contentEquals(digestById.getValue(selected))) { "APK v2 signed content digest mismatch" }
        }
    }
}
