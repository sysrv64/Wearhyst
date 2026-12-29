// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.time.Instant
import java.util.zip.ZipFile
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.system.exitProcess
import org.w3c.dom.Element

private const val VERSION = "0.4.0"

private class Args(val values: Array<String>) {
    private val opts = linkedMapOf<String, String>()
    private val positional = mutableListOf<String>()

    init {
        var i = 0
        while (i < values.size) {
            val a = values[i++]
            if (a.startsWith("--")) {
                require(a.length > 2 && a !in opts) { "Duplicate/invalid option $a" }
                require(i < values.size && !values[i].startsWith("--")) { "Missing value for $a" }
                opts[a] = values[i++]
            } else positional += a
        }
    }

    fun positions(n: Int): List<String> {
        require(positional.size == n) { "Expected $n positional arguments" }
        return positional
    }

    fun take(k: String) = opts.remove("--$k")

    fun path(k: String) = take(k)?.let(Path::of)

    fun requiredPath(k: String) = path(k) ?: error("Missing --$k")

    fun int(k: String, def: Int) =
        take(k)?.let { it.toIntOrNull() ?: error("Invalid integer --$k") } ?: def

    fun done() {
        require(opts.isEmpty()) { "Unknown options: ${opts.keys}" }
    }
}

private fun hash(path: Path): String {
    val d = MessageDigest.getInstance("SHA-256")
    Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { input ->
        val b = ByteArray(65536)
        while (true) {
            val n = input.read(b)
            if (n < 0) break
            d.update(b, 0, n)
        }
    }
    return d.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
}

private fun faceXml(path: Path): ByteArray {
    val limit = 16 shl 20
    if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
        val p = path.resolve("res/raw/watchface.xml")
        require(
            Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) && Files.size(p) in 1..limit.toLong()
        )
        return Files.readAllBytes(p)
    }
    if (path.toString().endsWith(".xml", true)) {
        require(
            Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) &&
                Files.size(path) in 1..limit.toLong()
        )
        return Files.readAllBytes(path)
    }
    require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
    return ZipFile(path.toFile()).use { z ->
        val e = z.getEntry("res/raw/watchface.xml") ?: error("Missing res/raw/watchface.xml")
        require(e.size in 1..limit.toLong())
        z.getInputStream(e).use {
            it.readNBytes(e.size.toInt()).also { b ->
                require(b.size == e.size.toInt() && it.read() == -1)
            }
        }
    }
}

private fun declaredWff(face: Path): Int {
    val manifest = face.resolve("AndroidManifest.xml")
    require(
        Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS) && Files.size(manifest) in 1..65536
    )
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
    val doc =
        Files.newInputStream(manifest, LinkOption.NOFOLLOW_LINKS).use {
            factory.newDocumentBuilder().parse(it)
        }
    val ns = "http://schemas.android.com/apk/res/android"
    val props = doc.getElementsByTagName("property")
    return (0 until props.length)
        .map { props.item(it) as Element }
        .filter { it.getAttributeNS(ns, "name") == "com.google.wear.watchface.format.version" }
        .single()
        .getAttributeNS(ns, "value")
        .toInt()
        .also { require(it in 2..5) }
}

private fun json(s: String): String = buildString {
    append('"')
    for (c in s) {
        when (c) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c.code < 32) append("\\u%04x".format(c.code)) else append(c)
        }
    }
    append('"')
}

