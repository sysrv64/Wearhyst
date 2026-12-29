package studio.sysrv.verity

import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.ZoneId
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** All thresholds are project policies, not declarations of platform compliance. */
data class VisualPolicy(
    val maxDimension: Int = 2048,
    val maxEncodedBytes: Long = 32L * 1024 * 1024,
    val pixelDelta: Int = 12,
    val maxMae: Double = 2.0,
    val maxChangedFraction: Double = .015,
    val maxAlphaChangedFraction: Double = .005,
    val maxTileMae: Double = 8.0,
    val minSsim: Double = .98,
    val tileSize: Int = 24,
    val litThreshold: Int = 8,
    val minimumLitFraction: Double = .001,
    val minimumDynamicRange: Int = 24,
    val maximumAodLitFraction: Double = .15,
    val maximumOutsideLitFraction: Double = .01,
    val minimumMaskCoverage: Double = .90,
    val maskReason: String? = null,
) {
    init {
        require(maxDimension in 32..4096 && maxEncodedBytes in 1024..64L * 1024 * 1024)
        require(pixelDelta in 0..255 && tileSize in 8..128 && litThreshold in 0..254)
        require(minimumDynamicRange in 1..255 && maxMae in 0.0..255.0 && maxTileMae in 0.0..255.0)
        require(
            listOf(
                    maxChangedFraction,
                    maxAlphaChangedFraction,
                    minSsim,
                    minimumLitFraction,
                    maximumAodLitFraction,
                    maximumOutsideLitFraction,
                    minimumMaskCoverage,
                )
                .all { it in 0.0..1.0 }
        )
        require(minimumMaskCoverage >= .80 && minimumLitFraction > 0.0)
    }
}

data class VisualImageStats(
    val width: Int,
    val height: Int,
    val circlePixels: Long,
    val litFraction: Double,
    val meanLuma: Double,
    val dynamicRange: Int,
    val outsideLitFraction: Double,
    val partialAlphaFraction: Double,
)

data class VisualMetrics(
    val pixelsCompared: Long,
    val maskCoverage: Double,
    val mae: Double,
    val changedFraction: Double,
    val alphaChangedFraction: Double,
    val worstTileMae: Double,
    val worstTileX: Int,
    val worstTileY: Int,
    val ssim: Double,
)

data class VisualReport(
    val findings: List<Finding>,
    val metrics: VisualMetrics? = null,
    val referenceStats: VisualImageStats? = null,
    val candidateStats: VisualImageStats? = null,
)

object VisualVerifier {
    private val required =
        setOf(
            "face",
            "instant",
            "zone",
            "mode",
            "surface",
            "palette",
            "target_wff",
            "viewport",
            "evidence",
            "origin",
            "build",
        )
    private val scenario = required - setOf("origin", "build")

    private class Invalid(message: String) : Exception(message)

    private data class Metadata(val fields: Map<String, String>, val width: Int, val height: Int) {
        operator fun get(key: String): String = fields.getValue(key)

        fun scenarioFields(): Map<String, String> = fields.filterKeys {
            it in scenario || it.startsWith("param.")
        }
    }

    /** Standalone quality inspection. No reference means no visual parity claim. */
    fun inspect(image: Path, metadata: Path, policy: VisualPolicy = VisualPolicy()): VisualReport {
        val findings = mutableListOf<Finding>()
        try {
            val meta = readMeta(metadata, policy)
            evidence(meta, image, findings)
            if (meta["evidence"] == "DEVICE_PHOTO" || partialHost(meta))
                return VisualReport(findings)
            val raster = readPng(image, meta, policy)
            val stats = quality(raster, meta, image, policy, findings)
            findings +=
                Finding(
                    Severity.INFO,
                    "VISUAL_INSPECTION_ONLY",
                    image.toString(),
                    "No reference supplied; no visual parity claim.",
                )
            return VisualReport(findings, candidateStats = stats)
        } catch (e: Exception) {
            findings +=
                Finding(
                    Severity.BLOCKED,
                    "VISUAL_INPUT",
                    image.toString(),
                    e.message ?: e.javaClass.simpleName,
                )
            return VisualReport(findings)
        }
    }

