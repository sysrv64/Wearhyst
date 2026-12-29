// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.fastwwf.pack

import java.io.File
import java.io.RandomAccessFile
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate

/** CLI-style integration suite; uses a real generated raw face and externally provided host test key. */
object HostPackTests {
    @JvmStatic fun main(args: Array<String>) {
        require(args.size == 4) { "Usage: generated-face-dir output-dir keystore alias" }
        val source = File(args[0]); val output = File(args[1]).apply { mkdirs() }
        val keyStore = KeyStore.getInstance("PKCS12")
        val pass = System.getenv("FASTWWF_TEST_PASSWORD")?.toCharArray() ?: error("Set FASTWWF_TEST_PASSWORD for test key")
        File(args[2]).inputStream().use { keyStore.load(it, pass) }
        val identity = SigningIdentity(keyStore.getKey(args[3], pass) as PrivateKey,
            keyStore.getCertificateChain(args[3]).map { it as X509Certificate })
        pass.fill('\u0000')
        val files = listOf("res", "assets").flatMap { dir ->
            File(source, dir).takeIf { it.isDirectory }?.walkTopDown()?.filter { it.isFile }?.map {
                val data = it.readBytes()
                ResourceBlob(it.relativeTo(source).invariantSeparatorsPath, data, sha256(data))
            }?.toList() ?: emptyList()
        }
        val manifest = File(source, "AndroidManifest.xml").readBytes()
        val raw = RawFace(manifest, files, sha256(manifest))
        var tests = 0
        fun expectRejected(label: String, action: () -> Unit) {
            try { action() } catch (_: Exception) {
                println("PASS reject $label"); tests++; return
            }
            error("Expected rejection: $label")
        }
        val compiler = PhoneCompiler()
        val apk = File(output, "valid.apk")
        val result = compiler.compile(raw, identity, apk)
        check(apk.isFile && sha256(apk) == result.sha256)
        ApkV2Verifier.verify(apk, identity)
        println("PASS actual native raw compile + signing + independent cryptographic v2 verification")
        tests++
        fun rejectRaw(label: String, face: RawFace) {
            val dest = File(output, "$label.apk")
            expectRejected(label) { compiler.compile(face, identity, dest) }
            check(!dest.exists())
        }
        rejectRaw("pathTraversal", raw.copy(resources = files + ResourceBlob("assets/../x", byteArrayOf(1))))
        rejectRaw("duplicate", raw.copy(resources = files + files.first()))
        rejectRaw("wrongHash", raw.copy(resources = files.mapIndexed { i, it -> if (i == 0) it.copy(sha256 = "0".repeat(64)) else it }))
        rejectRaw("qualifier", raw.copy(resources = files + ResourceBlob("res/drawable-hdpi/x.png", byteArrayOf(1))))
        rejectRaw("executable", raw.copy(resources = files + ResourceBlob("assets/payload.dex", byteArrayOf(1))))
        rejectRaw("doctype", raw.copy(androidManifest = "<!DOCTYPE manifest [<!ENTITY x SYSTEM 'file:///etc/passwd'>]>".toByteArray() + manifest, manifestSha256 = null))
        expectRejected("size bound") {
            PhoneCompiler(limits = BuildLimits(maxEntryBytes = 128)).compile(raw, identity, File(output, "oversize.apk"))
        }
        expectRejected("existing output") { compiler.compile(raw, identity, apk) }
        check(sha256(apk) == result.sha256)
        expectRejected("invalid compiler result") {
            PhoneCompiler(ResourceCompiler { byteArrayOf(1, 2, 3) }).compile(raw, identity, File(output, "bad.apk"))
        }
        expectRejected("unsigned signing backend") {
            PhoneCompiler(signer = ApkSigningBackend { a, b, _, _ -> a.copyTo(b) })
                .compile(raw, identity, File(output, "unsigned.apk"))
        }
        val wrong = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private
        expectRejected("certificate/private key mismatch") {
            compiler.compile(raw, SigningIdentity(wrong, identity.certificates), File(output, "mismatch.apk"))
        }
        val tampered = apk.copyTo(File(output, "tampered.apk"))
        RandomAccessFile(tampered, "rw").use {
            it.seek(45); val value = it.readByte(); it.seek(45); it.writeByte(value.toInt() xor 1)
        }
        expectRejected("tampered signed content") { ApkV2Verifier.verify(tampered, identity) }
        println("All $tests host tests passed")
    }
}