internal fun emit(command: String, scope: String, findings: List<Finding>, report: Path?): Int {
    val counts = Severity.entries.associateWith { s -> findings.count { it.severity == s } }
    val code =
        if (counts.getValue(Severity.ERROR) > 0) 1
        else if (counts.getValue(Severity.BLOCKED) > 0 || counts.getValue(Severity.WARNING) > 0) 2
        else 0
    val status =
        when (code) {
            1 -> "FAIL"
            2 -> "INCOMPLETE"
            else -> if (scope == "release") "EVIDENCE_GATE_PASS" else "HOST_PASS"
        }
    println("Verity $VERSION | $command | $scope | $status")
    println(counts.entries.joinToString(" | ") { "${it.key}=${it.value}" })
    val examples = findings.filter { it.severity != Severity.INFO }.take(24)
    for (f in examples) println(
        "${f.severity} ${f.code} ${f.location}: ${f.message}" + (f.witness?.let { " [$it]" } ?: "")
    )
    if (findings.count { it.severity != Severity.INFO } > examples.size)
        println("Additional findings in JSON report; use --report PATH.")
    if (report != null) {
        val payload = buildString {
            append("{\"version\":")
                .append(json(VERSION))
                .append(",\"time\":")
                .append(json(Instant.now().toString()))
            append(",\"command\":")
                .append(json(command))
                .append(",\"scope\":")
                .append(json(scope))
                .append(",\"status\":")
                .append(json(status))
            append(",\"exitCode\":")
                .append(code)
                .append(",\"counts\":{")
                .append(counts.entries.joinToString(",") { json(it.key.name) + ":" + it.value })
                .append("},\"findings\":[")
            append(
                findings.joinToString(",") { f ->
                    "{\"severity\":" +
                        json(f.severity.name) +
                        ",\"code\":" +
                        json(f.code) +
                        ",\"location\":" +
                        json(f.location) +
                        ",\"message\":" +
                        json(f.message) +
                        ",\"witness\":" +
                        (f.witness?.let(::json) ?: "null") +
                        "}"
                }
            )
            append("]}\n")
        }
        Files.writeString(report, payload, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
        println("Report: $report")
    }
    if (scope != "release") println("Host evidence is not physical-device certification.")
    else
        println(
            "Screenshot provenance is operator-supplied; no authenticity or hardware certification claim."
        )
    return code
}

private fun blocked(c: String, p: Path, m: String) = Finding(Severity.BLOCKED, c, p.toString(), m)

private fun scope(s: String?): String =
    (s ?: "release").also { require(it in setOf("host", "release")) }

private fun safeRelative(root: Path, value: String): Path {
    val p = Path.of(value)
    require(!p.isAbsolute && p.none { it.toString() in setOf("..", ".") }) {
        "Evidence path must be local relative"
    }
    var cursor = root
    for (part in p) {
        cursor = cursor.resolve(part)
        require(!Files.isSymbolicLink(cursor)) { "Symbolic evidence path forbidden" }
    }
    val resolved = cursor.normalize()
    require(resolved.startsWith(root) && Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)) {
        "Missing evidence file"
    }
    return resolved
}

private fun properties(path: Path): Map<String, String> {
    require(Files.size(path) in 1..65536)
    val out = linkedMapOf<String, String>()
    for (line in Files.readAllLines(path)) {
        if (line.isBlank() || line.startsWith("#")) continue
        val k = line.substringBefore('=')
        require('=' in line && out.put(k, line.substringAfter('=')) == null) {
            "Invalid evidence metadata"
        }
    }
    return out
}

/** Evidence manifest is explicit; the checker never claims it captured the device. */
private fun deviceProof(apk: Path, manifest: Path?): List<Finding> {
    if (manifest == null)
        return listOf(
            blocked(
                "DEVICE_NOT_RUN",
                apk,
                "Controlled device LIVE active/AOD and PICKER_PREVIEW evidence absent",
            )
        )
    return try {
        require(
            Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS) &&
                Files.size(manifest) in 1..65536
        )
        val root = manifest.toAbsolutePath().normalize().parent
        val actualHash = hash(apk)
        val required = setOf("LIVE:ACTIVE", "LIVE:AOD", "PICKER_PREVIEW:ACTIVE")
        val seen = mutableSetOf<String>()
        val results = mutableListOf<Finding>()
        val rows = Files.readAllLines(manifest).filter { it.isNotBlank() && !it.startsWith("#") }
        require(rows.size in 3..64)
        for (row in rows) {
            val f = row.split('\t')
            require(f.size == 6) { "Evidence row requires surface, mode and four relative paths" }
            val key = f[0] + ":" + f[1]
            seen += key
            val ref = safeRelative(root, f[2])
            val rm = safeRelative(root, f[3])
            val cap = safeRelative(root, f[4])
            val cm = safeRelative(root, f[5])
            val m = properties(cm)
            require(
                m["evidence"] == "DEVICE_SCREENSHOT" &&
                    m["surface"] == f[0] &&
                    m["mode"] == f[1] &&
                    m["build"] == actualHash
            ) {
                "Device capture must match surface, mode and final APK SHA-256"
            }
            results += VisualVerifier.compare(ref, cap, rm, cm, allowHostDevice = true).findings
        }
        if (!seen.containsAll(required))
            results +=
                blocked(
                    "DEVICE_COVERAGE",
                    manifest,
                    "Missing required surface/mode: ${required-seen}",
                )
        results
    } catch (e: Exception) {
        listOf(blocked("DEVICE_EVIDENCE_INVALID", apk, e.message ?: "Invalid evidence manifest"))
    }
}

