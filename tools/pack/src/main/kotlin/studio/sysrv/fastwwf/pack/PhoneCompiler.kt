// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.fastwwf.pack

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xml.sax.InputSource

/** Raw, already generated files; paths are relative to package root, including res/ and assets/. */
data class ResourceBlob(val path: String, val bytes: ByteArray, val sha256: String? = null)
data class RawFace(val androidManifest: ByteArray, val resources: List<ResourceBlob>, val manifestSha256: String? = null)

data class BuildLimits(
    val maxEntries: Int = 4096,
    val maxEntryBytes: Int = 32 * 1024 * 1024,
    val maxRawBytes: Long = 64L * 1024 * 1024,
    val maxApkBytes: Long = 128L * 1024 * 1024,
    val maxPathBytes: Int = 240
) {
    init {
        require(maxEntries in 1..4096 && maxEntryBytes in 1..32 * 1024 * 1024)
        require(maxRawBytes in 1..64L * 1024 * 1024 && maxApkBytes in 1..128L * 1024 * 1024)
        require(maxPathBytes in 16..240)
    }
}

data class SigningIdentity(val privateKey: PrivateKey, val certificates: List<X509Certificate>) {
    init { require(certificates.isNotEmpty() && certificates.size <= 8) }
}
data class BuildResult(val apk: File, val sha256: String, val packageName: String, val versionCode: Int, val wffVersion: Int)

/** Backend must return an unsigned resource-only APK. FastWWF then verifies and signs it. */
fun interface ResourceCompiler { fun compileUnsigned(face: RawFace): ByteArray }

/** Backend receives a verified unsigned APK in a private temporary file. Never receives an exported key. */
fun interface ApkSigningBackend { fun sign(unsignedApk: File, signedApk: File, identity: SigningIdentity, limits: BuildLimits) }

/** Native Google Pack-based raw-resource compiler. No downloaded AAPT2, APK template, or CI dependency. */
class NativePackCompiler : ResourceCompiler {
    private external fun nativeCompile(manifest: ByteArray, paths: Array<String>, contents: Array<ByteArray>): ByteArray
    override fun compileUnsigned(face: RawFace): ByteArray {
        ensureLoaded()
        return nativeCompile(face.androidManifest, face.resources.map { it.path }.toTypedArray(),
            face.resources.map { it.bytes }.toTypedArray())
    }
    private companion object {
        @Volatile private var loaded = false
        @Synchronized private fun ensureLoaded() {
            if (!loaded) {
                System.loadLibrary("fastwwf_pack")
                loaded = true
            }
        }
    }
}

class PhoneCompiler(
    private val resourceCompiler: ResourceCompiler = NativePackCompiler(),
    private val signer: ApkSigningBackend = JcaApkV2Signer(),
    private val limits: BuildLimits = BuildLimits()
) {
    /** Does not overwrite an existing file. On failure, no partially built APK escapes. */
    fun compile(face: RawFace, identity: SigningIdentity, output: File): BuildResult {
        val checked = RawPolicy.snapshotAndCheck(face, limits)
        val destination = output.absoluteFile
        require(destination.parentFile?.isDirectory == true) { "Output parent directory must exist" }
        require(!destination.exists()) { "Output already exists" }
        val temporary = Files.createTempDirectory(destination.parentFile.toPath(), ".fastwwf-").toFile()
        try {
            val unsigned = File(temporary, "unsigned.apk")
            val signed = File(temporary, "signed.apk")
            val bytes = resourceCompiler.compileUnsigned(checked.face)
            require(bytes.isNotEmpty() && bytes.size.toLong() <= limits.maxApkBytes) { "Compiled APK exceeds bounds" }
            unsigned.outputStream().use { it.write(bytes) }
            ApkArchive.check(unsigned, checked.face, limits, signed = false)
            signer.sign(unsigned, signed, identity, limits)
            ApkArchive.check(signed, checked.face, limits, signed = true)
            ApkV2Verifier.verify(signed, identity)
            val hash = sha256(signed)
            // Same-filesystem publication; no REPLACE_EXISTING, preserve user files.
            // Files.createLink fails on Android external/FUSE volumes, so move is required.
            Files.move(signed.toPath(), destination.toPath())
            return BuildResult(destination, hash, checked.packageName, checked.versionCode, checked.wffVersion)
        } finally {
            temporary.deleteRecursively()
        }
    }
}

internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
internal fun sha256(file: File): String {
    val d = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buf)
            if (count < 0) break
            d.update(buf, 0, count)
        }
    }
    return d.digest().hex()
}
private fun ByteArray.hex() = joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