    /**
     * Inputs are canonical, uncropped round-viewport PNGs. Comparison is never made across
     * different scenario facts or evidence kinds. Optional mask is an explicit reviewed exclusion.
     */
    fun compare(
        reference: Path,
        candidate: Path,
        referenceMetadata: Path,
        candidateMetadata: Path,
        diff: Path? = null,
        mask: Path? = null,
        policy: VisualPolicy = VisualPolicy(),
        allowHostDevice: Boolean = false,
        allowSurfaceParity: Boolean = false,
    ): VisualReport {
        val findings = mutableListOf<Finding>()
        try {
            val aMeta = readMeta(referenceMetadata, policy)
            val bMeta = readMeta(candidateMetadata, policy)
            evidence(aMeta, reference, findings)
            evidence(bMeta, candidate, findings)
            // Cross-kind comparison is an explicit host-to-device experiment only; never
            // accept still photos, unrelated surfaces, or partial host frames as evidence.
            if (partialHost(aMeta) || partialHost(bMeta)) {
                findings +=
                    Finding(
                        Severity.BLOCKED,
                        "VISUAL_PARTIAL_HOST",
                        candidate.toString(),
                        "Diagnostic partial host frame cannot act as evidence.",
                    )
                return VisualReport(findings)
            }
            val cross =
                allowHostDevice &&
                    aMeta["evidence"] == "HOST_RENDER" &&
                    bMeta["evidence"] == "DEVICE_SCREENSHOT"
            val surfaces = setOf(aMeta["surface"], bMeta["surface"])
            val parity =
                allowSurfaceParity &&
                    !allowHostDevice &&
                    aMeta["evidence"] == "DEVICE_SCREENSHOT" &&
                    bMeta["evidence"] == "DEVICE_SCREENSHOT" &&
                    surfaces.size == 2 &&
                    "LIVE" in surfaces &&
                    surfaces.any { it in setOf("PICKER_PREVIEW", "PHONE_PREVIEW") } &&
                    aMeta["build"] == bMeta["build"] &&
                    aMeta["build"].matches(Regex("[0-9a-f]{64}"))
            if (allowSurfaceParity && !parity) {
                findings +=
                    Finding(
                        Severity.BLOCKED,
                        "VISUAL_SURFACE_PARITY_INPUT",
                        candidate.toString(),
                        "Surface parity requires live and picker/phone native screenshots of the same APK SHA-256, not host/static images.",
                    )
                return VisualReport(findings)
            }
            fun facts(m: Metadata) =
                m.scenarioFields().let {
                    if (cross) it - "evidence" else if (parity) it - "surface" else it
                }
            val aFacts = facts(aMeta)
            val bFacts = facts(bMeta)
            if (parity)
                findings +=
                    Finding(
                        Severity.INFO,
                        "VISUAL_SURFACE_PARITY",
                        candidate.toString(),
                        "Explicit native preview/live parity comparison for identical declared scenario and APK digest; origin operator supplied.",
                    )
            val mismatches =
                (aFacts.keys + bFacts.keys).sorted().filter { aFacts[it] != bFacts[it] }
            if (cross)
                findings +=
                    Finding(
                        Severity.INFO,
                        "VISUAL_HOST_DEVICE_COMPARISON",
                        candidate.toString(),
                        "Host reference versus operator-supplied device frame; only matched scenario pixels, not OEM certification.",
                    )
            if (mismatches.isNotEmpty()) {
                findings +=
                    Finding(
                        Severity.BLOCKED,
                        "VISUAL_SCENARIO_MISMATCH",
                        candidate.toString(),
                        "Exact scenario facts differ: ${mismatches.joinToString()}. Comparison not performed.",
                        mismatches.joinToString("; ") {
                            "$it: reference=${aFacts[it] ?: "<missing>"}; candidate=${bFacts[it] ?: "<missing>"}"
                        },
                    )
                return VisualReport(findings)
            }
            if (aMeta["evidence"] == "DEVICE_PHOTO") return VisualReport(findings)
            if (Files.isSameFile(reference, candidate))
                throw Invalid(
                    "Reference and candidate are the same file; independent evidence is required."
                )
            val a = readPng(reference, aMeta, policy)
            val b = readPng(candidate, bMeta, policy)
            val aStats = quality(a, aMeta, reference, policy, findings)
            val bStats = quality(b, bMeta, candidate, policy, findings)
            val m = mask?.let {
                if (policy.maskReason.isNullOrBlank() || policy.maskReason.length > 250)
                    throw Invalid("A mask requires an explicit review reason (1..250 characters).")
                if (Files.isSameFile(it, reference) || Files.isSameFile(it, candidate))
                    throw Invalid("Mask must be a separate file.")
                readPng(it, aMeta, policy)
            }
            val width = a.width
            val height = a.height
            val included = BooleanArray(width * height)
            var count = 0L
            var circleCount = 0L
            for (y in 0 until height) for (x in 0 until width) {
                if (!inCircle(x, y, width, height)) continue
                circleCount++
                val keep =
                    if (m == null) true
                    else
                        when (m.getRGB(x, y)) {
                            0xff000000.toInt() -> false
                            0xffffffff.toInt() -> true
                            else ->
                                throw Invalid(
                                    "Mask must have opaque black/white pixels, found nonbinary pixel at $x,$y."
                                )
                        }
                if (keep) {
                    included[y * width + x] = true
                    count++
                }
            }
            val coverage = count.toDouble() / circleCount
            if (coverage < policy.minimumMaskCoverage || count == 0L)
                throw Invalid(
                    "Mask coverage $coverage is below minimum ${policy.minimumMaskCoverage}."
                )
            if (m != null)
                findings +=
                    Finding(
                        Severity.WARNING,
                        "VISUAL_MASK",
                        mask.toString(),
                        "User-supplied reviewed mask covers $coverage of round viewport.",
                        policy.maskReason,
                    )
            val heatmap =
                if (diff == null) null
                else BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
            var absSum = 0L
            var changed = 0L
            var alphaChanged = 0L
            var worst = -1.0
            var worstX = 0
            var worstY = 0
            var ssimSum = 0.0
            var ssimWeight = 0L
            for (ty in 0 until height step policy.tileSize) for (tx in
                0 until width step policy.tileSize) {
                var tileCount = 0L
                var tileAbs = 0L
                var sa = 0.0
                var sb = 0.0
                var saa = 0.0
                var sbb = 0.0
                var sab = 0.0
                for (y in ty until min(height, ty + policy.tileSize)) for (x in
                    tx until min(width, tx + policy.tileSize)) {
                    if (!included[y * width + x]) continue
                    val pa = a.getRGB(x, y)
                    val pb = b.getRGB(x, y)
                    val dr = abs(channel(pa, 16) - channel(pb, 16))
                    val dg = abs(channel(pa, 8) - channel(pb, 8))
                    val db = abs(channel(pa, 0) - channel(pb, 0))
                    val da = abs(alpha(pa) - alpha(pb))
                    val delta = max(max(dr, dg), max(db, da))
                    val channelSum = dr + dg + db
                    tileAbs += channelSum
                    absSum += channelSum
                    if (delta > policy.pixelDelta) changed++
                    if (da > policy.pixelDelta) alphaChanged++
                    val va = luma(pa).toDouble()
                    val vb = luma(pb).toDouble()
                    sa += va
                    sb += vb
                    saa += va * va
                    sbb += vb * vb
                    sab += va * vb
                    tileCount++
                    if (heatmap != null) {
                        // Opaque black = exact equality. Hot red/yellow = increasing difference.
                        val intensity = if (delta == 0) 0 else min(255, 30 + delta * 4)
                        val green = if (delta > 56) min(255, (delta - 56) * 2) else 0
                        heatmap.setRGB(x, y, (0xff shl 24) or (intensity shl 16) or (green shl 8))
                    }
                }
                if (tileCount == 0L) continue
                val tileMae = tileAbs / (tileCount.toDouble() * 3)
                if (tileMae > worst) {
                    worst = tileMae
                    worstX = tx
                    worstY = ty
                }
                val n = tileCount.toDouble()
                val ma = sa / n
                val mb = sb / n
                val vara = max(0.0, saa / n - ma * ma)
                val varb = max(0.0, sbb / n - mb * mb)
                val cov = sab / n - ma * mb
                val c1 = 6.5025
                val c2 = 58.5225
                val tileSsim =
                    ((2 * ma * mb + c1) * (2 * cov + c2)) /
                        ((ma * ma + mb * mb + c1) * (vara + varb + c2))
                ssimSum += tileSsim.coerceIn(-1.0, 1.0) * n
                ssimWeight += tileCount
            }
            val metrics =
                VisualMetrics(
                    count,
                    coverage,
                    absSum / (count.toDouble() * 3),
                    changed.toDouble() / count,
                    alphaChanged.toDouble() / count,
                    worst,
                    worstX,
                    worstY,
                    ssimSum / ssimWeight,
                )
            fun limit(
                code: String,
                failed: Boolean,
                actual: String,
                limit: String,
                witness: String? = null,
            ) {
                if (failed)
                    findings +=
                        Finding(
                            Severity.ERROR,
                            code,
                            candidate.toString(),
                            "Measured $actual; policy requires $limit.",
                            witness,
                        )
            }
            limit("VISUAL_MAE", metrics.mae > policy.maxMae, "${metrics.mae}", "≤ ${policy.maxMae}")
            limit(
                "VISUAL_CHANGED",
                metrics.changedFraction > policy.maxChangedFraction,
                "${metrics.changedFraction}",
                "≤ ${policy.maxChangedFraction}",
            )
            limit(
                "VISUAL_ALPHA",
                metrics.alphaChangedFraction > policy.maxAlphaChangedFraction,
                "${metrics.alphaChangedFraction}",
                "≤ ${policy.maxAlphaChangedFraction}",
            )
            limit(
                "VISUAL_TILE",
                metrics.worstTileMae > policy.maxTileMae,
                "${metrics.worstTileMae}",
                "≤ ${policy.maxTileMae}",
                "tile origin: $worstX,$worstY",
            )
            limit(
                "VISUAL_SSIM",
                metrics.ssim < policy.minSsim,
                "${metrics.ssim}",
                "≥ ${policy.minSsim}",
            )
            if (diff != null && heatmap != null) {
                try {
                    Files.newOutputStream(
                            diff,
                            StandardOpenOption.CREATE_NEW,
                            StandardOpenOption.WRITE,
                        )
                        .use {
                            check(ImageIO.write(heatmap, "png", it)) { "PNG writer unavailable." }
                        }
                    findings +=
                        Finding(
                            Severity.INFO,
                            "VISUAL_DIFF",
                            diff.toString(),
                            "Wrote a pixel-difference heatmap; transparent pixels are excluded.",
                        )
                } catch (e: Exception) {
                    findings +=
                        Finding(
                            Severity.BLOCKED,
                            "VISUAL_DIFF_WRITE",
                            diff.toString(),
                            e.message ?: e.javaClass.simpleName,
                        )
                }
            }
            findings +=
                Finding(
                    Severity.INFO,
                    "VISUAL_METRICS",
                    candidate.toString(),
                    "Compared ${metrics.pixelsCompared} pixels: MAE=${metrics.mae}, changed=${metrics.changedFraction}, alpha=${metrics.alphaChangedFraction}, SSIM=${metrics.ssim}, worst tile=${metrics.worstTileMae}.",
                )
            return VisualReport(findings, metrics, aStats, bStats)
        } catch (e: Exception) {
            findings +=
                Finding(
                    Severity.BLOCKED,
                    "VISUAL_INPUT",
                    candidate.toString(),
                    e.message ?: e.javaClass.simpleName,
                )
            return VisualReport(findings)
        }
    }