private fun official(a: Args) =
    OfficialTools(
        schemaJar = a.path("schema"),
        memoryJar = a.path("memory"),
        pushJar = a.path("push"),
        apksigner = a.path("apksigner"),
        zipalign = a.path("zipalign"),
        pushClientPackage = a.take("push-client"),
        timeoutSeconds = a.int("timeout", 90).toLong(),
    )

private fun usage() =
    println(
        """
Verity $VERSION — strict Kotlin/JVM verification for resource-only WFF
  verify <face-directory|face.zip|face.apk> [--scope host|release] [--wff 2..5]
    [--schema validator.jar --memory memory.jar --push push.jar --push-client PACKAGE --apksigner PATH --zipalign PATH --aapt2 PATH --tool-lock REVIEWED.tsv] [--route push|adb]
    [--contract FILE --device-proof TSV --scenarios N --report NEW.json]
  scene <watchface.xml|face-directory|face.apk> [--scenarios N --contract FILE --report NEW.json]
  catalogue <authoring-root> [--scenarios N --contracts DIRECTORY --schema validator.jar --report NEW.json]
    [--source-only yes|no --wff 2..5] (default: authored version; source-only skips absent generated bytes)
  matrix <lowering-root> --contracts DIRECTORY --manifest hash-bound.tsv [--report NEW.json]
  whc <signed.whc> --key trusted-public.der [--min-revision N --scenarios N --scene yes|no --report NEW.json]
  receipt-matrix <apk-dir> --whc SIGNED.whc --key PUBLIC.der [--min-revision N --full yes|no --official yes|no --scene-scenarios N]
    [--schema JAR --memory JAR --push JAR --push-client PACKAGE --apksigner PATH --zipalign PATH --tool-lock TSV --report NEW.json]
  render <face-directory> --case CASE.properties --out NEW.png --meta NEW.properties [--trace NEW.tsv --report NEW.json]
  render-check <face-directory> --case CASE.properties --out NEW.png --meta NEW.properties --reference PNG --reference-meta FILE
    [--device yes|no --device-apk EXACT.apk --diff NEW.png --trace NEW.tsv --report NEW.json]
  render-batch <face-directory> --cases CASE_DIRECTORY --out-dir NEW_DIRECTORY [--report NEW.json]
  compare <reference.png> <candidate.png> --ref-meta FILE --candidate-meta FILE [--diff NEW.png --mask PNG --mask-reason TEXT --host-device yes|no --surface-parity yes|no --report NEW.json]
  inspect <image.png> --meta FILE [--regions TSV --report NEW.json]
Exit 0: requested scope passed; 1: observed defects; 2: incomplete/blocked/warning; 64: invalid arguments.
Reports and diff outputs are new files, never overwrite prior evidence.
"""
            .trimIndent()
    )

