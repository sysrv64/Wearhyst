// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.fastwwf.pack

import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.CodingErrorAction
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.ZipFile

internal const val EOCD_SIG = 0x06054b50L
internal const val CENTRAL_SIG = 0x02014b50L
internal const val LOCAL_SIG = 0x04034b50L
internal val SIGNING_MAGIC = "APK Sig Block 42".toByteArray(Charsets.US_ASCII)

internal fun ByteArray.u16(at: Int) = (this[at].toInt() and 255) or ((this[at + 1].toInt() and 255) shl 8)
internal fun ByteArray.u32(at: Int): Long = u16(at).toLong() or (u16(at + 2).toLong() shl 16)
internal fun ByteArray.u64(at: Int): Long = u32(at) or (u32(at + 4) shl 32)
internal fun ByteArray.put32(at: Int, value: Long) {
    require(value in 0..0xffffffffL)
    repeat(4) { this[at + it] = (value ushr (it * 8)).toByte() }
}
internal fun le32(value: Long): ByteArray = ByteArray(4).apply { put32(0, value) }
internal fun le64(value: Long): ByteArray = ByteArray(8) { (value ushr (it * 8)).toByte() }

internal data class ApkLayout(val centralOffset: Long, val centralSize: Long, val eocdOffset: Long, val eocd: ByteArray, val entryCount: Int)
internal data class ApkEntry(val name: String, val method: Int, val dataOffset: Long, val compressedSize: Long, val size: Long, val localOffset: Long)

internal object ApkArchive {
    fun layout(f: RandomAccessFile): ApkLayout {
        val length = f.length()
        require(length >= 22) { "ZIP has no EOCD" }
        val tailSize = minOf(length, 65557L).toInt()
        val tail = ByteArray(tailSize)
        f.seek(length - tailSize)
        f.readFully(tail)
        for (at in tailSize - 22 downTo 0) {
            if (tail.u32(at) != EOCD_SIG) continue
            if (at + 22 + tail.u16(at + 20) != tailSize) continue
            val eocd = tail.copyOfRange(at, tailSize)
            val offset = length - tailSize + at
            require(eocd.u16(4) == 0 && eocd.u16(6) == 0 && eocd.u16(8) == eocd.u16(10)) { "Multi-disk ZIP unsupported" }
            val count = eocd.u16(10)
            val cdSize = eocd.u32(12)
            val cdOffset = eocd.u32(16)
            require(count != 65535 && cdSize != 0xffffffffL && cdOffset != 0xffffffffL) { "ZIP64 unsupported" }
            require(cdOffset + cdSize == offset && cdOffset > 0L) { "Invalid central directory bounds" }
            return ApkLayout(cdOffset, cdSize, offset, eocd, count)
        }
        error("ZIP EOCD not found")
    }

    fun signingBlockStart(f: RandomAccessFile, layout: ApkLayout): Long? {
        if (layout.centralOffset < 24) return null
        val suffix = ByteArray(24)
        f.seek(layout.centralOffset - 24)
        f.readFully(suffix)
        if (!suffix.copyOfRange(8, 24).contentEquals(SIGNING_MAGIC)) return null
        val size = suffix.u64(0)
        require(size >= 24 && size <= layout.centralOffset - 8) { "Invalid APK signing block size" }
        val start = layout.centralOffset - size - 8
        f.seek(start)
        val prefix = ByteArray(8); f.readFully(prefix)
        require(prefix.u64(0) == size) { "Inconsistent signing block size" }
        // Ensure a known v2/v3 signature pair exists and the chunk cannot escape its bounds.
        var cursor = start + 8
        val end = layout.centralOffset - 24
        var signature = false
        while (cursor < end) {
            require(end - cursor >= 12) { "Invalid signing pair" }
            f.seek(cursor)
            val header = ByteArray(12); f.readFully(header)
            val n = header.u64(0)
            require(n >= 4 && n <= end - cursor - 8) { "Invalid signing pair length" }
            if (header.u32(8) in setOf(0x7109871aL, 0xf05368c0L, 0x1b93ad61L)) signature = true
            cursor += 8 + n
        }
        require(cursor == end && signature) { "Missing supported APK signature block" }
        return start
    }