    /**
     * Verify deliberately named features that global scores may dilute. TSV bounds use zero-based
     * pixels; every selected pixel must be in the round viewport.
     */
    fun verifyRegions(
        image: Path,
        metadata: Path,
        regions: Path,
        policy: VisualPolicy = VisualPolicy(),
    ): VisualReport {
        val findings = mutableListOf<Finding>()
        try {
            val meta = readMeta(metadata, policy)
            evidence(meta, image, findings)
            if (meta["evidence"] == "DEVICE_PHOTO" || partialHost(meta))
                return VisualReport(findings)
            val specs = readRegions(regions, meta)
            val raster = readPng(image, meta, policy)
            val stats = quality(raster, meta, image, policy, findings)
            checkRegions(raster, specs, image, policy, findings)
            findings +=
                Finding(
                    Severity.INFO,
                    "VISUAL_REGIONS_ONLY",
                    image.toString(),
                    "Region assertions are feature-presence/absence and contrast evidence, not text recognition or live-device parity.",
                )
            return VisualReport(findings, candidateStats = stats)
        } catch (e: Exception) {
            findings +=
                Finding(
                    Severity.BLOCKED,
                    "VISUAL_REGION_INPUT",
                    regions.toString(),
                    e.message ?: e.javaClass.simpleName,
                )
            return VisualReport(findings)
        }
    }

