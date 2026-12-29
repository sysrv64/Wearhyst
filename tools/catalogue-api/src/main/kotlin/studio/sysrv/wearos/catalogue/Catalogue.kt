// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearos.catalogue

import studio.sysrv.fastwwf.pack.RawFace
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale

/** No network policy or URL is imposed by the library. Caller supplies
 * a transport for canonical catalogue-relative paths from its trusted origin.
 * The library closes every stream returned by [open]. */
fun interface CatalogueTransport {
    @Throws(IOException::class)
    fun open(relativePath: String): InputStream
}
class CatalogueException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Bounds may be tightened but never expanded beyond the wire-profile maxima. */
data class CatalogueLimits(
    val maxIndexBytes: Int = 2 * 1024 * 1024,
    val maxFaces: Int = 256,
    val maxBundleBytes: Int = 32 * 1024 * 1024,
    val maxPreviewBytes: Int = 4 * 1024 * 1024,
    val maxPreviewPixels: Long = 4L * 1024 * 1024,
    val maxEntries: Int = 4096,
    val maxEntryBytes: Int = 16 * 1024 * 1024,
    val maxUncompressedBytes: Long = 64L * 1024 * 1024
) {
    init {
        require(maxIndexBytes in 1..2 * 1024 * 1024)
        require(maxFaces in 1..256)
        require(maxBundleBytes in 22..32 * 1024 * 1024)
        require(maxPreviewBytes in 33..4 * 1024 * 1024)
        require(maxPreviewPixels in 1..4L * 1024 * 1024)
        require(maxEntries in 1..4096)
        require(maxEntryBytes in 1..16 * 1024 * 1024)
        require(maxUncompressedBytes in 1..64L * 1024 * 1024)
    }
}

data class BundleDescriptor(
    val relativePath: String, val sha256: String, val byteCount: Long,
    val entryCount: Int, val uncompressedBytes: Long
)
data class PreviewDescriptor(
    val relativePath: String, val sha256: String, val byteCount: Long,
    val width: Int, val height: Int, val mimeType: String
)

enum class VerificationStatus {
    VERIFIED_EXACT, VERIFIED_DEGRADED, UNSUPPORTED, UNVERIFIED
}
data class VersionCompatibility(
    val wffVersion: Int,
    val apiLevel: Int,
    val status: VerificationStatus,
    val reason: String,
    /** SHA-256 of the validated tool output, evidence only; not a promise
     * of byte-identical serialization by a different JVM implementation. */
    val xmlSha256: String?
)
data class Availability(
    val available: Boolean,
    val status: VerificationStatus,
    val reason: String,
    val verification: VersionCompatibility?
)
data class CatalogueEntry(
    val id: String, val name: String, val packageId: String,
    val versionCode: Int, val versionName: String,
    val declaredWff: Int, val minSdk: Int, val targetSdk: Int,
    val manifestSha256: String, val watchfaceSha256: String,
    val compatibility: List<VersionCompatibility>,
    val bundle: BundleDescriptor, val preview: PreviewDescriptor
) {
    /** Exact validated lowerings only. Unsupported, degraded, untested, and
     * missing versions are deliberately unavailable; never infer support
     * from the manifest version or the device's API level. */
    fun availability(targetWff: Int, deviceApi: Int): Availability {
        val c = compatibility.firstOrNull { it.wffVersion == targetWff }
            ?: return Availability(false, VerificationStatus.UNVERIFIED, "No verified compatibility record for WFF $targetWff.", null)
        return if (deviceApi < c.apiLevel) {
            Availability(false, c.status, "WFF $targetWff requires API ${c.apiLevel}; device API is $deviceApi.", c)
        } else Availability(c.status == VerificationStatus.VERIFIED_EXACT, c.status, c.reason, c)
    }
}

/** A catalogue is created only after verifying a caller-pinned index SHA-256.
 * A digest shipped next to an untrusted index is not a trust anchor. */
