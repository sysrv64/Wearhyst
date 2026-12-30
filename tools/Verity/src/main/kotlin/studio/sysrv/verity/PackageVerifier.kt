package studio.sysrv.verity

import java.io.*
import java.nio.file.*
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.ZipFile
import javax.imageio.ImageIO
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

data class PackageLimits(
    val maxEntries: Int = 20_000,
    val maxEntryBytes: Long = 128L shl 20,
    val maxTotalBytes: Long = 768L shl 20,
    val maxXmlBytes: Int = 32 shl 20,
    val maxXmlNodes: Int = 400_000,
    val maxXmlDepth: Int = 128,
    val maxPixelCount: Long = 16_777_216,
    val requireGeneratedAssets: Boolean = true,
    val requireCredits: Boolean = false,
    val aapt2: Path? = null,
    val expectedWffVersion: Int? = null,
) {
    init {
        require(
            maxEntries > 0 &&
                maxEntryBytes > 0 &&
                maxTotalBytes > 0 &&
                maxXmlBytes > 0 &&
                maxXmlNodes > 0 &&
                maxXmlDepth > 0 &&
                maxPixelCount > 0
        )
        require(expectedWffVersion == null || expectedWffVersion in 1..5)
    }
}

data class OfficialTools(
    val javaExecutable: Path = Path.of(System.getProperty("java.home"), "bin", "java"),
    val schemaJar: Path? = null,
    val memoryJar: Path? = null,
    val pushJar: Path? = null,
    val apksigner: Path? = null,
    val zipalign: Path? = null,
    val timeoutSeconds: Long = 90,
    val pushClientPackage: String? = null,
) {
    init {
        require(timeoutSeconds in 1..600)
    }
}

object PackageVerifier {
    private val android = "http://schemas.android.com/apk/res/android"
    private val namePattern = Regex("[a-z][a-z0-9_]*")
    private val configRef = Regex("""\[CONFIGURATION\.([A-Za-z_][A-Za-z0-9_]*)(?:\.[^\]]*)?\]""")
    private val androidRef =
        Regex("""@(?:\+)?(drawable|mipmap|font|raw|string|xml|color)/([a-z][a-z0-9_]*)""")

    private fun validPath(path: String): Boolean =
        path.length in 1..4096 &&
            !path.startsWith('/') &&
            '\\' !in path &&
            ':' !in path &&
            path.none { it.code < 32 || it.code == 127 } &&
            path.split('/').all { it.isNotEmpty() && it != "." && it != ".." }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun Element.attr(name: String): String = getAttribute(name)

    private fun Element.android(name: String): String = getAttributeNS(android, name)

    private fun Element.children(): List<Element> =
        (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

    private fun xml(bytes: ByteArray, limits: PackageLimits): Element {
        require(bytes.size <= limits.maxXmlBytes) { "XML exceeds limit" }
        val f = DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = true
        f.isXIncludeAware = false
        f.isExpandEntityReferences = false
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        f.setFeature("http://xml.org/sax/features/external-general-entities", false)
        f.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        f.setAttribute(
            "http://www.oracle.com/xml/jaxp/properties/maxElementDepth",
            limits.maxXmlDepth,
        )
        val builder = f.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> throw IOException("External entity forbidden") }
        builder.setErrorHandler(
            object : DefaultHandler() {
                override fun error(e: SAXParseException) {
                    throw e
                }

                override fun fatalError(e: SAXParseException) {
                    throw e
                }
            }
        )
        val root = builder.parse(ByteArrayInputStream(bytes)).documentElement
        var count = 0
        val stack = ArrayDeque<Pair<Element, Int>>()
        stack.add(root to 1)
        while (stack.isNotEmpty()) {
            val (n, d) = stack.removeLast()
            require(++count <= limits.maxXmlNodes && d <= limits.maxXmlDepth) {
                "XML complexity exceeds limit"
            }
            n.children().forEach { stack.add(it to d + 1) }
        }
        return root
    }