    /** Named ROI parity catches changes even when sparse enough to pass global metrics. */
    fun compareRegions(
        reference: Path,
        candidate: Path,
        referenceMetadata: Path,
        candidateMetadata: Path,
        regions: Path,
        policy: VisualPolicy = VisualPolicy(),
    ): VisualReport {
        val findings = mutableListOf<Finding>()
        try {
            val am = readMeta(referenceMetadata, policy)
            val bm = readMeta(candidateMetadata, policy)
            evidence(am, reference, findings)
            evidence(bm, candidate, findings)
            if (partialHost(am) || partialHost(bm)) return VisualReport(findings)
            val mismatched =
                (am.scenarioFields().keys + bm.scenarioFields().keys).sorted().filter {
                    am.fields[it] != bm.fields[it]
                }
            if (mismatched.isNotEmpty()) {
                findings +=
                    Finding(
                        Severity.BLOCKED,
                        "VISUAL_SCENARIO_MISMATCH",
                        candidate.toString(),
                        "Exact scenario facts differ: ${mismatched.joinToString()}. Region comparison not performed.",
                    )
                return VisualReport(findings)
            }
            if (am["evidence"] == "DEVICE_PHOTO") return VisualReport(findings)
            if (Files.isSameFile(reference, candidate))
                throw Invalid("Reference and candidate are the same file.")
            val specs = readRegions(regions, am)
            val a = readPng(reference, am, policy)
            val b = readPng(candidate, bm, policy)
            val astats = quality(a, am, reference, policy, findings)
            val bstats = quality(b, bm, candidate, policy, findings)
            checkRegions(a, specs, reference, policy, findings)
            checkRegions(b, specs, candidate, policy, findings)
            for (r in specs) {
                var sum = 0L
                var changed = 0L
                val count = r.width.toLong() * r.height
                for (y in r.y until r.y + r.height) for (x in r.x until r.x + r.width) {
                    val pa = a.getRGB(x, y)
                    val pb = b.getRGB(x, y)
                    val dr = abs(channel(pa, 16) - channel(pb, 16))
                    val dg = abs(channel(pa, 8) - channel(pb, 8))
                    val db = abs(channel(pa, 0) - channel(pb, 0))
                    val da = abs(alpha(pa) - alpha(pb))
                    sum += dr + dg + db
                    if (max(max(dr, dg), max(db, da)) > policy.pixelDelta) changed++
                }
                val mae = sum / (count.toDouble() * 3)
                val fraction = changed.toDouble() / count
                val location = "${candidate}#${r.id}"
                val witness = "${r.x},${r.y},${r.width},${r.height}"
                if (mae > r.maxMae)
                    findings +=
                        Finding(
                            Severity.ERROR,
                            "VISUAL_REGION_MAE",
                            location,
                            "Region MAE=$mae exceeds ${r.maxMae}.",
                            witness,
                        )
                if (fraction > r.maxChanged)
                    findings +=
                        Finding(
                            Severity.ERROR,
                            "VISUAL_REGION_CHANGED",
                            location,
                            "Region changed fraction=$fraction exceeds ${r.maxChanged}.",
                            witness,
                        )
                findings +=
                    Finding(
                        Severity.INFO,
                        "VISUAL_REGION_COMPARISON",
                        location,
                        "Region MAE=$mae; changed=$fraction; pixels=$count.",
                        witness,
                    )
            }
            return VisualReport(findings, referenceStats = astats, candidateStats = bstats)
        } catch (e: Exception) {
            findings +=
                Finding(
                    Severity.BLOCKED,
                    "VISUAL_REGION_INPUT",
                    regions.toString(),
                    e.message ?: e.javaClass.simpleName,
                )
            return VisualReport(findings)
        }
    }