class VerifiedCatalogue private constructor(
    entries: List<CatalogueEntry>,
    val indexSha256: String,
    private val limits: CatalogueLimits
) {
    val entries: List<CatalogueEntry> = Collections.unmodifiableList(ArrayList(entries))
    private val byId = this.entries.associateBy { it.id }

    fun find(id: String): CatalogueEntry? = byId[id]
    fun availableEntries(targetWff: Int, deviceApi: Int): List<CatalogueEntry> =
        Collections.unmodifiableList(entries.filter { it.availability(targetWff, deviceApi).available })

    private fun entry(id: String): CatalogueEntry = byId[id] ?: invalid("Unknown catalogue face: $id")

    @Throws(IOException::class)
    fun loadPreview(id: String, transport: CatalogueTransport): ByteArray {
        val e = entry(id)
        val p = e.preview
        val bytes = transport.open(p.relativePath).use {
            readVerified(it, p.sha256, limits.maxPreviewBytes, p.byteCount)
        }
        verifyPng(bytes, p.width, p.height, limits)
        return bytes
    }

    /** Read raw authoring resources, not a prebuilt APK. This method does
     * not select a runtime WFF target; use [loadRawFaceForTarget] for a
     * strict availability-gated compile path. */
    @Throws(IOException::class)
    fun loadRawFace(id: String, transport: CatalogueTransport): RawFace {
        val e = entry(id)
        val bytes = transport.open(e.bundle.relativePath).use {
            readVerified(it, e.bundle.sha256, limits.maxBundleBytes, e.bundle.byteCount)
        }
        return RawBundle.read(bytes, e, limits)
    }

    /** Reject unverified/degraded/unsupported targets BEFORE retrieval. */
    @Throws(IOException::class)
    fun loadRawFaceForTarget(id: String, targetWff: Int, deviceApi: Int, transport: CatalogueTransport): RawFace {
        val availability = entry(id).availability(targetWff, deviceApi)
        if (!availability.available) invalid(availability.reason)
        return loadRawFace(id, transport)
    }

    companion object {
        /** Owns and closes the provided index stream. */
        @JvmStatic
        @JvmOverloads
        @Throws(IOException::class)
        fun open(index: InputStream, expectedSha256: String, limits: CatalogueLimits = CatalogueLimits()): VerifiedCatalogue {
            val bytes = index.use { readVerified(it, expectedSha256, limits.maxIndexBytes, null) }
            val entries = parseIndex(bytes, limits)
            return VerifiedCatalogue(entries, expectedSha256, limits)
        }

        @JvmStatic
        @JvmOverloads
        @Throws(IOException::class)
        fun open(transport: CatalogueTransport, expectedSha256: String, limits: CatalogueLimits = CatalogueLimits()): VerifiedCatalogue =
            open(transport.open("index.json"), expectedSha256, limits)
    }
}

private val ID = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")
private val PACKAGE_ID = Regex("[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)+")
internal val SHA256 = Regex("[0-9a-f]{64}")
private val API = mapOf(2 to 34, 3 to 35, 4 to 36, 5 to 37)

internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
private fun expectedDigest(hash: String): ByteArray {
    if (!SHA256.matches(hash)) invalid("Expected lowercase SHA-256")
    return ByteArray(32) { hash.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
internal fun verifyHash(bytes: ByteArray, expected: String) {
    if (!MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(bytes), expectedDigest(expected))) invalid("SHA-256 mismatch")
}

internal fun readVerified(input: InputStream, expectedSha: String, limit: Int, exactSize: Long?): ByteArray {
    val expected = expectedDigest(expectedSha)
    if (exactSize != null && (exactSize < 0 || exactSize > limit)) invalid("Download size exceeds limit")
    val digest = MessageDigest.getInstance("SHA-256")
    // Bundle/preview descriptors carry exact sizes, so avoid an extra
    // ByteArrayOutputStream copy on phones.
    if (exactSize != null) {
        val bytes = ByteArray(exactSize.toInt())
        var at = 0
        while (at < bytes.size) {
            var n = input.read(bytes, at, bytes.size - at)
            if (n == 0) {
                val next = input.read()
                if (next < 0) invalid("Truncated download")
                bytes[at] = next.toByte()
                n = 1
            }
            if (n < 0) invalid("Truncated download")
            if (n > bytes.size - at) invalid("Invalid stream response")
            digest.update(bytes,at,n)
            at += n
        }
        if (input.read() != -1) invalid("Download exceeds declared size")
        if (!MessageDigest.isEqual(digest.digest(), expected)) invalid("SHA-256 mismatch")
        return bytes
    }
    val output = ByteArrayOutputStream(8192)
    val buffer = ByteArray(8192)
    var count = 0L
    while (true) {
        var n = input.read(buffer)
        if (n == 0) {
            val next = input.read()
            if (next < 0) break
            buffer[0] = next.toByte()
            n = 1
        }
        if (n < 0) break
        if (n > buffer.size) invalid("Invalid stream response")
        count += n
        if (count > limit) invalid("Download exceeds index limit")
        digest.update(buffer, 0, n)
        output.write(buffer, 0, n)
    }
    if (!MessageDigest.isEqual(digest.digest(), expected)) invalid("SHA-256 mismatch")
    return output.toByteArray()
}

private fun Map<String, JsonValue>.s(key: String, max: Int) = getValue(key).str(max)
private fun Map<String, JsonValue>.n(key: String, min: Long, max: Long) = getValue(key).num(min, max)
private fun Map<String, JsonValue>.hash(key: String): String {
    val s = s(key, 64)
    if (!SHA256.matches(s)) invalid("Invalid SHA-256 field")
    return s
}

private fun parseIndex(bytes: ByteArray, limits: CatalogueLimits): List<CatalogueEntry> {
    val root = StrictJson(utf8(bytes)).parse().obj(setOf("schema", "format", "faces"))
    if (root.n("schema", 1, 1) != 1L || root.s("format", 64) != "wearos-catalogue-raw-v1") invalid("Unsupported catalogue format")
    val list = root.getValue("faces").arr(limits.maxFaces)
    if (list.isEmpty()) invalid("Empty catalogue")
    val out = ArrayList<CatalogueEntry>()
    val ids = HashSet<String>()
    val packages = HashSet<String>()
    var previous = ""
    for (item in list) {
        val o = item.obj(setOf("id","name","package_id","version_code","version_name","declared_wff","min_sdk","target_sdk","manifest_sha256","watchface_sha256","compatibility","bundle","preview"))
        val id = o.s("id", 80)
        val name = o.s("name", 128)
        val packageId = o.s("package_id", 200)
        if (!ID.matches(id) || !ids.add(id) || id <= previous || !PACKAGE_ID.matches(packageId) || !packages.add(packageId))
            invalid("Invalid, duplicated or unordered face identity")
        previous = id
        val vc = o.n("version_code", 1, Int.MAX_VALUE.toLong()).toInt()
        val vn = o.s("version_name", 80)
        val wff = o.n("declared_wff", 1, 99).toInt()
        val min = o.n("min_sdk", 1, 100).toInt()
        val target = o.n("target_sdk", min.toLong(), 100).toInt()
        val b = o.getValue("bundle").obj(setOf("path","sha256","bytes","entries","uncompressed_bytes"))
        val bundlePath = b.s("path", 240)
        if (bundlePath != "bundles/$id.zip") invalid("Noncanonical bundle path")
        val bundle = BundleDescriptor(bundlePath, b.hash("sha256"),
            b.n("bytes",22,limits.maxBundleBytes.toLong()), b.n("entries",1,limits.maxEntries.toLong()).toInt(),
            b.n("uncompressed_bytes",1,limits.maxUncompressedBytes))
        val p = o.getValue("preview").obj(setOf("path","sha256","bytes","width","height","mime"))
        val pp = p.s("path", 240); val mime = p.s("mime", 32)
        if (pp != "previews/$id.png" || mime != "image/png") invalid("Noncanonical preview")
        val w = p.n("width",1,2048).toInt(); val h = p.n("height",1,2048).toInt()
        if (w.toLong()*h > limits.maxPreviewPixels) invalid("Preview pixel limit")
        val preview = PreviewDescriptor(pp, p.hash("sha256"), p.n("bytes",33,limits.maxPreviewBytes.toLong()), w,h,mime)
        val versions = ArrayList<VersionCompatibility>()
        var priorVersion = 0
        for (record in o.getValue("compatibility").arr(16)) {
            val r = record.obj(setOf("wff_version","api_level","status","reason"), setOf("output_sha256"))
            val version = r.n("wff_version",2,5).toInt()
            val api = r.n("api_level",34,37).toInt()
            if (version <= priorVersion || API[version] != api) invalid("Invalid or unordered compatibility record")
            priorVersion = version
            val status = when (r.s("status",32)) {
                "verified_exact" -> VerificationStatus.VERIFIED_EXACT
                "verified_degraded" -> VerificationStatus.VERIFIED_DEGRADED
                "unsupported" -> VerificationStatus.UNSUPPORTED
                "unverified" -> VerificationStatus.UNVERIFIED
                else -> invalid("Unknown compatibility status")
            }
            val output = if (r.containsKey("output_sha256")) r.hash("output_sha256") else null
            if ((status == VerificationStatus.VERIFIED_EXACT || status == VerificationStatus.VERIFIED_DEGRADED) && output == null)
                invalid("Verified compatibility lacks output SHA-256")
            versions.add(VersionCompatibility(version,api,status,r.s("reason",2048),output))
        }
        out.add(CatalogueEntry(id,name,packageId,vc,vn,wff,min,target,o.hash("manifest_sha256"),o.hash("watchface_sha256"),
            Collections.unmodifiableList(versions),bundle,preview))
    }
    return out
}