    private fun entries(f: RandomAccessFile, layout: ApkLayout, dataLimit: Long, limits: BuildLimits): List<ApkEntry> {
        require(layout.entryCount in 1..(limits.maxEntries + 2)) { "ZIP entry count exceeds bounds" }
        val result = ArrayList<ApkEntry>()
        val seen = HashSet<String>()
        var cursor = layout.centralOffset
        var total = 0L
        repeat(layout.entryCount) {
            require(cursor + 46 <= layout.eocdOffset)
            f.seek(cursor)
            val h = ByteArray(46); f.readFully(h)
            require(h.u32(0) == CENTRAL_SIG) { "Invalid central directory entry" }
            val flags = h.u16(8)
            val method = h.u16(10)
            require(flags and 1 == 0 && method in setOf(0, 8)) { "Encrypted or unsupported ZIP compression" }
            val compressed = h.u32(20)
            val size = h.u32(24)
            val nameLength = h.u16(28)
            val extraLength = h.u16(30)
            val commentLength = h.u16(32)
            val local = h.u32(42)
            require(h.u16(34) == 0 && compressed != 0xffffffffL && size != 0xffffffffL && local != 0xffffffffL)
            require(nameLength > 0 && nameLength <= limits.maxPathBytes)
            val next = cursor + 46 + nameLength + extraLength + commentLength
            require(next <= layout.eocdOffset)
            val nameBytes = ByteArray(nameLength); f.readFully(nameBytes)
            val name = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(nameBytes)).toString()
            RawPolicy.safeArchivePath(name, limits)
            require(seen.add(name)) { "Duplicate APK entry: $name" }
            require(size <= limits.maxEntryBytes.toLong() || name == "resources.arsc") { "APK entry exceeds size limit" }
            total = Math.addExact(total, size)
            require(total <= limits.maxApkBytes) { "APK uncompressed bytes exceed bounds" }
            require(local + 30 < dataLimit && compressed <= dataLimit)
            f.seek(local)
            val lh = ByteArray(30); f.readFully(lh)
            require(lh.u32(0) == LOCAL_SIG && lh.u16(6) == flags && lh.u16(8) == method && lh.u16(26) == nameLength)
            val localName = ByteArray(nameLength); f.readFully(localName)
            require(localName.contentEquals(nameBytes)) { "ZIP directory/local header name mismatch" }
            val offset = local + 30 + nameLength + lh.u16(28)
            require(offset + compressed <= dataLimit)
            if (method == 0) require(compressed == size)
            result += ApkEntry(name, method, offset, compressed, size, local)
            cursor = next
        }
        require(cursor == layout.eocdOffset)
        val sorted = result.sortedBy { it.localOffset }
        require(sorted.first().localOffset == 0L) { "Unexpected ZIP prefix" }
        sorted.zipWithNext().forEach { (a, b) -> require(a.dataOffset + a.compressedSize <= b.localOffset) { "Overlapping ZIP entries" } }
        return result
    }

    /** Validates archive before and after signing, including every original raw/binary asset. */
    fun check(apk: File, rawFace: RawFace, limits: BuildLimits, signed: Boolean) {
        require(apk.isFile && apk.length() in 1..limits.maxApkBytes)
        val listing = RandomAccessFile(apk, "r").use { f ->
            val l = layout(f)
            val block = signingBlockStart(f, l)
            require((block != null) == signed) { "Unexpected APK signature state" }
            entries(f, l, block ?: l.centralOffset, limits)
        }
        val byPath = listing.associateBy { it.name }
        val table = byPath["resources.arsc"] ?: error("Missing resources.arsc")
        require(table.method == 0 && table.dataOffset % 4 == 0L) { "resources.arsc must be STORED and 4-byte aligned" }
        require(listing.all { it.method != 0 || it.dataOffset % 4 == 0L }) {
            "Every STORED APK entry must be 4-byte aligned"
        }
        require("AndroidManifest.xml" in byPath)
        val expected = rawFace.resources.filterNot { it.path.startsWith("res/values/") || it.path.startsWith("res/values-") }.associateBy { it.path }
        require(byPath.keys == expected.keys + setOf("AndroidManifest.xml", "resources.arsc")) { "APK contains missing/unexpected entries" }
        ZipFile(apk).use { zip ->
            require(zip.size() == listing.size)
            for (entry in listing) {
                val z = zip.getEntry(entry.name) ?: error("ZIP entry missing")
                require(z.size == entry.size && z.method == entry.method && z.compressedSize == entry.compressedSize)
                val expectedBlob = expected[entry.name]
                if (entry.name == "AndroidManifest.xml" || entry.name.startsWith("res/xml/")) {
                    val data = zip.getInputStream(z).use { it.readBytesBounded(entry.size) }
                    BinaryManifest.checkXml(data)
                    if (entry.name == "AndroidManifest.xml") BinaryManifest.checkAgainstRaw(data, rawFace.androidManifest)
                } else if (entry.name == "resources.arsc") {
                    val data = zip.getInputStream(z).use { it.readBytesBounded(entry.size) }
                    require(data.size >= 12 && data.u16(0) == 2 && data.u32(4) == data.size.toLong()) { "Invalid resources.arsc root chunk" }
                } else {
                    require(expectedBlob != null)
                    val digest = MessageDigest.getInstance("SHA-256")
                    zip.getInputStream(z).use { input ->
                        val buf = ByteArray(64 * 1024); var total = 0L
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            total += n; require(total <= entry.size)
                            digest.update(buf, 0, n)
                        }
                        require(total == entry.size)
                    }
                    require(entry.size == expectedBlob.bytes.size.toLong() &&
                        digest.digest().contentEquals(MessageDigest.getInstance("SHA-256").digest(expectedBlob.bytes))) {
                        "APK modified raw resource: ${entry.name}"
                    }
                }
            }
        }
    }
}