    private data class Region(
        val id: String,
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val minLit: Double,
        val maxLit: Double,
        val minRange: Int,
        val maxMae: Double,
        val maxChanged: Double,
    )

    private fun readRegions(path: Path, meta: Metadata): List<Region> {
        requireFile(path, 65536)
        val bytes = Files.newInputStream(path).use { it.readNBytes(65537) }
        if (bytes.size > 65536) throw Invalid("Region file exceeds 65536 bytes.")
        val text =
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        val lines =
            text
                .lineSequence()
                .mapIndexed { n, raw -> n + 1 to raw.trimEnd() }
                .filter { (_, line) -> line.isNotBlank() && !line.startsWith("#") }
                .toList()
        if (lines.size < 6 || lines.size > 261)
            throw Invalid("Expected 4 scenario bindings, header, and 1..128 regions.")
        val keys = listOf("face", "mode", "surface", "viewport")
        for ((index, key) in keys.withIndex()) {
            val line = lines[index].second
            if (line != "$key\t${meta[key]}")
                throw Invalid(
                    "Region scenario binding mismatch '$key' at line ${lines[index].first}."
                )
        }
        val header =
            "id\tx\ty\twidth\theight\tmin_lit_fraction\tmax_lit_fraction\tmin_luma_range\tmax_mae\tmax_changed_fraction"
        var row = 4
        val bound = keys.toMutableSet()
        while (row < lines.size && lines[row].second.startsWith("bind\t")) {
            val (number, line) = lines[row]
            val parts = line.split('\t')
            if (
                parts.size != 3 ||
                    parts[1] !in meta.scenarioFields() ||
                    !bound.add(parts[1]) ||
                    parts[2] != meta.fields[parts[1]]
            )
                throw Invalid("Invalid or mismatched scenario binding at line $number.")
            row++
        }
        if (row >= lines.size || lines[row].second != header)
            throw Invalid("Missing or invalid region header.")
        row++
        if (lines.size - row !in 1..128) throw Invalid("Expected 1..128 ROI declarations.")
        val result = mutableListOf<Region>()
        val ids = mutableSetOf<String>()
        var totalPixels = 0L
        for ((n, line) in lines.drop(row)) {
            val columns = line.split('\t')
            if (columns.size != 10) throw Invalid("Expected 10 TSV columns at line $n.")
            val id = columns[0]
            if (!id.matches(Regex("[A-Za-z][A-Za-z0-9_.-]{0,63}")) || !ids.add(id))
                throw Invalid("Invalid or duplicate region id at line $n.")
            fun integer(index: Int): Int {
                val s = columns[index]
                if (!s.matches(Regex("[0-9]{1,6}")))
                    throw Invalid("Invalid integer at line $n, column ${index+1}.")
                return s.toInt()
            }
            fun decimal(index: Int): Double {
                val s = columns[index]
                if (!s.matches(Regex("[0-9]{1,3}(\\.[0-9]{1,9})?")))
                    throw Invalid("Invalid decimal at line $n, column ${index+1}.")
                return s.toDouble()
            }
            val x = integer(1)
            val y = integer(2)
            val w = integer(3)
            val h = integer(4)
            if (
                w <= 0 ||
                    h <= 0 ||
                    x >= meta.width ||
                    y >= meta.height ||
                    w > meta.width - x ||
                    h > meta.height - y
            )
                throw Invalid("Out-of-bounds or empty region '$id'.")
            if (
                listOf(x to y, (x + w - 1) to y, x to (y + h - 1), (x + w - 1) to (y + h - 1))
                    .any { (cx, cy) -> !inCircle(cx, cy, meta.width, meta.height) }
            )
                throw Invalid("Region '$id' extends beyond round viewport; no implicit cropping.")
            val minLit = decimal(5)
            val maxLit = decimal(6)
            val range = integer(7)
            val mae = decimal(8)
            val changed = decimal(9)
            if (
                minLit !in 0.0..1.0 ||
                    maxLit !in minLit..1.0 ||
                    range !in 0..255 ||
                    mae !in 0.0..255.0 ||
                    changed !in 0.0..1.0
            )
                throw Invalid("Invalid thresholds for region '$id'.")
            if (minLit == 0.0 && maxLit == 1.0 && range == 0)
                throw Invalid("Region '$id' has no effective standalone quality assertion.")
            totalPixels += w.toLong() * h
            if (totalPixels > meta.width.toLong() * meta.height * 8)
                throw Invalid("Total region area exceeds eight viewports.")
            result += Region(id, x, y, w, h, minLit, maxLit, range, mae, changed)
        }
        return result
    }

