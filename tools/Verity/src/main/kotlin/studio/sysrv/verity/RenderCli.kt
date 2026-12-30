// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import javax.imageio.ImageIO
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** Auditable CLI boundary. A partial host raster is useful for debugging, never a golden. */
object RenderCli {
    private val keyPattern = Regex("[A-Za-z_][A-Za-z0-9_.-]{0,79}")
    private val caseKeys =
        setOf("face", "instant", "zone", "mode", "surface", "target_wff", "viewport")
    private const val MAX_RESOURCE_BYTES = 512L * 1024 * 1024
    private const val MAX_RESOURCE_FILES = 12_000

    private fun fail(message: String): Nothing = throw IllegalArgumentException(message)

    private fun checkedText(path: Path, limit: Long): String {
        require(Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.size(path) in 1..limit) {
            "Invalid input file: $path"
        }
        return Files.readString(path)
    }

    private fun inputs(path: Path): Map<String, String> {
        val data = linkedMapOf<String, String>()
        for ((i, line) in checkedText(path, 65_536).lineSequence().withIndex()) {
            if (line.isBlank() || line.startsWith("#")) continue
            val p = line.indexOf('=')
            require(p > 0) { "Invalid case line ${i+1}" }
            val key = line.substring(0, p)
            val value = line.substring(p + 1)
            require(
                key in caseKeys ||
                    key == "flavor" ||
                    (key.startsWith("cfg.") || key.startsWith("data.")) && keyPattern.matches(key)
            ) {
                "Unknown case key $key"
            }
            require(
                value.isNotBlank() &&
                    value == value.trim() &&
                    value.length <= 1024 &&
                    value.none(Char::isISOControl)
            ) {
                "Invalid case value $key"
            }
            require(data.put(key, value) == null) { "Duplicate case key $key" }
            require(data.size <= 112) { "Case input limit" }
        }
        require(data.keys.containsAll(caseKeys)) { "Incomplete case: ${caseKeys - data.keys}" }
        return data
    }

    private data class FaceSource(
        val root: Path,
        val xml: ByteArray,
        val digest: String,
        val defaults: Map<String, String>,
        val defaultFlavor: String?,
        val flavorOptions: Map<String, Map<String, String>>,
        val declaredWff: Int,
    )