internal object RawPolicy {
    private const val ANDROID = "http://schemas.android.com/apk/res/android"
    private val component = Regex("[A-Za-z0-9_.-]+")
    private val androidName = Regex("[a-z][a-z0-9_]*")
    private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    private val locale = Regex("values-[a-z]{2}")
    internal data class Checked(val face: RawFace, val packageName: String, val versionCode: Int, val wffVersion: Int)

    fun safeArchivePath(path: String, limits: BuildLimits) {
        require(path.length <= limits.maxPathBytes && path.toByteArray(Charsets.UTF_8).size <= limits.maxPathBytes)
        require(path.split('/').all { it != "." && it != ".." && component.matches(it) }) {
            "Unsafe ZIP path: $path"
        }
    }
    private fun validateResourcePath(path: String, limits: BuildLimits) {
        safeArchivePath(path, limits)
        val parts = path.split('/')
        if (parts.first() == "assets") {
            require(parts.size >= 2) { "Expected asset file" }
            require(!parts.last().endsWith(".dex", true) && !parts.last().endsWith(".so", true) &&
                !parts.last().endsWith(".jar", true) && !parts.last().endsWith(".apk", true)) { "Executable asset not allowed" }
            return
        }
        require(parts.size == 3 && parts.first() == "res") { "Unsupported resource path: $path" }
        val (type, file) = parts[1] to parts[2]
        val stem = file.substringBeforeLast('.', "")
        val extension = file.substringAfterLast('.', "")
        require(androidName.matches(stem)) { "Invalid Android resource name: $file" }
        when {
            type == "values" || locale.matches(type) -> require(file == "strings.xml") { "Only strings.xml value tables are supported" }
            type == "drawable" || type == "drawable-nodpi" || type == "drawable-nodpi-v4" -> require(extension in setOf("png", "webp", "jpg", "jpeg")) { "Unsupported drawable format: $file" }
            type == "font" -> require(extension in setOf("ttf", "otf", "ttc")) { "Unsupported font format: $file" }
            type == "raw" -> require(extension in setOf("xml", "txt", "json", "bin", "png", "webp", "jpg", "jpeg", "svg", "csv", "md")) { "Unsupported raw resource: $file" }
            type == "xml" -> require(extension == "xml") { "Expected XML file: $file" }
            else -> error("Unsupported Android resource qualifier: $type")
        }
    }