    private fun checkRegions(
        raster: BufferedImage,
        specs: List<Region>,
        path: Path,
        p: VisualPolicy,
        findings: MutableList<Finding>,
    ) {
        for (r in specs) {
            var lit = 0L
            var low = 255
            var high = 0
            val pixels = r.width.toLong() * r.height
            for (y in r.y until r.y + r.height) for (x in r.x until r.x + r.width) {
                val pixel = raster.getRGB(x, y)
                if (peak(pixel) > p.litThreshold) lit++
                val v = luma(pixel)
                low = min(low, v)
                high = max(high, v)
            }
            val fraction = lit.toDouble() / pixels
            val range = high - low
            val location = "$path#${r.id}"
            val witness = "${r.x},${r.y},${r.width},${r.height}"
            if (fraction < r.minLit)
                findings +=
                    Finding(
                        Severity.ERROR,
                        "VISUAL_REGION_MISSING",
                        location,
                        "Lit fraction $fraction < required ${r.minLit}. Feature may be absent.",
                        witness,
                    )
            if (fraction > r.maxLit)
                findings +=
                    Finding(
                        Severity.ERROR,
                        "VISUAL_REGION_UNEXPECTED",
                        location,
                        "Lit fraction $fraction > allowed ${r.maxLit}. Unexpected feature or excess ink.",
                        witness,
                    )
            if (range < r.minRange)
                findings +=
                    Finding(
                        Severity.ERROR,
                        "VISUAL_REGION_CONTRAST",
                        location,
                        "Luma range $range < required ${r.minRange}.",
                        witness,
                    )
            findings +=
                Finding(
                    Severity.INFO,
                    "VISUAL_REGION_STATS",
                    location,
                    "Lit fraction=$fraction; luma range=$range; pixels=$pixels.",
                    witness,
                )
        }
    }

    private fun partialHost(meta: Metadata) =
        meta["evidence"] == "HOST_RENDER" &&
            meta["origin"].startsWith("Verity-") &&
            meta["origin"].endsWith("-PARTIAL")

    private fun evidence(meta: Metadata, image: Path, findings: MutableList<Finding>) {
        if (partialHost(meta))
            findings +=
                Finding(
                    Severity.BLOCKED,
                    "VISUAL_PARTIAL_HOST",
                    image.toString(),
                    "Diagnostic partial host frame cannot act as evidence.",
                )
        val kind = meta["evidence"]
        val message =
            when (kind) {
                "DEVICE_PHOTO" ->
                    "Unrectified photograph is not canonical screenshot evidence; pixel/AOD verification blocked."
                "STATIC_PREVIEW" -> "Static asset only. Cannot prove live or device rendering."
                "HOST_RENDER" -> "Host output only. Cannot prove device rendering."
                else ->
                    "Screenshot declared by input metadata; capture origin and device identity are not independently authenticated."
            }
        findings +=
            Finding(
                if (kind == "DEVICE_PHOTO") Severity.BLOCKED else Severity.INFO,
                "VISUAL_EVIDENCE_$kind",
                image.toString(),
                message,
                "origin=${meta["origin"]}; build=${meta["build"]}",
            )
    }