    private fun faceSource(root: Path): FaceSource {
        // Never traverse symlinked resources or use a fallback from another source tree.
        val base = root.toAbsolutePath().normalize()
        require(Files.isDirectory(base, NOFOLLOW_LINKS) && base == base.toRealPath()) {
            "A real, nonsymlink face directory is required"
        }
        val res = base.resolve("res")
        val manifest = base.resolve("AndroidManifest.xml")
        require(Files.isRegularFile(manifest, NOFOLLOW_LINKS) && Files.size(manifest) in 1..65536) {
            "Resource-only manifest required"
        }
        require(Files.isDirectory(res, NOFOLLOW_LINKS)) { "Missing res folder" }
        val raw = res.resolve("raw/watchface.xml")
        require(
            Files.isRegularFile(raw, NOFOLLOW_LINKS) && Files.size(raw) in 1..(16L * 1024 * 1024)
        ) {
            "Missing or oversized WFF XML"
        }
        val paths = Files.walk(res).use { it.limit(MAX_RESOURCE_FILES.toLong() + 2).toList() }
        require(paths.size <= MAX_RESOURCE_FILES) { "Resource count exceeds limit" }
        require(
            paths.none {
                Files.isSymbolicLink(it) ||
                    !Files.isDirectory(it, NOFOLLOW_LINKS) &&
                        !Files.isRegularFile(it, NOFOLLOW_LINKS)
            }
        ) {
            "Nonregular resource path"
        }
        val d = MessageDigest.getInstance("SHA-256")
        val files = paths.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }.toMutableList()
        files += listOf(manifest)
        var total = 0L
        for (f in files.sortedBy { base.relativize(it).toString() }) {
            val rel = base.relativize(f).toString().replace(java.io.File.separatorChar, '/')
            require(rel.none(Char::isISOControl)) { "Invalid resource filename" }
            val size = Files.size(f)
            require(size >= 0 && size <= MAX_RESOURCE_BYTES - total) { "Resource bytes limit" }
            total += size
            val item = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(f, NOFOLLOW_LINKS).use { stream ->
                val buf = ByteArray(65536)
                var consumed = 0L
                while (true) {
                    val n = stream.read(buf)
                    if (n < 0) break
                    consumed += n
                    require(consumed <= size) { "Resource changed during digest" }
                    item.update(buf, 0, n)
                }
                require(consumed == size) { "Resource changed during digest" }
            }
            d.update(("${rel.length}:$rel:$size:").toByteArray(Charsets.UTF_8))
            d.update(item.digest())
        }
        val xml = Files.readAllBytes(raw)
        // Parse independently at the boundary only to bind default configuration values.
        val factory =
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isXIncludeAware = false
                isExpandEntityReferences = false
                setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeature("http://xml.org/sax/features/external-general-entities", false)
                setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
                setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
            }
        val rootElement =
            factory.newDocumentBuilder().parse(ByteArrayInputStream(xml)).documentElement
        val manifestRoot =
            factory
                .newDocumentBuilder()
                .parse(ByteArrayInputStream(Files.readAllBytes(manifest)))
                .documentElement
        val ns = "http://schemas.android.com/apk/res/android"
        require(manifestRoot.tagName == "manifest") { "Invalid manifest root" }
        val apps = manifestRoot.getElementsByTagName("application")
        require(
            apps.length == 1 && (apps.item(0) as Element).getAttributeNS(ns, "hasCode") == "false"
        ) {
            "Only resource-only WFF manifests are supported"
        }
        val props = manifestRoot.getElementsByTagName("property")
        val declared =
            (0 until props.length)
                .map { props.item(it) as Element }
                .filter {
                    it.getAttributeNS(ns, "name") == "com.google.wear.watchface.format.version"
                }
                .single()
                .getAttributeNS(ns, "value")
                .toInt()
                .also { require(it in 2..5) }
        // Validate preset declarations when binding this source. The renderer will
        // select the authored default or an explicit fixture flavor before overrides.
        val flavors = FlavorSupport.read(rootElement)
        val defaults = linkedMapOf<String, String>()
        for (c in FlavorSupport.definitions(rootElement)) {
            val key = c.getAttribute("id")
            val value = c.getAttribute("defaultValue")
            require(
                keyPattern.matches(key) &&
                    value.isNotBlank() &&
                    value.length <= 512 &&
                    value.none(Char::isISOControl)
            ) {
                "Malformed default configuration"
            }
            require(defaults.put(key, value) == null) { "Duplicate default configuration" }
        }
        require(defaults.size <= 80) { "Configuration bound" }
        return FaceSource(
            base,
            xml,
            d.digest().joinToString("") { "%02x".format(it.toInt() and 255) },
            defaults,
            flavors?.default?.id,
            flavors?.all.orEmpty().associate { it.id to it.options },
            declared,
        )
    }

    private fun value(s: String): Value {
        return when {
            s.startsWith("n:") ->
                Value.Num(s.substring(2).toDouble().also { require(it.isFinite()) })
            s.startsWith("s:") -> Value.Str(s.substring(2))
            s == "b:true" -> Value.Bool(true)
            s == "b:false" -> Value.Bool(false)
            s == "null" -> Value.Null
            else -> fail("Use n:NUMBER, s:TEXT, b:true/b:false or null for typed data")
        }
    }

    private fun fresh(vararg paths: Path) {
        val normalized = paths.map { it.toAbsolutePath().normalize() }
        require(normalized.distinct().size == paths.size) { "Output paths must be distinct" }
        for (p in normalized) {
            require(!Files.exists(p, NOFOLLOW_LINKS)) { "Output already exists: $p" }
            require(
                Files.isDirectory(p.parent, NOFOLLOW_LINKS) && p.parent == p.parent.toRealPath()
            ) {
                "Output parent must be a real directory"
            }
        }
    }

    private fun cleanId(s: String) = s.also {
        require(Regex("[a-z0-9][a-z0-9_-]{0,63}").matches(it)) { "Invalid face ID" }
    }

    private fun renderOne(
        source: FaceSource,
        case: Path,
        output: Path,
        meta: Path,
        trace: Path? = null,
    ): List<Finding> {
        fresh(*listOfNotNull(output, meta, trace).toTypedArray())
        require(output.toString().endsWith(".png", true)) { "Output must be PNG" }
        val p = inputs(case)
        val face = cleanId(p.getValue("face"))
        val instant = Instant.parse(p.getValue("instant"))
        val zone = ZoneId.of(p.getValue("zone"))
        val mode = p.getValue("mode").also { require(it in setOf("ACTIVE", "AOD")) }
        val surface =
            p.getValue("surface").also {
                require(it in setOf("LIVE", "PICKER_PREVIEW", "PHONE_PREVIEW"))
            }
        val target =
            p.getValue("target_wff").toInt().also {
                require(it in source.declaredWff..5) {
                    "Case target is older than the supplied declared format; supply actual lowered WFF source"
                }
            }
        val viewport =
            Regex("([0-9]{2,4})x([0-9]{2,4})").matchEntire(p.getValue("viewport"))
                ?: fail("Invalid viewport")
        val size = viewport.groupValues[1].toInt()
        require(size == viewport.groupValues[2].toInt() && size in 32..1024) {
            "Expected square viewport 32..1024"
        }
        val flavor = p["flavor"] ?: source.defaultFlavor
        val flavorOptions =
            if (flavor == null) emptyMap()
            else source.flavorOptions[flavor] ?: fail("Unknown flavor $flavor")
        val config =
            source.defaults +
                flavorOptions +
                p.filterKeys { it.startsWith("cfg.") }.mapKeys { it.key.substring(4) }
        require(config.keys == source.defaults.keys) { "Unknown configuration ID" }
        val rawData = p.filterKeys { it.startsWith("data.") }.mapKeys { it.key.substring(5) }
        val data = rawData.mapValues { value(it.value) }
        val fixture =
            RenderFixture(
                instant = instant,
                zone = zone,
                ambient = mode == "AOD",
                config = config,
                data = data,
                width = size,
                height = size,
                surface = surface,
                flavor = flavor,
            )
        val result = SceneRenderer.render(source.xml, source.root.resolve("res"), fixture)
        val findings = result.findings.toMutableList()
        if (faceSource(source.root).digest != source.digest)
            return findings +
                Finding(
                    Severity.BLOCKED,
                    "RENDER_SOURCE_CHANGED",
                    source.root.toString(),
                    "Resource digest changed during rendering; no frame published.",
                )
        if (trace != null) {
            val header = "location\ttag\tx\ty\twidth\theight\tangle\talpha\n"
            val rows =
                result.events.joinToString("\n", postfix = "\n") { e ->
                    val location =
                        e.location.map { if (it.isISOControl()) '?' else it }.joinToString("")
                    listOf(location, e.tag, e.x, e.y, e.width, e.height, e.angle, e.alpha)
                        .joinToString("\t")
                }
            Files.writeString(trace, header + rows, CREATE_NEW, WRITE)
        }
        findings +=
            Finding(
                Severity.INFO,
                "RENDER_DRAW_TRACE",
                face,
                "${result.events.size} drawable visits; trace reports transformed bounds and angles, not visibility proof.",
            )
        if (surface != "LIVE")
            findings +=
                Finding(
                    Severity.BLOCKED,
                    "RENDER_SURFACE_UNMODELLED",
                    case.toString(),
                    "The supplied time/data can be rasterized; native picker or phone-preview pipeline not modeled.",
                )
        findings +=
            Finding(
                Severity.INFO,
                "RENDER_SOURCE_DIGEST",
                face,
                "Exact resource tree SHA-256; declared WFF ${source.declaredWff}, target WFF $target (not an APK digest).",
                source.digest,
            )
        val image =
            result.image
                ?: return findings +
                    Finding(
                        Severity.BLOCKED,
                        "RENDER_NO_FRAME",
                        case.toString(),
                        "No host frame generated.",
                    )
        val partial = findings.any { it.severity != Severity.INFO }
        val fields =
            linkedMapOf(
                "face" to face,
                "instant" to instant.toString(),
                "zone" to zone.id,
                "mode" to mode,
                "surface" to surface,
                "palette" to (config["palette"] ?: "authored"),
                "target_wff" to target.toString(),
                "viewport" to "${size}x$size",
                "evidence" to "HOST_RENDER",
                "origin" to if (partial) "Verity-0.3-PARTIAL" else "Verity-0.3",
                "build" to source.digest,
                "param.inputs" to "explicit-case-v1",
            )
        if (flavor != null) fields["param.flavor"] = flavor
        config.toSortedMap().forEach { (k, v) -> fields["param.cfg.$k"] = v }
        rawData.toSortedMap().forEach { (k, v) -> fields["param.data.$k"] = v }
        require(
            fields.size <= 128 &&
                fields.keys.all { it.length <= 86 && (!it.startsWith("param.") || it.length <= 86) }
        ) {
            "Metadata binding exceeds comparison limit"
        }
        Files.newOutputStream(output, CREATE_NEW, WRITE).use {
            check(ImageIO.write(image, "png", it))
        }
        Files.writeString(
            meta,
            fields.entries.joinToString("\n", postfix = "\n") { "${it.key}=${it.value}" },
            CREATE_NEW,
            WRITE,
        )
        if (partial)
            findings +=
                Finding(
                    Severity.INFO,
                    "RENDER_DIAGNOSTIC_ONLY",
                    output.toString(),
                    "Partial host frame; do not use as golden or device evidence.",
                )
        else {
            findings += VisualVerifier.inspect(output, meta).findings
            findings +=
                Finding(
                    Severity.INFO,
                    "RENDER_HOST_FRAME",
                    output.toString(),
                    "Reference host raster, not independent evidence of OEM rendering.",
                )
        }
        return findings
    }

    fun render(
        face: Path,
        case: Path,
        output: Path,
        meta: Path,
        trace: Path? = null,
    ): List<Finding> = renderOne(faceSource(face), case, output, meta, trace)

    fun batch(face: Path, cases: Path, out: Path): List<Finding> {
        require(Files.isDirectory(cases, NOFOLLOW_LINKS)) { "Case directory required" }
        val files = Files.list(cases).use { it.limit(129).sorted().toList() }
        require(
            files.size in 1..128 &&
                files.all {
                    Files.isRegularFile(it, NOFOLLOW_LINKS) &&
                        it.fileName.toString().matches(Regex("[a-zA-Z0-9_-]{1,80}\\.properties"))
                }
        ) {
            "Use 1..128 case properties files"
        }
        fresh(out)
        Files.createDirectory(out)
        val source = faceSource(face)
        val findings = mutableListOf<Finding>()
        for (c in files) {
            val id = c.fileName.toString().removeSuffix(".properties")
            val actual =
                try {
                    renderOne(
                        source,
                        c,
                        out.resolve("$id.png"),
                        out.resolve("$id.properties"),
                        out.resolve("$id.trace.tsv"),
                    )
                } catch (e: Exception) {
                    listOf(
                        Finding(
                            Severity.BLOCKED,
                            "RENDER_CASE_INPUT",
                            id,
                            e.message ?: "Invalid case",
                        )
                    )
                }
            emit("render", "host", actual, out.resolve("$id.json"))
            findings += actual.map { it.copy(location = "$id:${it.location}") }
            if (findings.size > 20000) {
                findings +=
                    Finding(
                        Severity.BLOCKED,
                        "RENDER_BATCH_LIMIT",
                        out.toString(),
                        "Diagnostic budget reached; remaining cases not executed.",
                    )
                break
            }
        }
        return findings
    }
}