private fun java.io.InputStream.readBytesBounded(expected: Long): ByteArray {
    require(expected in 1..128L * 1024 * 1024)
    val out = ByteArray(expected.toInt())
    var offset = 0
    while (offset < out.size) {
        val n = read(out, offset, out.size - offset)
        require(n > 0) { "Truncated ZIP entry" }
        offset += n
    }
    require(read() < 0) { "ZIP entry exceeds declared size" }
    return out
}

/** Limited binary AXML parser: verifies package/version/SDK/watch-face property, not a general AAPT parser. */
internal object BinaryManifest {
    private const val ANDROID = "http://schemas.android.com/apk/res/android"
    private data class Chunk(val type: Int, val start: Int, val header: Int, val end: Int)
    private fun chunk(data: ByteArray, start: Int, limit: Int): Chunk {
        require(start >= 0 && start + 8 <= limit)
        val header = data.u16(start + 2); val size = data.u32(start + 4)
        require(header >= 8 && size >= header && size <= limit - start)
        return Chunk(data.u16(start), start, header, start + size.toInt())
    }
    fun checkXml(data: ByteArray) {
        val c = chunk(data, 0, data.size)
        require(c.type == 3 && c.end == data.size) { "Invalid compiled XML" }
    }
    private fun pool(data: ByteArray, c: Chunk): List<String> {
        require(c.header >= 28)
        val count = data.u32(c.start + 8).toInt()
        val styleCount = data.u32(c.start + 12)
        val flags = data.u32(c.start + 16)
        val stringsStart = data.u32(c.start + 20).toInt()
        require(count in 0..65536 && styleCount == 0L && stringsStart >= c.header + count * 4 && c.start + stringsStart <= c.end)
        val utf8 = flags and 256L != 0L
        fun length8(start: Int): Pair<Int, Int> {
            require(start < c.end)
            val first = data[start].toInt() and 255
            return if (first and 128 == 0) first to start + 1 else {
                require(start + 1 < c.end)
                ((first and 127) shl 8 or (data[start + 1].toInt() and 255)) to start + 2
            }
        }
        return (0 until count).map { i ->
            val relative = data.u32(c.start + c.header + i * 4)
            require(relative <= c.end - c.start - stringsStart)
            var cursor = c.start + stringsStart + relative.toInt()
            if (utf8) {
                cursor = length8(cursor).second
                val (n, begin) = length8(cursor)
                require(begin + n < c.end && data[begin + n] == 0.toByte())
                String(data, begin, n, Charsets.UTF_8)
            } else {
                require(cursor + 2 <= c.end)
                var len = data.u16(cursor); cursor += 2
                if (len and 0x8000 != 0) {
                    require(cursor + 2 <= c.end); len = ((len and 0x7fff) shl 16) or data.u16(cursor); cursor += 2
                }
                require(len >= 0 && len <= (c.end - cursor - 2) / 2 && data.u16(cursor + 2 * len) == 0)
                String(data, cursor, len * 2, Charsets.UTF_16LE)
            }
        }
    }
    fun checkAgainstRaw(compiled: ByteArray, raw: ByteArray) {
        checkXml(compiled)
        val original = RawPolicy.parseXml(raw)
        val orig = original.documentElement
        fun exact(tag: String, name: String, actual: String?) {
            val el = if (tag == "manifest") orig else original.getElementsByTagName(tag).item(0) as org.w3c.dom.Element
            val expected = if (name == "package") el.getAttribute(name) else el.getAttributeNS(ANDROID, name)
            require(actual == expected) { "Compiled manifest attribute changed: $tag/$name" }
        }
        var strings: List<String>? = null
        var offset = compiled.u16(2)
        var rootSeen = false; var sdkSeen = false; var appSeen = false; var versionSeen = false
        while (offset < compiled.size) {
            val c = chunk(compiled, offset, compiled.size)
            if (c.type == 1) strings = pool(compiled, c)
            if (c.type == 0x0102) {
                val p = strings ?: error("Missing AXML string pool")
                fun str(index: Long): String? = if (index == 0xffffffffL) null else {
                    require(index < p.size); p[index.toInt()]
                }
                val ext = c.start + c.header
                require(ext + 20 <= c.end)
                val name = str(compiled.u32(ext + 4)) ?: error("Missing AXML name")
                val attrStart = compiled.u16(ext + 8)
                val attrSize = compiled.u16(ext + 10)
                val attrCount = compiled.u16(ext + 12)
                require(attrStart >= 20 && attrSize >= 20 && ext + attrStart + attrSize.toLong() * attrCount <= c.end)
                val attrs = HashMap<String, String>()
                repeat(attrCount) { i ->
                    val a = ext + attrStart + i * attrSize
                    val ns = str(compiled.u32(a))
                    val key = str(compiled.u32(a + 4)) ?: error("Missing AXML attribute name")
                    val rawValue = str(compiled.u32(a + 8))
                    val type = compiled[a + 15].toInt() and 255
                    val value = compiled.u32(a + 16)
                    val actual = when (type) {
                        3 -> str(value) ?: ""
                        0x12 -> if (value == 0L) "false" else "true"
                        0x10, 0x11 -> value.toString()
                        else -> rawValue ?: value.toString()
                    }
                    require(attrs.put((if (ns == ANDROID) "android:" else "") + key, actual) == null)
                }
                when (name) {
                    "manifest" -> {
                        require(!rootSeen); rootSeen = true
                        exact("manifest", "package", attrs["package"])
                        exact("manifest", "versionCode", attrs["android:versionCode"])
                        exact("manifest", "versionName", attrs["android:versionName"])
                    }
                    "uses-sdk" -> {
                        require(!sdkSeen); sdkSeen = true
                        exact("uses-sdk", "minSdkVersion", attrs["android:minSdkVersion"])
                        exact("uses-sdk", "targetSdkVersion", attrs["android:targetSdkVersion"])
                    }
                    "application" -> {
                        require(!appSeen); appSeen = true
                        require(attrs["android:hasCode"] == "false")
                    }
                    "property" -> if (attrs["android:name"] == "com.google.wear.watchface.format.version") {
                        require(!versionSeen); versionSeen = true
                        val originalProperties = original.getElementsByTagName("property")
                        val expected = (0 until originalProperties.length).map { originalProperties.item(it) as org.w3c.dom.Element }
                            .first { it.getAttributeNS(ANDROID, "name") == "com.google.wear.watchface.format.version" }.getAttributeNS(ANDROID, "value")
                        require(attrs["android:value"] == expected) { "Compiled WFF version changed" }
                    }
                    "uses-feature", "meta-data" -> Unit
                    else -> error("Unexpected compiled manifest node: $name")
                }
            }
            offset = c.end
        }
        require(offset == compiled.size && rootSeen && sdkSeen && appSeen && versionSeen)
    }
}