    private fun readMeta(path: Path, policy: VisualPolicy): Metadata {
        requireFile(path, 65536)
        val bytes = Files.newInputStream(path).use { it.readNBytes(65537) }
        if (bytes.size > 65536) throw Invalid("Metadata exceeds 65536 bytes.")
        val decoded =
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        val values = linkedMapOf<String, String>()
        for ((n, raw) in decoded.lineSequence().withIndex()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val at = line.indexOf('=')
            if (at <= 0) throw Invalid("Malformed metadata line ${n + 1}.")
            val key = line.substring(0, at).trim()
            val value = line.substring(at + 1).trim()
            if (key !in required && !key.matches(Regex("param\\.[A-Za-z0-9_.-]{1,80}")))
                throw Invalid("Unknown metadata key '$key'.")
            if (value.isEmpty() || value.length > 1024 || value.any { it.isISOControl() })
                throw Invalid("Invalid value for '$key'.")
            if (values.put(key, value) != null) throw Invalid("Duplicate metadata key '$key'.")
            if (values.size > 128) throw Invalid("Too many metadata fields.")
        }
        val missing = required - values.keys
        if (missing.isNotEmpty())
            throw Invalid("Missing metadata keys: ${missing.sorted().joinToString()}.")
        if (values.keys.none { it.startsWith("param.") })
            throw Invalid(
                "Explicit scenario data required; use param.data=none only for truly data-free faces."
            )
        fun v(k: String) = values.getValue(k)
        Instant.parse(v("instant"))
        ZoneId.of(v("zone"))
        if (v("mode") !in setOf("ACTIVE", "AOD")) throw Invalid("Invalid mode.")
        if (v("surface") !in setOf("LIVE", "PICKER_PREVIEW", "PHONE_PREVIEW", "STATIC_ASSET"))
            throw Invalid("Invalid surface.")
        if (
            v("evidence") !in
                setOf("DEVICE_SCREENSHOT", "HOST_RENDER", "STATIC_PREVIEW", "DEVICE_PHOTO")
        )
            throw Invalid("Invalid evidence.")
        if ((v("surface") == "STATIC_ASSET") != (v("evidence") == "STATIC_PREVIEW"))
            throw Invalid("Static asset surface and evidence must agree.")
        if (
            v("evidence") == "DEVICE_SCREENSHOT" &&
                v("surface") !in setOf("LIVE", "PICKER_PREVIEW", "PHONE_PREVIEW")
        )
            throw Invalid("Invalid screenshot surface.")
        if (v("target_wff") !in setOf("2", "3", "4", "5"))
            throw Invalid("Invalid target WFF version.")
        val size =
            Regex("([0-9]{2,4})x([0-9]{2,4})").matchEntire(v("viewport"))
                ?: throw Invalid("Expected viewport WIDTHxHEIGHT.")
        val w = size.groupValues[1].toInt()
        val h = size.groupValues[2].toInt()
        if (w != h || w !in 32..policy.maxDimension)
            throw Invalid(
                "Expected square canonical round viewport of 32..${policy.maxDimension} pixels."
            )
        return Metadata(values, w, h)
    }

    private fun requireFile(path: Path, maxBytes: Long) {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
            throw Invalid("Not a regular non-symlink file: $path")
        val bytes = Files.size(path)
        if (bytes == 0L || bytes > maxBytes)
            throw Invalid("Input size $bytes outside 1..$maxBytes: $path")
    }

    private fun readPng(path: Path, meta: Metadata, policy: VisualPolicy): BufferedImage {
        requireFile(path, policy.maxEncodedBytes)
        // Validate signature and entire PNG chunk stream (CRC, terminal IEND, no trailing data)
        // before invoking ImageIO, whose PNG reader may tolerate malformed/truncated ancillary
        // data.
        // Decode exactly the validated input bytes, avoiding a second path lookup
        // that could race with replacement or concurrent file changes.
        val png =
            Files.newInputStream(path).use { it.readNBytes(policy.maxEncodedBytes.toInt() + 1) }
        if (png.size.toLong() > policy.maxEncodedBytes)
            throw Invalid("PNG exceeds encoded input limit.")
        java.io.ByteArrayInputStream(png).use { input ->
            val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
            if (!input.readNBytes(8).contentEquals(sig))
                throw Invalid("Expected PNG signature: $path")
            val d = java.io.DataInputStream(input)
            var first = true
            var ended = false
            var seenData = false
            var dataEnded = false
            var seenPalette = false
            var total = 8L
            var chunks = 0
            val buffer = ByteArray(8192)
            while (!ended) {
                val len = d.readInt()
                if (
                    len < 0 ||
                        len.toLong() + 12 > policy.maxEncodedBytes - total ||
                        ++chunks > 10000
                )
                    throw Invalid("PNG chunk exceeds bounds.")
                val type = d.readNBytes(4)
                if (type.size != 4 || type.any { it.toInt() !in 65..90 && it.toInt() !in 97..122 })
                    throw Invalid("Invalid PNG chunk type.")
                val name = type.toString(Charsets.US_ASCII)
                if (first && (name != "IHDR" || len != 13))
                    throw Invalid("PNG must start with IHDR.")
                if (!first && name == "IHDR") throw Invalid("Duplicated PNG IHDR.")
                if (name in setOf("acTL", "fcTL", "fdAT"))
                    throw Invalid("Animated PNG is not a single canonical frame.")
                if (name[0].isUpperCase() && name !in setOf("IHDR", "PLTE", "IDAT", "IEND"))
                    throw Invalid("Unsupported critical PNG chunk: $name.")
                if (name == "PLTE") {
                    if (seenPalette || seenData || len !in 3..768 || len % 3 != 0)
                        throw Invalid("Invalid PNG PLTE.")
                    seenPalette = true
                }
                if (name == "IDAT") {
                    if (dataEnded) throw Invalid("Noncontiguous PNG IDAT.")
                    seenData = true
                } else if (seenData) dataEnded = true
                if (name == "IEND" && (len != 0 || !seenData)) throw Invalid("Invalid PNG IEND.")
                val crc = java.util.zip.CRC32()
                crc.update(type)
                var remaining = len
                while (remaining > 0) {
                    val n = min(remaining, buffer.size)
                    d.readFully(buffer, 0, n)
                    crc.update(buffer, 0, n)
                    remaining -= n
                }
                if (d.readInt().toLong() and 0xffffffffL != crc.value)
                    throw Invalid("PNG CRC mismatch in $name.")
                total += len.toLong() + 12
                first = false
                ended = name == "IEND"
            }
            if (d.read() != -1) throw Invalid("Trailing data after PNG IEND.")
        }
        javax.imageio.stream.MemoryCacheImageInputStream(java.io.ByteArrayInputStream(png)).use {
            stream ->
            val readers = ImageIO.getImageReaders(stream)
            if (!readers.hasNext()) throw Invalid("Missing PNG reader: $path")
            val reader = readers.next()
            try {
                if (!reader.formatName.equals("png", true)) throw Invalid("Not PNG: $path")
                reader.setInput(stream, true, true)
                val w = reader.getWidth(0)
                val h = reader.getHeight(0)
                if (w != meta.width || h != meta.height)
                    throw Invalid(
                        "Raster ${w}x$h does not match declared viewport ${meta.width}x${meta.height}. No implicit rescaling."
                    )
                val raster = reader.read(0) ?: throw Invalid("Unreadable PNG: $path")
                return raster
            } finally {
                reader.dispose()
            }
        }
    }