    private fun all(root: Element): Sequence<Element> = sequence {
        val stack = ArrayDeque<Element>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val el = stack.removeLast()
            yield(el)
            el.children().asReversed().forEach(stack::addLast)
        }
    }

    private interface Fileset : Closeable {
        fun list(): Set<String>

        fun read(name: String, max: Long): ByteArray

        fun size(name: String): Long

        override fun close() {}
    }

    private fun limited(input: InputStream, max: Long): ByteArray = input.use {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16384)
        var total = 0L
        while (true) {
            val n = it.read(buffer)
            if (n < 0) break
            total += n
            require(total <= max && total <= Int.MAX_VALUE) { "Entry exceeds read budget" }
            out.write(buffer, 0, n)
        }
        out.toByteArray()
    }

    fun verify(path: Path, limits: PackageLimits = PackageLimits()): List<Finding> {
        val results = mutableListOf<Finding>()
        fun report(s: Severity, c: String, l: String, m: String, w: String? = null) {
            if (results.size < 4000) results += Finding(s, c, l, m, w)
            else if (results.size == 4000)
                results +=
                    Finding(
                        Severity.ERROR,
                        "FINDING_LIMIT",
                        path.toString(),
                        "Finding budget exhausted; audit incomplete.",
                    )
        }
        fun error(c: String, l: String, m: String, w: String? = null) =
            report(Severity.ERROR, c, l, m, w)
        val prefix = path.toString()
        try {
            val dirs = Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
            if (Files.isSymbolicLink(path)) {
                error("SYMLINK", prefix, "Input is a symbolic link.")
                return results
            }
            val seen = linkedMapOf<String, Long>()
            val aliases = mutableSetOf<String>()
            var total = 0L
            fun register(name: String, size: Long): Boolean {
                if (!validPath(name)) {
                    error("UNSAFE_PATH", name, "Noncanonical or unsafe entry path")
                    return false
                }
                if (!aliases.add(name.lowercase(Locale.ROOT))) {
                    error("DUPLICATE_ENTRY", name, "Duplicate or case-colliding package path")
                    return false
                }
                if (size < 0 || size > limits.maxEntryBytes) {
                    error(
                        "ENTRY_LIMIT",
                        name,
                        "Entry size missing or exceeds configured limit",
                        size.toString(),
                    )
                    return false
                }
                if (size > limits.maxTotalBytes - total) {
                    error("TOTAL_LIMIT", name, "Total expanded size exceeds limit")
                    return false
                }
                seen[name] = size
                total += size
                return true
            }
            val input: Fileset =
                if (dirs) {
                    Files.walk(path, limits.maxXmlDepth).use { stream ->
                        val it = stream.iterator()
                        var count = 0
                        while (it.hasNext()) {
                            val f = it.next()
                            if (f == path) continue
                            if (++count > limits.maxEntries) {
                                error("ENTRY_COUNT", prefix, "Directory entry count exceeds limit")
                                break
                            }
                            val n = path.relativize(f).joinToString("/")
                            when {
                                Files.isSymbolicLink(f) ->
                                    error("SYMLINK", n, "Symbolic links forbidden.")
                                Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS) ->
                                    register(n, Files.size(f))
                                Files.isDirectory(f, LinkOption.NOFOLLOW_LINKS) ->
                                    if (!validPath(n)) error("UNSAFE_PATH", n, "Unsafe directory.")
                                else -> error("SPECIAL_ENTRY", n, "Special file forbidden.")
                            }
                        }
                    }
                    object : Fileset {
                        override fun list() = seen.keys

                        override fun read(name: String, max: Long) =
                            limited(
                                Files.newInputStream(path.resolve(name), LinkOption.NOFOLLOW_LINKS),
                                max,
                            )

                        override fun size(name: String) = seen[name] ?: -1
                    }
                } else {
                    require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                        "Input file not found"
                    }
                    // java.util.zip does not expose Unix mode bits; verify the bounded central
                    // directory before trusting it.
                    checkZipModes(path, limits).forEach { (code, entry, message) ->
                        error(code, entry, message)
                    }
                    val zip = ZipFile(path.toFile())
                    try {
                        val entries = linkedMapOf<String, java.util.zip.ZipEntry>()
                        var count = 0
                        var actualTotal = 0L
                        val en = zip.entries()
                        while (en.hasMoreElements()) {
                            val e = en.nextElement()
                            if (++count > limits.maxEntries) {
                                error("ENTRY_COUNT", prefix, "ZIP entry count exceeds limit")
                                break
                            }
                            val n = e.name.removeSuffix("/")
                            if (e.isDirectory) {
                                if (!validPath(n)) error("UNSAFE_PATH", e.name, "Unsafe directory.")
                                else if (!aliases.add(n.lowercase(Locale.ROOT)))
                                    error(
                                        "DUPLICATE_ENTRY",
                                        e.name,
                                        "Duplicate or colliding directory",
                                    )
                                continue
                            }
                            if (!register(n, e.size)) continue
                            require(e.method == 0 || e.method == 8) {
                                "Unsupported ZIP compression method for $n"
                            }
                            val crc = CRC32()
                            var actual = 0L
                            zip.getInputStream(e).use { s ->
                                val b = ByteArray(16384)
                                while (true) {
                                    val got = s.read(b)
                                    if (got < 0) break
                                    actual += got
                                    actualTotal += got
                                    require(
                                        actual <= e.size &&
                                            actual <= limits.maxEntryBytes &&
                                            actualTotal <= limits.maxTotalBytes
                                    ) {
                                        "ZIP expansion exceeds limits: $n"
                                    }
                                    crc.update(b, 0, got)
                                }
                            }
                            if (actual != e.size || crc.value != e.crc)
                                error("ZIP_INTEGRITY", n, "Expanded size or CRC mismatch")
                            entries[n] = e
                        }
                        object : Fileset {
                            override fun list() = seen.keys

                            override fun read(name: String, max: Long) =
                                limited(zip.getInputStream(entries.getValue(name)), max)

                            override fun size(name: String) = seen[name] ?: -1

                            override fun close() = zip.close()
                        }
                    } catch (e: Exception) {
                        zip.close()
                        throw e
                    }
                }
            input.use { fs ->
                val names = fs.list()
                val folded = names.map { it.lowercase(Locale.ROOT) }.toHashSet()
                for (n in names) {
                    var parent = n.substringBeforeLast('/', "")
                    while (parent.isNotEmpty()) {
                        if (parent.lowercase(Locale.ROOT) in folded)
                            error(
                                "PATH_COLLISION",
                                n,
                                "A regular file is also an ancestor directory",
                                parent,
                            )
                        parent = parent.substringBeforeLast('/', "")
                    }
                }
                val apk =
                    !dirs && (path.toString().endsWith(".apk", true) || "resources.arsc" in names)
                val resourceIds = mutableMapOf<String, Pair<String, String>>()
                var binaryTableVerified = false
                if (apk && "resources.arsc" in names) {
                    if (limits.aapt2 == null)
                        report(
                            Severity.BLOCKED,
                            "APK_RESOURCE_TABLE",
                            prefix,
                            "AAPT2 required to resolve compiled Android resource table.",
                        )
                    else
                        try {
                            val dump =
                                boundedCommand(
                                    limits.aapt2,
                                    listOf("dump", "resources", path.toString()),
                                    8 shl 20,
                                )
                            val r =
                                Regex(
                                    """^\s*resource (0x[0-9a-fA-F]+) ([a-zA-Z_]+)/([a-zA-Z0-9_]+)(?:\s.*)?$"""
                                )
                            val fileRecord = Regex("""^\s*\([^)]*\) \(file\) (\S+)(?: .*?)?$""")
                            for (line in dump.lineSequence()) {
                                val match = r.matchEntire(line)
                                if (match != null) {
                                    val id = match.groupValues[1].lowercase(Locale.ROOT)
                                    val value = match.groupValues[2] to match.groupValues[3]
                                    require(resourceIds.put(id, value) == null) {
                                        "Duplicate compiled resource ID: $id"
                                    }
                                }
                                val file = fileRecord.matchEntire(line)?.groupValues?.get(1)
                                if (file != null && (!validPath(file) || file !in names))
                                    error(
                                        "APK_RESOURCE_FILE",
                                        file,
                                        "Compiled resource table references a missing or unsafe file",
                                    )
                            }
                            require(resourceIds.isNotEmpty()) {
                                "No resource ID mappings in AAPT2 dump"
                            }
                            binaryTableVerified = true
                        } catch (e: Exception) {
                            error(
                                "APK_RESOURCE_TABLE",
                                prefix,
                                e.message ?: "Resource table dump failed",
                            )
                        }
                }
                fun readXml(name: String, required: Boolean = true): Element? {
                    if (name !in names) {
                        if (required) error("MISSING_XML", name, "Required XML absent")
                        return null
                    }
                    try {
                        val bytes = fs.read(name, limits.maxXmlBytes.toLong())
                        if (bytes.size >= 4 && bytes[0] == 3.toByte() && bytes[1] == 0.toByte()) {
                            if (limits.aapt2 == null) {
                                report(
                                    Severity.BLOCKED,
                                    "BINARY_XML",
                                    name,
                                    "Binary Android XML requires AAPT2 validation.",
                                )
                                return null
                            }
                            return binaryTree(limits.aapt2, path, name, resourceIds, limits)
                        }
                        return xml(bytes, limits)
                    } catch (e: Exception) {
                        error("XML_INVALID", name, e.message?.take(500) ?: "XML parse failure")
                        return null
                    }
                }
                for (n in names) {
                    val low = n.lowercase(Locale.ROOT)
                    if (
                        (apk || n.startsWith("res/")) &&
                            (low.endsWith(".dex") ||
                                low.endsWith(".so") ||
                                low.startsWith("lib/") ||
                                low.endsWith(".class") ||
                                low.endsWith(".jar") ||
                                low.endsWith(".apk"))
                    )
                        error(
                            "EXECUTABLE_CONTENT",
                            n,
                            "Resource-only watch face must not contain executable code",
                        )
                }
                val resources = resourceIds.values.toMutableSet()
                for (n in names) {
                    val p = n.split('/')
                    if (p.size == 3 && p[0] == "res") {
                        val kind = p[1].substringBefore('-')
                        val key = p[2].substringBefore('.')
                        if (kind in setOf("drawable", "mipmap", "font", "raw", "xml", "color")) {
                            if (!namePattern.matches(key))
                                error("RESOURCE_NAME", n, "Invalid resource entry name")
                            resources += kind to key
                        }
                        if (kind == "values" && n.endsWith(".xml")) {
                            readXml(n, false)?.children()?.forEach { e ->
                                if (e.attr("name").isNotBlank())
                                    resources +=
                                        (if (e.tagName == "item") e.attr("type") else e.tagName) to
                                            e.attr("name")
                            }
                        }
                    }
                }
                val generated = mutableSetOf<String>()
                var generatedMissing = 0
                if ("generated-assets.json" in names)
                    try {
                        val manifest =
                            Json(
                                    fs.read("generated-assets.json", limits.maxXmlBytes.toLong())
                                        .toString(Charsets.UTF_8)
                                )
                                .parse() as? Map<*, *> ?: error("Manifest must be a JSON object")
                        val rows =
                            manifest["files"] as? List<*>
                                ?: throw IOException("Missing files array")
                        for (row in rows) {
                            val m =
                                row as? Map<*, *>
                                    ?: throw IOException("Asset record must be object")
                            val n = m["path"] as? String ?: throw IOException("Asset path absent")
                            if (
                                !validPath(n) ||
                                    !(n.startsWith("res/") || n.startsWith("source/")) ||
                                    !generated.add(n)
                            ) {
                                error("ASSET_PATH", n, "Invalid or duplicate generated asset path")
                                continue
                            }
                            val p = n.split('/')
                            if (p.size == 3 && p[0] == "res")
                                resources += p[1].substringBefore('-') to p[2].substringBefore('.')
                            val sha = m["sha256"] as? String
                            val rgba = m["rgba_sha256"] as? String
                            if (
                                (sha == null && rgba == null) ||
                                    listOfNotNull(sha, rgba).any {
                                        !it.matches(Regex("[0-9a-f]{64}"))
                                    }
                            ) {
                                error("ASSET_HASH_FORMAT", n, "Missing or malformed SHA-256")
                                continue
                            }
                            if (n !in names) {
                                generatedMissing++
                                continue
                            }
                            val bytes = fs.read(n, limits.maxEntryBytes)
                            if (
                                sha != null &&
                                    hex(MessageDigest.getInstance("SHA-256").digest(bytes)) != sha
                            )
                                error("ASSET_HASH", n, "Asset byte hash mismatch")
                            if (rgba != null) {
                                try {
                                    ImageIO.createImageInputStream(ByteArrayInputStream(bytes))
                                        .use { stream ->
                                            require(stream != null) { "Image stream unavailable" }
                                            val readers = ImageIO.getImageReaders(stream)
                                            if (!readers.hasNext()) {
                                                report(
                                                    Severity.BLOCKED,
                                                    "ASSET_DECODER",
                                                    n,
                                                    "No decoder for RGBA verification",
                                                )
                                                return@use
                                            }
                                            val r = readers.next()
                                            try {
                                                r.input = stream
                                                val w = r.getWidth(0)
                                                val h = r.getHeight(0)
                                                require(
                                                    w > 0 &&
                                                        h > 0 &&
                                                        w.toLong() * h <= limits.maxPixelCount
                                                ) {
                                                    "Image dimensions exceed limit"
                                                }
                                                val dw = (m["width"] as? Number)?.toLong()
                                                val dh = (m["height"] as? Number)?.toLong()
                                                if (dw != w.toLong() || dh != h.toLong())
                                                    error(
                                                        "ASSET_DIMENSIONS",
                                                        n,
                                                        "Declared image dimensions mismatch",
                                                    )
                                                val img = r.read(0)
                                                val digest = MessageDigest.getInstance("SHA-256")
                                                val line = IntArray(w)
                                                val out = ByteArray(w * 4)
                                                for (y in 0 until h) {
                                                    img.getRGB(0, y, w, 1, line, 0, w)
                                                    for (x in 0 until w) {
                                                        val c = line[x]
                                                        out[x * 4] = (c ushr 16).toByte()
                                                        out[x * 4 + 1] = (c ushr 8).toByte()
                                                        out[x * 4 + 2] = c.toByte()
                                                        out[x * 4 + 3] = (c ushr 24).toByte()
                                                    }
                                                    digest.update(out)
                                                }
                                                if (hex(digest.digest()) != rgba)
                                                    error(
                                                        "ASSET_RGBA_HASH",
                                                        n,
                                                        "Decoded RGBA SHA-256 mismatch",
                                                    )
                                            } finally {
                                                r.dispose()
                                            }
                                        }
                                } catch (e: Exception) {
                                    error("ASSET_IMAGE", n, e.message ?: "Image validation failed")
                                }
                            }
                        }
                    } catch (e: Exception) {
                        error(
                            "ASSET_MANIFEST",
                            "generated-assets.json",
                            e.message ?: "Invalid asset manifest",
                        )
                    }
                if (generatedMissing > 0)
                    report(
                        if (limits.requireGeneratedAssets) Severity.BLOCKED else Severity.INFO,
                        "GENERATED_ASSETS_ABSENT",
                        "generated-assets.json",
                        "$generatedMissing generated assets absent; generation and pixel verification required.",
                    )
                // The cleaned catalogue keeps reproducible shared font inputs outside face
                // directories.
                if (dirs) {
                    val lock = path.parent?.resolve("fonts.lock.json")
                    if (lock != null && Files.isRegularFile(lock, LinkOption.NOFOLLOW_LINKS))
                        try {
                            val doc =
                                Json(
                                        limited(
                                                Files.newInputStream(
                                                    lock,
                                                    LinkOption.NOFOLLOW_LINKS,
                                                ),
                                                limits.maxXmlBytes.toLong(),
                                            )
                                            .toString(Charsets.UTF_8)
                                    )
                                    .parse() as Map<*, *>
                            val expected = linkedMapOf<String, String>()
                            val facePrefix = path.fileName.toString() + "/res/font/"
                            fun declare(n: String?, hash: String?) {
                                if (n == null || !n.startsWith(facePrefix)) return
                                require(
                                    validPath(n) &&
                                        hash != null &&
                                        hash.matches(Regex("[0-9a-f]{64}"))
                                ) {
                                    "Invalid font lock entry"
                                }
                                val local = n.removePrefix(path.fileName.toString() + "/")
                                require(expected.put(local, hash) == null) {
                                    "Duplicate font lock destination"
                                }
                            }
                            for (row in (doc["downloads"] as? List<*>).orEmpty()) {
                                val m = row as Map<*, *>
                                for (dest in (m["destinations"] as? List<*>).orEmpty()) declare(
                                    dest as? String,
                                    m["sha256"] as? String,
                                )
                            }
                            for (row in (doc["derived"] as? List<*>).orEmpty()) {
                                val m = row as Map<*, *>
                                for (record in (m["outputs"] as? List<*>).orEmpty()) {
                                    val r = record as Map<*, *>
                                    declare(r["path"] as? String, r["sha256"] as? String)
                                }
                            }
                            var missing = 0
                            for ((local, sha) in expected) {
                                val key = local.substringAfterLast('/').substringBefore('.')
                                resources += "font" to key
                                if (local !in names) missing++
                                else if (
                                    hex(
                                        MessageDigest.getInstance("SHA-256")
                                            .digest(fs.read(local, limits.maxEntryBytes))
                                    ) != sha
                                )
                                    error("FONT_HASH", local, "Pinned font digest mismatch")
                            }
                            if (missing > 0)
                                report(
                                    if (limits.requireGeneratedAssets) Severity.BLOCKED
                                    else Severity.INFO,
                                    "FONT_INPUTS_ABSENT",
                                    "fonts.lock.json",
                                    "$missing pinned fonts not present; download/derivation and digest verification required.",
                                )
                        } catch (e: Exception) {
                            error("FONT_LOCK", lock.toString(), e.message ?: "Invalid font lock")
                        }
                }
                val reportedRefs = mutableSetOf<String>()
                val indexedResources = resourceIds.values.toHashSet()
                fun checkRef(kind: String, key: String, location: String) {
                    if (apk && !binaryTableVerified && kind in setOf("string", "color")) return
                    if (
                        (kind to key) !in
                            (if (apk && binaryTableVerified) indexedResources else resources) &&
                            reportedRefs.add("$kind/$key")
                    )
                        error("MISSING_RESOURCE", location, "Missing $kind/$key")
                }
                val manifest = readXml("AndroidManifest.xml")
                manifest?.let {
                    if (it.tagName != "manifest")
                        error("MANIFEST_ROOT", "AndroidManifest.xml", "Expected manifest")
                    val app = it.children().filter { c -> c.tagName == "application" }
                    if (app.size != 1 || app.singleOrNull()?.android("hasCode") != "false")
                        error(
                            "MANIFEST_CODE",
                            "AndroidManifest.xml",
                            "Exactly one application with android:hasCode=false required",
                        )
                    if (
                        it.children().none { e ->
                            e.tagName == "uses-feature" &&
                                e.android("name") == "android.hardware.type.watch" &&
                                e.android("required") != "false"
                        }
                    )
                        error(
                            "MANIFEST_WATCH",
                            "AndroidManifest.xml",
                            "Required hardware watch feature missing",
                        )
                    val version =
                        app.flatMap { e -> e.children() }
                            .filter { e ->
                                e.android("name") == "com.google.wear.watchface.format.version"
                            }
                    val declaredVersion = version.singleOrNull()?.android("value")?.toIntOrNull()
                    if (
                        version.size != 1 ||
                            declaredVersion !in 1..5 ||
                            version.singleOrNull()?.tagName != "property"
                    )
                        error(
                            "MANIFEST_WFF_VERSION",
                            "AndroidManifest.xml",
                            "One WFF version 1–5 property required",
                        )
                    if (
                        limits.expectedWffVersion != null &&
                            declaredVersion != limits.expectedWffVersion
                    )
                        error(
                            "MANIFEST_PROFILE",
                            "AndroidManifest.xml",
                            "Declared WFF version differs from requested profile",
                            "declared=$declaredVersion expected=${limits.expectedWffVersion}",
                        )
                    if (
                        app.flatMap { e -> e.children() }
                            .any { e ->
                                e.tagName in
                                    setOf(
                                        "service",
                                        "activity",
                                        "receiver",
                                        "provider",
                                        "activity-alias",
                                    )
                            }
                    )
                        error(
                            "MANIFEST_COMPONENT",
                            "AndroidManifest.xml",
                            "Executable Android component in resource-only face",
                        )
                }
                val faceName =
                    names.firstOrNull { it == "res/raw/watchface.xml" }
                        ?: names.firstOrNull {
                            it.matches(Regex("res/raw(?:-[a-z0-9]+)*/watchface\\.xml"))
                        }
                        ?: "res/raw/watchface.xml"
                val face = readXml(faceName)
                if (face != null) {
                    if (face.tagName != "WatchFace")
                        error("FACE_ROOT", faceName, "Expected WatchFace element")
                    if (
                        face.attr("width").toIntOrNull()?.let { it > 0 } != true ||
                            face.attr("height").toIntOrNull()?.let { it > 0 } != true
                    )
                        error(
                            "FACE_DIMENSIONS",
                            faceName,
                            "Positive integer design dimensions required",
                        )
                    val configs = mutableMapOf<String, Element>()
                    val cfg =
                        face
                            .children()
                            .filter { it.tagName == "UserConfigurations" }
                            .asSequence()
                            .flatMap { all(it) }
                            .filter {
                                it.tagName in
                                    setOf(
                                        "ListConfiguration",
                                        "ColorConfiguration",
                                        "BooleanConfiguration",
                                    )
                            }
                            .toList()
                    for (c in cfg) {
                        val id = c.attr("id")
                        if (id.isBlank() || configs.put(id, c) != null)
                            error("CONFIG_ID", faceName, "Blank or duplicate configuration", id)
                        if (c.tagName != "BooleanConfiguration") {
                            val options =
                                c.children()
                                    .filter { it.tagName.endsWith("Option") }
                                    .map { it.attr("id") }
                            if (
                                options.isEmpty() ||
                                    options.any { it.isBlank() } ||
                                    options.distinct().size != options.size
                            )
                                error(
                                    "CONFIG_OPTIONS",
                                    faceName,
                                    "Missing or duplicate option IDs",
                                    id,
                                )
                            if (c.attr("defaultValue") !in options)
                                error(
                                    "CONFIG_DEFAULT",
                                    faceName,
                                    "Default option is not declared",
                                    id,
                                )
                        } else if (
                            c.attr("defaultValue").uppercase(Locale.ROOT) !in setOf("TRUE", "FALSE")
                        )
                            error("CONFIG_DEFAULT", faceName, "Invalid boolean default", id)
                    }
                    val slots = mutableSetOf<String>()
                    for (e in FlavorSupport.sceneSlots(face)) {
                        val id = e.attr("slotId")
                        if (id.toIntOrNull() == null || !slots.add(id))
                            error(
                                "COMPLICATION_ID",
                                faceName,
                                "Malformed or duplicate scene complication slot ID",
                                id,
                            )
                    }
                    try {
                        FlavorSupport.read(face)
                    } catch (e: IllegalArgumentException) {
                        error("FLAVOR_REFERENCE", faceName, e.message.orEmpty())
                    }
                    var ambient = false
                    for (e in all(face)) {
                        if (e.tagName == "Variant" && e.attr("mode") == "AMBIENT") ambient = true
                        if (e.tagName in setOf("Image", "SequenceImages", "Character", "Word")) {
                            val resource = e.attr("resource")
                            if (namePattern.matches(resource))
                                checkRef("drawable", resource, faceName)
                        }
                        if (e.tagName == "Font") {
                            val f = e.attr("family")
                            if (
                                namePattern.matches(f) &&
                                    f !in
                                        setOf(
                                            "sans",
                                            "sans-serif",
                                            "serif",
                                            "monospace",
                                            "cursive",
                                            "casual",
                                        )
                            )
                                checkRef("font", f, faceName)
                        }
                        for (i in 0 until e.attributes.length) {
                            val v = e.attributes.item(i).nodeValue
                            for (r in configRef.findAll(v)) {
                                val id = r.groupValues[1]
                                if (id !in configs && reportedRefs.add("config/$id"))
                                    error(
                                        "UNDECLARED_CONFIG",
                                        faceName,
                                        "Expression references missing configuration",
                                        id,
                                    )
                            }
                            for (r in androidRef.findAll(v)) checkRef(
                                r.groupValues[1],
                                r.groupValues[2],
                                faceName,
                            )
                        }
                        if (
                            e.tagName in
                                setOf(
                                    "ListConfiguration",
                                    "ColorConfiguration",
                                    "BooleanConfiguration",
                                    "ListOption",
                                    "ColorOption",
                                    "ComplicationSlot",
                                )
                        ) {
                            val title = e.attr("displayName")
                            if (namePattern.matches(title)) checkRef("string", title, faceName)
                        }
                    }
                    if (!ambient)
                        report(
                            Severity.BLOCKED,
                            "AOD_UNPROVEN",
                            faceName,
                            "No explicit AMBIENT variant; intentional ambient behavior requires separate proof",
                        )
                    if (all(face).none { it.tagName == "Scene" })
                        error("SCENE_MISSING", faceName, "Watch face Scene absent")
                }
                val infoName =
                    names.firstOrNull { it == "res/xml/watch_face_info.xml" }
                        ?: "res/xml/watch_face_info.xml"
                val info = readXml(infoName)
                info?.let {
                    val preview = it.children().filter { e -> e.tagName == "Preview" }
                    val p = preview.singleOrNull()?.attr("value") ?: ""
                    val m = androidRef.matchEntire(p)
                    if (
                        it.tagName != "WatchFaceInfo" ||
                            preview.size != 1 ||
                            m == null ||
                            m.groupValues[1] !in setOf("drawable", "mipmap")
                    )
                        error(
                            "PREVIEW_REQUIRED",
                            infoName,
                            "Exactly one drawable/mipmap preview required",
                        )
                    else checkRef(m.groupValues[1], m.groupValues[2], infoName)
                    val hasFlavors =
                        face
                            ?.children()
                            ?.filter { e -> e.tagName == "UserConfigurations" }
                            ?.any { e -> e.children().any { it.tagName == "Flavors" } } == true
                    if (hasFlavors) {
                        for (tag in listOf("MultipleInstancesAllowed", "FlavorsSupported")) {
                            if (
                                it.children()
                                    .singleOrNull { e -> e.tagName == tag }
                                    ?.attr("value") != "true"
                            )
                                error(
                                    "FLAVOR_INFO",
                                    infoName,
                                    "$tag must be true when Flavors are declared",
                                )
                        }
                    }
                }
                if (
                    limits.requireCredits &&
                        names.none {
                            it == "res/raw/awa_licenses.txt" ||
                                it.endsWith("CREDITS-ORIGINAL.md") ||
                                it == "assets/licenses/WATCH-FACES-NOTICE.txt"
                        }
                ) {
                    val parentCredit =
                        path.parent
                            ?.parent
                            ?.resolve("Licenses/Wear-Collection-Source")
                            ?.resolve(path.fileName.toString())
                            ?.resolve("source/CREDITS-ORIGINAL.md")
                    if (
                        parentCredit == null ||
                            !Files.isRegularFile(parentCredit, LinkOption.NOFOLLOW_LINKS)
                    )
                        error("CREDITS_MISSING", prefix, "Required attribution absent")
                }
            }
        } catch (e: Exception) {
            error("PACKAGE_INVALID", prefix, e.message?.take(500) ?: "Package verification failed")
        }
        return results
    }

    private fun boundedCommand(executable: Path, args: List<String>, maxOutput: Int): String {
        require(Files.isRegularFile(executable) && Files.isExecutable(executable)) {
            "AAPT2 executable not available"
        }
        val process =
            ProcessBuilder(listOf(executable.toString()) + args).redirectErrorStream(true).start()
        val bytes = ByteArrayOutputStream()
        var truncated = false
        val reader = Thread {
            try {
                process.inputStream.use { stream ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = stream.read(buf)
                        if (n < 0) break
                        synchronized(bytes) {
                            val remaining = maxOutput - bytes.size()
                            if (n > remaining) truncated = true
                            if (remaining > 0) bytes.write(buf, 0, minOf(remaining, n))
                        }
                    }
                }
            } catch (_: IOException) {
                truncated = true
            }
        }
            .apply {
                isDaemon = true
                start()
            }
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
            process.inputStream.close()
            throw IOException("AAPT2 timed out")
        }
        reader.join(2000)
        val output = synchronized(bytes) { bytes.toString(Charsets.UTF_8) }
        require(process.exitValue() == 0 && !reader.isAlive && !truncated) {
            "AAPT2 dump failed or exceeded output budget"
        }
        return output
    }

    /**
     * Convert only authenticated structure from AAPT2's binary XML tree dump. Unknown dump records
     * fail closed instead of guessing at manifest meaning.
     */
    private fun binaryTree(
        aapt: Path,
        apk: Path,
        name: String,
        ids: Map<String, Pair<String, String>>,
        limits: PackageLimits,
    ): Element {
        val output =
            boundedCommand(
                aapt,
                listOf("dump", "xmltree", apk.toString(), "--file", name),
                limits.maxXmlBytes,
            )
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument()
        val elements = ArrayDeque<Pair<Int, Element>>()
        var count = 0
        for (line in output.lineSequence()) {
            val indent = line.takeWhile { it == ' ' }.length
            val record = line.trim()
            if (record.isBlank() || record.startsWith("N: ")) continue
            if (record.startsWith("E: ")) {
                val tag = record.removePrefix("E: ").substringBefore(" (line=")
                require(tag.matches(Regex("[A-Za-z_][A-Za-z0-9_.-]*"))) {
                    "Unsupported binary XML element"
                }
                val el = doc.createElement(tag)
                while (elements.isNotEmpty() && elements.last().first >= indent) elements
                    .removeLast()
                require(++count <= limits.maxXmlNodes && elements.size < limits.maxXmlDepth) {
                    "Binary XML complexity limit"
                }
                if (elements.isEmpty()) {
                    require(doc.documentElement == null) { "Multiple XML roots" }
                    doc.appendChild(el)
                } else elements.last().second.appendChild(el)
                elements.add(indent to el)
            } else if (record.startsWith("A: ")) {
                require(elements.isNotEmpty() && elements.last().first < indent) {
                    "Detached binary XML attribute"
                }
                val raw = record.removePrefix("A: ")
                val attr = raw.substringBefore('=').substringBefore('(')
                require(raw.contains('=')) { "Invalid binary XML attribute" }
                val datum = raw.substringAfter('=').substringBefore(" (Raw: ").trim()
                val value =
                    if (datum.startsWith('@') && datum.startsWith("@0x")) {
                        val ref = ids[datum.drop(1).lowercase(Locale.ROOT)]
                        if (ref == null) datum else "@${ref.first}/${ref.second}"
                    } else datum.removeSurrounding("\"")
                if (attr.startsWith("$android:")) {
                    val local = attr.removePrefix("$android:")
                    require(!elements.last().second.hasAttributeNS(android, local)) {
                        "Duplicate binary XML attribute"
                    }
                    elements.last().second.setAttributeNS(android, "android:$local", value)
                } else {
                    require(!elements.last().second.hasAttribute(attr)) {
                        "Duplicate binary XML attribute"
                    }
                    elements.last().second.setAttribute(attr, value)
                }
            } else if (!record.startsWith("C: "))
                throw IOException("Unsupported AAPT2 binary XML dump record")
        }
        return doc.documentElement ?: throw IOException("Missing binary XML root")
    }

    /**
     * Parse classic ZIP central headers for external Unix mode and encryption flags.
     * ZIP64/multipart are deliberately refused for small WFF packages.
     */
    private fun checkZipModes(
        path: Path,
        limits: PackageLimits,
    ): List<Triple<String, String, String>> {
        val out = mutableListOf<Triple<String, String, String>>()
        RandomAccessFile(path.toFile(), "r").use { f ->
            fun u16(): Int = f.readUnsignedByte() or (f.readUnsignedByte() shl 8)
            fun u32(): Long = u16().toLong() or (u16().toLong() shl 16)
            val len = f.length()
            require(len >= 22) { "ZIP EOCD missing" }
            val tail = ByteArray(minOf(len, 65557).toInt())
            f.seek(len - tail.size)
            f.readFully(tail)
            fun tail16(i: Int) = (tail[i].toInt() and 255) or ((tail[i + 1].toInt() and 255) shl 8)
            val end =
                (tail.size - 22 downTo 0).firstOrNull { i ->
                    tail[i] == 0x50.toByte() &&
                        tail[i + 1] == 0x4b.toByte() &&
                        tail[i + 2] == 5.toByte() &&
                        tail[i + 3] == 6.toByte() &&
                        i + 22 + tail16(i + 20) == tail.size
                } ?: throw IOException("ZIP EOCD not found")
            val endAbs = len - tail.size + end
            f.seek(endAbs + 4)
            require(u16() == 0 && u16() == 0) { "Multipart ZIP forbidden" }
            val localCount = u16()
            val count = u16()
            val span = u32()
            val offset = u32()
            require(
                count != 65535 &&
                    span != 0xffffffffL &&
                    offset != 0xffffffffL &&
                    localCount == count
            ) {
                "ZIP64 or multipart WFF package unsupported"
            }
            require(count <= limits.maxEntries && offset <= endAbs && span <= endAbs - offset) {
                "ZIP central directory exceeds limits"
            }
            f.seek(offset)
            val ranges = mutableListOf<Pair<Long, Long>>()
            repeat(count) {
                require(u32() == 0x02014b50L) { "Malformed ZIP central directory" }
                val madeBy = u16()
                u16()
                val flags = u16()
                val method = u16()
                u16()
                u16()
                u32()
                val compressed = u32()
                u32()
                val nameLength = u16()
                val extra = u16()
                val comment = u16()
                val disk = u16()
                u16()
                val attrs = u32()
                val localOffset = u32()
                require(
                    disk == 0 &&
                        nameLength in 1..4096 &&
                        f.filePointer + nameLength + extra + comment <= offset + span
                ) {
                    "Malformed ZIP central record"
                }
                val b = ByteArray(nameLength)
                f.readFully(b)
                val name = b.toString(Charsets.UTF_8)
                if (flags and 1 != 0)
                    out += Triple("ZIP_ENCRYPTED", name, "Encrypted ZIP entry not allowed")
                if (madeBy ushr 8 in setOf(3, 19)) {
                    val mode = (attrs ushr 16).toInt() and 0xf000
                    if (mode !in setOf(0, 0x4000, 0x8000))
                        out +=
                            Triple(
                                "ZIP_SPECIAL_ENTRY",
                                name,
                                "Symlink or special Unix entry forbidden",
                            )
                    if (
                        (mode == 0x4000 && !name.endsWith('/')) ||
                            (mode == 0x8000 && name.endsWith('/'))
                    )
                        out +=
                            Triple(
                                "ZIP_MODE_MISMATCH",
                                name,
                                "ZIP directory/file mode conflicts with entry name",
                            )
                }
                val centralNext = f.filePointer + extra + comment
                require(localOffset <= offset - 30 && compressed <= offset - localOffset) {
                    "Invalid ZIP local entry offset"
                }
                f.seek(localOffset)
                require(u32() == 0x04034b50L) { "Invalid ZIP local header" }
                u16()
                val localFlags = u16()
                val localMethod = u16()
                u16()
                u16()
                u32()
                u32()
                u32()
                val localNameLength = u16()
                val localExtra = u16()
                require(
                    localNameLength == nameLength &&
                        localFlags == flags &&
                        localMethod == method &&
                        f.filePointer + localNameLength + localExtra <= offset
                ) {
                    "ZIP local/central metadata disagreement"
                }
                val localName = ByteArray(localNameLength)
                f.readFully(localName)
                require(localName.contentEquals(b)) { "ZIP local/central name disagreement" }
                val dataStart = f.filePointer + localExtra
                require(compressed <= offset - dataStart) { "ZIP entry overlaps central directory" }
                ranges += localOffset to (dataStart + compressed)
                f.seek(centralNext)
            }
            val sorted = ranges.sortedBy { it.first }
            require(sorted.zipWithNext().none { (a, b) -> a.second > b.first }) {
                "Overlapping ZIP local entries"
            }
            require(f.filePointer == offset + span) { "ZIP central directory size mismatch" }
        }
        return out
    }

    /** Check an exact known attribution payload; callers supply the authorized baseline bytes. */
    fun verifyCredit(path: Path, entry: String, expected: ByteArray): List<Finding> {
        if (!validPath(entry))
            return listOf(Finding(Severity.ERROR, "CREDIT_PATH", entry, "Unsafe credit path"))
        return try {
            val bytes =
                if (Files.isDirectory(path))
                    limited(
                        Files.newInputStream(path.resolve(entry), LinkOption.NOFOLLOW_LINKS),
                        8L shl 20,
                    )
                else
                    ZipFile(path.toFile()).use { zip ->
                        limited(
                            zip.getInputStream(
                                zip.getEntry(entry) ?: throw FileNotFoundException(entry)
                            ),
                            8L shl 20,
                        )
                    }
            if (bytes.contentEquals(expected)) emptyList()
            else
                listOf(
                    Finding(
                        Severity.ERROR,
                        "CREDIT_MISMATCH",
                        entry,
                        "Attribution differs from supplied baseline",
                    )
                )
        } catch (e: Exception) {
            listOf(
                Finding(
                    Severity.ERROR,
                    "CREDIT_UNREADABLE",
                    entry,
                    e.message ?: "Cannot read attribution",
                )
            )
        }
    }

    fun verifyOfficial(path: Path, wffVersion: Int, tools: OfficialTools): List<Finding> {
        require(wffVersion in 1..5)
        val out = mutableListOf<Finding>()
        fun run(
            code: String,
            executable: Path?,
            args: List<String>,
            predicate: (String) -> Boolean,
        ) {
            if (
                executable == null ||
                    !Files.isRegularFile(executable) ||
                    !Files.isExecutable(executable)
            ) {
                out +=
                    Finding(
                        Severity.BLOCKED,
                        code,
                        path.toString(),
                        "Required official executable unavailable",
                    )
                return
            }
            try {
                val p =
                    ProcessBuilder(listOf(executable.toString()) + args)
                        .redirectErrorStream(true)
                        .start()
                val data = ByteArrayOutputStream()
                val drain = Thread {
                    try {
                        p.inputStream.use { s ->
                            val b = ByteArray(8192)
                            while (true) {
                                val n = s.read(b)
                                if (n < 0) break
                                synchronized(data) {
                                    if (data.size() < 65536)
                                        data.write(b, 0, minOf(n, 65536 - data.size()))
                                }
                            }
                        }
                    } catch (_: IOException) {}
                }
                    .apply {
                        isDaemon = true
                        start()
                    }
                if (!p.waitFor(tools.timeoutSeconds, TimeUnit.SECONDS)) {
                    p.descendants().forEach { it.destroyForcibly() }
                    p.destroyForcibly()
                    p.inputStream.close()
                    out +=
                        Finding(
                            Severity.BLOCKED,
                            code,
                            path.toString(),
                            "Official validator timed out",
                        )
                    return
                }
                drain.join(2000)
                val log = synchronized(data) { data.toString(Charsets.UTF_8) }
                val ok =
                    p.exitValue() == 0 && !drain.isAlive && data.size() < 65536 && predicate(log)
                out +=
                    Finding(
                        if (ok) Severity.INFO else Severity.ERROR,
                        code,
                        path.toString(),
                        if (ok) "Official validator passed"
                        else "Validator rejected package or did not provide positive confirmation",
                        log.takeLast(1500),
                    )
            } catch (e: Exception) {
                out +=
                    Finding(
                        Severity.BLOCKED,
                        code,
                        path.toString(),
                        e.message ?: "Unable to run official validator",
                    )
            }
        }
        fun jar(code: String, jar: Path?, args: List<String>, predicate: (String) -> Boolean) {
            if (jar == null || !Files.isRegularFile(jar)) {
                out +=
                    Finding(
                        Severity.BLOCKED,
                        code,
                        path.toString(),
                        "Official validator JAR absent",
                    )
                return
            }
            run(
                code,
                tools.javaExecutable,
                listOf("-Xmx512m", "-jar", jar.toString()) + args,
                predicate,
            )
        }
        val apk = Files.isRegularFile(path) && path.toString().endsWith(".apk", true)
        var temp: Path? = null
        try {
            val xmlPath =
                if (Files.isDirectory(path)) path.resolve("res/raw/watchface.xml")
                else {
                    temp = Files.createTempFile("verity-wff-", ".xml")
                    ZipFile(path.toFile()).use { z ->
                        val e =
                            z.getEntry("res/raw/watchface.xml")
                                ?: throw IOException("Watchface XML absent")
                        Files.write(temp, limited(z.getInputStream(e), 32L shl 20))
                    }
                    temp!!
                }
            if (Files.isRegularFile(xmlPath))
                jar(
                    "OFFICIAL_SCHEMA",
                    tools.schemaJar,
                    listOf(wffVersion.toString(), xmlPath.toString()),
                ) { log ->
                    Regex("(?i)\\bPASSED\\s*:").containsMatchIn(log) &&
                        !Regex("(?i)\\b(error|failed|invalid)\\b").containsMatchIn(log)
                }
            else
                out +=
                    Finding(
                        Severity.BLOCKED,
                        "OFFICIAL_SCHEMA",
                        path.toString(),
                        "Watch face XML unavailable",
                    )
        } catch (e: Exception) {
            out +=
                Finding(
                    Severity.BLOCKED,
                    "OFFICIAL_SCHEMA",
                    path.toString(),
                    e.message ?: "Schema validation input unavailable",
                )
        } finally {
            temp?.let { Files.deleteIfExists(it) }
        }
        if (!apk) {
            for (code in
                listOf("OFFICIAL_MEMORY", "OFFICIAL_PUSH", "APK_SIGNATURE", "APK_ALIGNMENT")) out +=
                Finding(Severity.BLOCKED, code, path.toString(), "A built APK is required")
        } else {
            jar(
                "OFFICIAL_MEMORY",
                tools.memoryJar,
                listOf(
                    "--watch-face",
                    path.toString(),
                    "--schema-version",
                    wffVersion.toString(),
                    "--ambient-limit-mb",
                    "10",
                    "--active-limit-mb",
                    "100",
                    "--apply-v1-offload-limitations",
                    "--estimate-optimization",
                ),
            ) { log ->
                Regex("(?i)\\bPASS(?:ED)?\\b").containsMatchIn(log) &&
                    !Regex("(?i)\\bFAIL(?:ED)?\\b").containsMatchIn(log)
            }
            if (tools.pushClientPackage == null)
                out +=
                    Finding(
                        Severity.BLOCKED,
                        "OFFICIAL_PUSH",
                        path.toString(),
                        "Watch Face Push client package required",
                    )
            else
                jar(
                    "OFFICIAL_PUSH",
                    tools.pushJar,
                    listOf("-a", path.toString(), "-p", tools.pushClientPackage),
                ) { log ->
                    log.contains("Validation is successful", true)
                }
            run("APK_SIGNATURE", tools.apksigner, listOf("verify", "--verbose", path.toString())) {
                true
            }
            run("APK_ALIGNMENT", tools.zipalign, listOf("-c", "4", path.toString())) { true }
        }
        return out
    }

    /**
     * Small strict parser used exclusively for generated-asset manifests. Duplicate keys forbidden.
     */
    private class Json(private val s: String) {
        private var i = 0
        private var tokens = 0

        private fun ws() {
            while (i < s.length && s[i] in " \t\r\n") i++
        }

        private fun take(c: Char): Boolean {
            ws()
            if (i < s.length && s[i] == c) {
                i++
                return true
            }
            return false
        }

        private fun must(c: Char) {
            require(take(c)) { "Expected '$c' at JSON offset $i" }
        }

        fun parse(): Any? {
            val v = value(0)
            ws()
            require(i == s.length) { "Trailing JSON content" }
            return v
        }

        private fun value(d: Int): Any? {
            require(d <= 64 && ++tokens <= 500000) { "JSON complexity limit" }
            ws()
            require(i < s.length) { "Unexpected end of JSON" }
            return when (s[i]) {
                '{' -> {
                    i++
                    val m = linkedMapOf<String, Any?>()
                    if (!take('}')) {
                        do {
                            val k = str()
                            must(':')
                            require(!m.containsKey(k)) { "Duplicate JSON key" }
                            m[k] = value(d + 1)
                        } while (take(','))
                        must('}')
                    }
                    m
                }
                '[' -> {
                    i++
                    val a = mutableListOf<Any?>()
                    if (!take(']')) {
                        do {
                            a += value(d + 1)
                        } while (take(','))
                        must(']')
                    }
                    a
                }
                '"' -> str()
                't' -> {
                    literal("true")
                    true
                }
                'f' -> {
                    literal("false")
                    false
                }
                'n' -> {
                    literal("null")
                    null
                }
                else -> {
                    val start = i
                    while (i < s.length && s[i] in "-+0123456789.eE") i++
                    val n = s.substring(start, i)
                    require(n.matches(Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?"))) {
                        "Invalid JSON number"
                    }
                    n.toLongOrNull() ?: n.toDouble().also { require(it.isFinite()) }
                }
            }
        }

        private fun literal(v: String) {
            require(s.startsWith(v, i)) { "Invalid JSON literal" }
            i += v.length
        }

        private fun str(): String {
            must('"')
            val b = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                if (c == '"') return b.toString()
                if (c == '\\') {
                    require(i < s.length)
                    when (val e = s[i++]) {
                        '"',
                        '\\',
                        '/' -> b.append(e)
                        'b' -> b.append('\b')
                        'f' -> b.append('\u000c')
                        'n' -> b.append('\n')
                        'r' -> b.append('\r')
                        't' -> b.append('\t')
                        'u' -> {
                            require(i + 4 <= s.length)
                            b.append(s.substring(i, i + 4).toInt(16).toChar())
                            i += 4
                        }
                        else -> throw IOException("Invalid JSON escape")
                    }
                } else {
                    require(c.code >= 32)
                    b.append(c)
                }
            }
            throw IOException("Unterminated JSON string")
        }
    }
}