fun main(args: Array<String>) {
    if (args.isEmpty() || args[0] in setOf("help", "--help")) {
        usage()
        return
    }
    val command = args[0]
    try {
        val a = Args(args.drop(1).toTypedArray())
        val report = a.path("report")
        val result: List<Finding>
        val mode: String
        when (command) {
            "scene" -> {
                val p = Path.of(a.positions(1).single())
                val budget = a.int("scenarios", 512)
                val contract = a.path("contract")
                a.done()
                val xml = faceXml(p)
                result =
                    SceneVerifier.verify(xml, budget) +
                        (contract?.let { ContractVerifier.verify(xml, it) } ?: emptyList())
                mode = "host"
            }
            "verify" -> {
                val p = Path.of(a.positions(1).single())
                mode = scope(a.take("scope"))
                val ver = a.int("wff", 4)
                require(ver in 1..5)
                val budget = a.int("scenarios", 512)
                val contract = a.path("contract")
                val evidence = a.path("device-proof")
                val tools = official(a)
                val aapt = a.path("aapt2")
                val lock = a.path("tool-lock")
                val route = (a.take("route") ?: "push").also { require(it in setOf("push", "adb")) }
                a.done()
                val findings = mutableListOf<Finding>()
                val trust = ToolTrust.check(tools, aapt, lock)
                findings += trust
                val trusted = trust.none { it.severity in setOf(Severity.ERROR, Severity.BLOCKED) }
                findings +=
                    PackageVerifier.verify(
                        p,
                        PackageLimits(
                            requireGeneratedAssets = true,
                            requireCredits = true,
                            aapt2 = if (trusted) aapt else null,
                            expectedWffVersion = ver,
                        ),
                    )
                if (findings.none { it.severity == Severity.ERROR }) {
                    val xml = faceXml(p)
                    findings += SceneVerifier.verify(xml, budget)
                    if (contract != null) findings += ContractVerifier.verify(xml, contract)
                    else if (mode == "release")
                        findings +=
                            blocked(
                                "CONTRACT_ABSENT",
                                p,
                                "Semantic scenario contract required for release evidence",
                            )
                    if (trusted && (mode == "release" || tools.schemaJar != null)) {
                        val checks = PackageVerifier.verifyOfficial(p, ver, tools)
                        findings +=
                            if (route == "adb")
                                checks.filterNot { it.code == "OFFICIAL_PUSH" } +
                                    Finding(
                                        Severity.INFO,
                                        "PUSH_NOT_APPLICABLE",
                                        p.toString(),
                                        "ADB/standalone route selected; no Push eligibility claim",
                                    )
                            else checks
                    }
                    if (mode == "release") {
                        if (!p.toString().endsWith(".apk", true))
                            findings +=
                                blocked(
                                    "BUILT_APK_REQUIRED",
                                    p,
                                    "Release verification requires the exact final APK",
                                )
                        else findings += deviceProof(p, evidence)
                    }
                }
                result = findings
            }
            "catalogue" -> {
                val p = Path.of(a.positions(1).single())
                val budget = a.int("scenarios", 128)
                val contracts = a.path("contracts")
                val schema = a.path("schema")
                val lock = a.path("tool-lock")
                val overrideVersion = a.take("wff")?.toInt()?.also { require(it in 2..5) }
                val sourceOnly =
                    (a.take("source-only") ?: "no").also { require(it in setOf("yes", "no")) } ==
                        "yes"
                a.done()
                val schemaTrust = ToolTrust.check(OfficialTools(schemaJar = schema), null, lock)
                val schemaOK = schemaTrust.none {
                    it.severity in setOf(Severity.ERROR, Severity.BLOCKED)
                }
                require(Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
                    "Catalogue directory required"
                }
                val all = Files.list(p).use { stream -> stream.limit(1025).toList() }
                require(all.size <= 1024) { "Catalogue directory entry budget" }
                val faces =
                    all.filter {
                            Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) &&
                                Files.isRegularFile(
                                    it.resolve("face.json"),
                                    LinkOption.NOFOLLOW_LINKS,
                                )
                        }
                        .sorted()
                require(faces.size in 1..256) { "Catalogue face count invalid" }
                val findings = mutableListOf<Finding>()
                findings += schemaTrust
                for (face in faces) {
                    val name = face.fileName.toString()
                    val local = mutableListOf<Finding>()
                    val ver =
                        try {
                            overrideVersion ?: declaredWff(face)
                        } catch (e: Exception) {
                            findings +=
                                Finding(
                                    Severity.ERROR,
                                    "MANIFEST_PROFILE",
                                    "$name:AndroidManifest.xml",
                                    e.message ?: "Cannot establish declared WFF profile",
                                )
                            continue
                        }
                    local +=
                        PackageVerifier.verify(
                            face,
                            PackageLimits(
                                requireGeneratedAssets = !sourceOnly,
                                requireCredits = true,
                                expectedWffVersion = ver,
                            ),
                        )
                    if (local.none { it.severity == Severity.ERROR }) {
                        val xml = faceXml(face)
                        local += SceneVerifier.verify(xml, budget)
                        val spec =
                            contracts?.resolve(name.lowercase(java.util.Locale.ROOT) + ".xml")
                        if (spec != null && Files.isRegularFile(spec, LinkOption.NOFOLLOW_LINKS))
                            local += ContractVerifier.verify(xml, spec)
                        else
                            local +=
                                blocked(
                                    "CONTRACT_ABSENT",
                                    face,
                                    "No face-specific semantic contract supplied",
                                )
                        if (schema != null && schemaOK)
                            local +=
                                PackageVerifier.verifyOfficial(
                                        face,
                                        ver,
                                        OfficialTools(schemaJar = schema),
                                    )
                                    .filter { it.code == "OFFICIAL_SCHEMA" }
                        else
                            local +=
                                blocked(
                                    "OFFICIAL_SCHEMA_NOT_RUN",
                                    face,
                                    "Official schema tool not supplied",
                                )
                    }
                    findings += local.map { it.copy(location = "$name:${it.location}") }
                    if (findings.size > 20000) {
                        findings +=
                            blocked(
                                "CATALOGUE_FINDING_LIMIT",
                                p,
                                "Finding limit reached; remaining faces not verified",
                            )
                        break
                    }
                }
                findings +=
                    Finding(
                        Severity.INFO,
                        "CATALOGUE_ENUMERATION",
                        p.toString(),
                        "${faces.size} physical face directories; signed index verification is separate (whc)",
                    )
                if (sourceOnly)
                    findings +=
                        blocked(
                            "SOURCE_ONLY_BINARY_NOT_RUN",
                            p,
                            "Source-only mode: absence of CI-generated assets is allowed, not evidence of successful generation/APK/device verification",
                        )
                result = findings
                mode = "host"
            }
            "matrix" -> {
                val p = Path.of(a.positions(1).single())
                val contracts = a.requiredPath("contracts")
                val manifest = a.requiredPath("manifest")
                a.done()
                result = MatrixRegression.verify(p, contracts, manifest)
                mode = "host"
            }
            "whc" -> {
                val p = Path.of(a.positions(1).single())
                val key = a.path("key")
                val min = a.take("min-revision")?.toLong() ?: 1L
                val budget = a.int("scenarios", 128)
                val scenes =
                    (a.take("scene") ?: "yes").also { require(it in setOf("yes", "no")) } == "yes"
                a.done()
                result = WhcVerifier.verify(p, key, min, budget, scenes)
                mode = "host"
            }
            "receipt-matrix" -> {
                val p = Path.of(a.positions(1).single())
                val whc = a.requiredPath("whc")
                val key = a.requiredPath("key")
                val min = a.take("min-revision")?.toLong() ?: 1L
                val full =
                    (a.take("full") ?: "yes").also { require(it in setOf("yes", "no")) } == "yes"
                val runOfficial =
                    (a.take("official") ?: "no").also { require(it in setOf("yes", "no")) } == "yes"
                val tools = official(a)
                val lock = a.path("tool-lock")
                val scenes = a.int("scene-scenarios", 0)
                a.done()
                result =
                    PipelineReceiptVerifier.matrix(
                        p,
                        whc,
                        key,
                        min,
                        if (runOfficial) tools else null,
                        full,
                        lock,
                        scenes,
                    )
                mode = "host"
            }
            "render" -> {
                val p = Path.of(a.positions(1).single())
                val case = a.requiredPath("case")
                val out = a.requiredPath("out")
                val meta = a.requiredPath("meta")
                val trace = a.path("trace")
                a.done()
                require(
                    report == null ||
                        report.toAbsolutePath().normalize() !in
                            listOfNotNull(out, meta, trace).map { it.toAbsolutePath().normalize() }
                ) {
                    "Report must be separate"
                }
                result = RenderCli.render(p, case, out, meta, trace)
                mode = "host"
            }
            "render-check" -> {
                val p = Path.of(a.positions(1).single())
                val case = a.requiredPath("case")
                val out = a.requiredPath("out")
                val meta = a.requiredPath("meta")
                val ref = a.requiredPath("reference")
                val rm = a.requiredPath("reference-meta")
                val diff = a.path("diff")
                val trace = a.path("trace")
                val device =
                    (a.take("device") ?: "no").also { require(it in setOf("yes", "no")) } == "yes"
                val deviceApk = a.path("device-apk")
                a.done()
                require(device == (deviceApk != null)) {
                    "Device comparison requires the exact deployed APK via --device-apk"
                }
                if (deviceApk != null) {
                    require(
                        Files.isRegularFile(deviceApk, LinkOption.NOFOLLOW_LINKS) &&
                            deviceApk.toString().endsWith(".apk", true)
                    )
                    val pm = properties(rm)
                    require(
                        pm["evidence"] == "DEVICE_SCREENSHOT" && pm["build"] == hash(deviceApk)
                    ) {
                        "Capture metadata must identify exact device APK SHA-256"
                    }
                    require(faceXml(p).contentEquals(faceXml(deviceApk))) {
                        "Host source scene differs from exact captured APK; supply actual lowered scene"
                    }
                }
                val paths =
                    listOfNotNull(out, meta, ref, rm, diff, trace, report, deviceApk).map {
                        it.toAbsolutePath().normalize()
                    }
                require(paths.distinct().size == paths.size) {
                    "All input/output evidence paths must be distinct"
                }
                val rendered = RenderCli.render(p, case, out, meta, trace)
                result =
                    rendered +
                        if (rendered.any { it.severity != Severity.INFO })
                            listOf(
                                blocked(
                                    "RENDER_COMPARE_UNAVAILABLE",
                                    p,
                                    "Incomplete or invalid render cannot be used for parity comparison",
                                )
                            )
                        else if (device)
                            VisualVerifier.compare(
                                    out,
                                    ref,
                                    meta,
                                    rm,
                                    diff = diff,
                                    allowHostDevice = true,
                                )
                                .findings
                        else VisualVerifier.compare(ref, out, rm, meta, diff = diff).findings
                mode = "host"
            }
            "render-batch" -> {
                val p = Path.of(a.positions(1).single())
                val cases = a.requiredPath("cases")
                val out = a.requiredPath("out-dir")
                a.done()
                require(
                    report == null ||
                        !report
                            .toAbsolutePath()
                            .normalize()
                            .startsWith(out.toAbsolutePath().normalize())
                ) {
                    "Report must be outside output directory"
                }
                result = RenderCli.batch(p, cases, out)
                mode = "host"
            }
            "compare" -> {
                val p = a.positions(2).map(Path::of)
                val rm = a.requiredPath("ref-meta")
                val cm = a.requiredPath("candidate-meta")
                val diff = a.path("diff")
                val mask = a.path("mask")
                val reason = a.take("mask-reason")
                val cross =
                    (a.take("host-device") ?: "no").also { require(it in setOf("yes", "no")) } ==
                        "yes"
                val parity =
                    (a.take("surface-parity") ?: "no").also { require(it in setOf("yes", "no")) } ==
                        "yes"
                require(!(cross && parity)) { "Select only one comparison mode" }
                a.done()
                result =
                    VisualVerifier.compare(
                            p[0],
                            p[1],
                            rm,
                            cm,
                            diff,
                            mask,
                            VisualPolicy(maskReason = reason),
                            allowHostDevice = cross,
                            allowSurfaceParity = parity,
                        )
                        .findings
                mode = "host"
            }
            "inspect" -> {
                val p = Path.of(a.positions(1).single())
                val meta = a.requiredPath("meta")
                val regions = a.path("regions")
                a.done()
                result =
                    (if (regions != null) VisualVerifier.verifyRegions(p, meta, regions)
                        else VisualVerifier.inspect(p, meta))
                        .findings
                mode = "host"
            }
            else -> error("Unknown command $command")
        }
        exitProcess(emit(command, mode, result, report))
    } catch (e: Exception) {
        System.err.println("Verity: ${e.message?:e.javaClass.simpleName}")
        exitProcess(64)
    }
}