    fun snapshotAndCheck(original: RawFace, limits: BuildLimits): Checked {
        require(original.resources.size in 1..limits.maxEntries) { "Resource count exceeds bounds" }
        require(original.androidManifest.size in 1..limits.maxEntryBytes) { "Invalid AndroidManifest size" }
        val manifest = original.androidManifest.copyOf()
        checkExpected(manifest, original.manifestSha256)
        val seen = HashSet<String>()
        val resourceIds = HashSet<String>()
        var total = manifest.size.toLong()
        var drawable: String? = null
        val resources = original.resources.map {
            validateResourcePath(it.path, limits)
            require(seen.add(it.path)) { "Duplicate resource path" }
            require(it.bytes.size <= limits.maxEntryBytes) { "Resource too large" }
            total = Math.addExact(total, it.bytes.size.toLong())
            require(total <= limits.maxRawBytes) { "Raw package exceeds bounds" }
            if (it.path.startsWith("res/")) {
                val parts = it.path.split('/')
                if (parts[1] in setOf("drawable", "drawable-nodpi", "drawable-nodpi-v4")) {
                    require(drawable == null || drawable == parts[1]) { "Mixed drawable density classes are unsupported" }
                    drawable = parts[1]
                }
                if (!parts[1].startsWith("values")) {
                    require(resourceIds.add(parts[1] + "/" + parts[2].substringBeforeLast('.'))) { "Duplicate resource ID" }
                }
            }
            val blob = it.bytes.copyOf()
            checkExpected(blob, it.sha256)
            ResourceBlob(it.path, blob, it.sha256)
        }.sortedBy { it.path }
        val lookup = resources.associateBy { it.path }
        val watchface = lookup["res/raw/watchface.xml"] ?: error("Missing res/raw/watchface.xml")
        require(parseXml(watchface.bytes).documentElement.tagName == "WatchFace") { "Invalid WFF root" }
        val info = lookup["res/xml/watch_face_info.xml"] ?: error("Missing watch_face_info.xml")
        require(parseXml(info.bytes).documentElement.tagName == "WatchFaceInfo") { "Invalid metadata root" }
        for (res in resources) {
            if (res.path.startsWith("res/xml/") && res.path != info.path) parseXml(res.bytes)
            if (res.path.startsWith("res/raw/") && res.path.endsWith(".xml") && res.path != watchface.path) parseXml(res.bytes)
        }
        val defaultStrings = lookup["res/values/strings.xml"] ?: error("Missing default strings.xml")
        val keys = stringKeys(defaultStrings.bytes)
        require(keys.isNotEmpty()) { "Empty default strings table" }
        for (localeStrings in resources.filter { it.path.startsWith("res/values-") }) {
            require(keys.containsAll(stringKeys(localeStrings.bytes))) { "Localized key missing from default table" }
        }

        val doc = parseXml(manifest)
        val root = doc.documentElement
        require(root.tagName == "manifest")
        val packageName = root.getAttribute("package")
        require(packageName.length <= 128 && packagePattern.matches(packageName)) { "Invalid Android package name" }
        val versionCode = root.getAttributeNS(ANDROID, "versionCode").toIntOrNull()
            ?.takeIf { it > 0 } ?: error("Invalid Android versionCode")
        require(root.getAttributeNS(ANDROID, "versionName").isNotEmpty()) { "Missing versionName" }
        val sdk = direct(root, "uses-sdk").singleOrNull() ?: error("Missing/ambiguous uses-sdk")
        val min = sdk.getAttributeNS(ANDROID, "minSdkVersion").toIntOrNull() ?: error("Invalid minSdk")
        val target = sdk.getAttributeNS(ANDROID, "targetSdkVersion").toIntOrNull() ?: error("Invalid targetSdk")
        val app = direct(root, "application").singleOrNull() ?: error("Missing/ambiguous application")
        require(app.getAttributeNS(ANDROID, "hasCode") == "false") { "Watch face must be resource-only" }
        require(children(root).all { it.tagName in setOf("uses-sdk", "uses-feature", "application") }) { "Unsupported manifest declarations" }
        require(children(app).all { it.tagName in setOf("property", "meta-data") }) { "Executable application components are forbidden" }
        require(direct(root, "uses-feature").any { it.getAttributeNS(ANDROID, "name") == "android.hardware.type.watch" }) {
            "Watch feature is missing"
        }
        val property = direct(app, "property").filter {
            it.getAttributeNS(ANDROID, "name") == "com.google.wear.watchface.format.version"
        }.singleOrNull() ?: error("Missing/ambiguous WFF version")
        val wff = property.getAttributeNS(ANDROID, "value").toIntOrNull()?.takeIf { it in 1..5 } ?: error("Unsupported WFF version")
        require(min >= wff + 32 && target >= min) { "WFF version incompatible with manifest SDK levels" }
        return Checked(RawFace(manifest, resources, original.manifestSha256), packageName, versionCode, wff)
    }

    private fun checkExpected(bytes: ByteArray, expected: String?) {
        if (expected != null) {
            require(expected.matches(Regex("[0-9a-fA-F]{64}"))) { "Invalid expected hash" }
            require(sha256(bytes).equals(expected, true)) { "Resource SHA-256 mismatch" }
        }
    }

    internal fun parseXml(bytes: ByteArray): Document {
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        require(!Regex("<!\\s*(DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
            "XML entities and DTD are forbidden"
        }
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            // Some Android XML implementations lack these JAXP flags; the DTD lexical fence above is independent.
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { isExpandEntityReferences = false }
        }
        val builder = factory.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> throw IllegalArgumentException("External XML entities are forbidden") }
        return builder.parse(InputSource(java.io.StringReader(text)))
    }
    private fun stringKeys(bytes: ByteArray): Set<String> {
        val root = parseXml(bytes).documentElement
        require(root.tagName == "resources") { "Expected resource strings" }
        val result = HashSet<String>()
        for (s in children(root)) {
            require(s.tagName == "string" && children(s).isEmpty()) { "Only simple text string resources are supported" }
            val name = s.getAttribute("name")
            require(androidName.matches(name) && result.add(name)) { "Invalid/duplicate string resource" }
            require(s.textContent.toByteArray(Charsets.UTF_8).size <= 32767) { "String resource too long" }
        }
        return result
    }
    private fun children(element: Element): List<Element> = (0 until element.childNodes.length)
        .map { element.childNodes.item(it) }.filterIsInstance<Element>()
    private fun direct(element: Element, name: String) = children(element).filter { it.tagName == name }
}