    private fun inCircle(x: Int, y: Int, w: Int, h: Int): Boolean {
        val dx = 2L * x + 1 - w
        val dy = 2L * y + 1 - h
        return dx * dx + dy * dy <= min(w, h).toLong() * min(w, h)
    }

    private fun alpha(p: Int) = p ushr 24 and 255

    /** Composite over opaque black; invisible RGB does not masquerade as visible ink. */
    private fun channel(p: Int, shift: Int) = ((p ushr shift and 255) * alpha(p) + 127) / 255

    private fun luma(p: Int) =
        (54 * channel(p, 16) + 183 * channel(p, 8) + 19 * channel(p, 0) + 128) / 256

    private fun peak(p: Int) = max(channel(p, 16), max(channel(p, 8), channel(p, 0)))

    private fun quality(
        image: BufferedImage,
        meta: Metadata,
        path: Path,
        p: VisualPolicy,
        findings: MutableList<Finding>,
    ): VisualImageStats {
        var inside = 0L
        var outside = 0L
        var lit = 0L
        var outsideLit = 0L
        var low = 255
        var high = 0
        var lumaSum = 0L
        var partial = 0L
        for (y in 0 until image.height) for (x in 0 until image.width) {
            val pixel = image.getRGB(x, y)
            if (inCircle(x, y, image.width, image.height)) {
                inside++
                if (peak(pixel) > p.litThreshold) lit++
                val v = luma(pixel)
                low = min(low, v)
                high = max(high, v)
                lumaSum += v
                if (alpha(pixel) < 255) partial++
            } else {
                outside++
                if (peak(pixel) > p.litThreshold) outsideLit++
            }
        }
        val stats =
            VisualImageStats(
                image.width,
                image.height,
                inside,
                lit.toDouble() / inside,
                lumaSum.toDouble() / inside,
                high - low,
                if (outside == 0L) 0.0 else outsideLit.toDouble() / outside,
                partial.toDouble() / inside,
            )
        fun finding(code: String, condition: Boolean, message: String) {
            if (condition) findings += Finding(Severity.ERROR, code, path.toString(), message)
        }
        finding(
            "VISUAL_BLANK",
            stats.litFraction < p.minimumLitFraction,
            "Lit pixel fraction ${stats.litFraction} is below ${p.minimumLitFraction}.",
        )
        finding(
            "VISUAL_CONTRAST",
            stats.dynamicRange < p.minimumDynamicRange,
            "Luma range ${stats.dynamicRange} below ${p.minimumDynamicRange}; this heuristic does not establish text contrast.",
        )
        finding(
            "VISUAL_CIRCLE",
            stats.outsideLitFraction > p.maximumOutsideLitFraction,
            "Lit outer-corner fraction ${stats.outsideLitFraction} exceeds ${p.maximumOutsideLitFraction}; canonical round viewport required.",
        )
        finding(
            "VISUAL_AOD_AREA",
            meta["mode"] == "AOD" && stats.litFraction > p.maximumAodLitFraction,
            "AOD lit-area fraction ${stats.litFraction} exceeds project policy ${p.maximumAodLitFraction}. Not a battery-power measurement.",
        )
        findings +=
            Finding(
                Severity.INFO,
                "VISUAL_IMAGE_STATS",
                path.toString(),
                "Lit=${stats.litFraction}, mean luma=${stats.meanLuma}, range=${stats.dynamicRange}, outside=${stats.outsideLitFraction}, nonopaque=${stats.partialAlphaFraction}.",
            )
        return stats
    }
}
