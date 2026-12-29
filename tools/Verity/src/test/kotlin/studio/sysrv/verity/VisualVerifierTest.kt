package studio.sysrv.verity

import java.awt.Color
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

/** Dependency-free test main, executable on the CI JVM in headless mode. */
object VisualVerifierTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val dir = Files.createTempDirectory("verity-visual-test-")
        try {
            val ref = dir.resolve("reference.png")
            val candidate = dir.resolve("candidate.png")
            val a = dir.resolve("ref.properties")
            val b = dir.resolve("candidate.properties")
            val allFacts =
                """
                face=turnpoint
                instant=2026-12-28T10:08:12Z
                zone=UTC
                mode=ACTIVE
                surface=LIVE
                palette=blue
                target_wff=4
                viewport=96x96
                evidence=HOST_RENDER
                origin=test-fixture
                build=reference
                param.route=READY
                param.steps=1200
                param.heart_rate=65
                """
                    .trimIndent()
            fun facts(path: Path, content: String = allFacts) {
                Files.writeString(path, content)
            }
            fun image(
                path: Path,
                arrow: Boolean = true,
                blank: Boolean = false,
                outside: Boolean = false,
                wide: Boolean = false,
                alpha: Boolean = false,
                dim: Int = 96,
            ) {
                val bitmap = BufferedImage(dim, dim, BufferedImage.TYPE_INT_ARGB)
                val g = bitmap.createGraphics()
                g.color = if (alpha) Color(0, 0, 0, 0) else Color.BLACK
                g.fillRect(0, 0, dim, dim)
                g.color = Color.WHITE
                if (!blank) {
                    g.fillRect(42, 18, 5, 53)
                    if (arrow) g.fillRect(44, 24, 32, 6)
                    if (wide) g.fillOval(8, 8, 80, 80)
                }
                if (outside) g.fillRect(0, 0, 20, 20)
                g.dispose()
                check(ImageIO.write(bitmap, "png", path.toFile()))
            }
            fun compare(
                mask: Path? = null,
                diff: Path? = null,
                policy: VisualPolicy = VisualPolicy(),
            ) = VisualVerifier.compare(ref, candidate, a, b, diff, mask, policy)
            fun VisualReport.has(code: String) = findings.any { it.code == code }
            fun VisualReport.clean() = findings.none {
                it.severity == Severity.ERROR || it.severity == Severity.BLOCKED
            }
            var tests = 0
            fun test(label: String, body: () -> Unit) {
                body()
                tests++
                println("PASS $label")
            }
            facts(a)
            facts(b, allFacts.replace("build=reference", "build=candidate"))
            image(ref)
            image(candidate)
            test("identical independent host images") {
                val r = compare(diff = dir.resolve("diff.png"))
                check(r.clean())
                check(r.metrics?.mae == 0.0)
                check(r.metrics.ssim == 1.0)
                check(Files.isRegularFile(dir.resolve("diff.png")))
            }
            test("missing hand fails local tile even with sparse dial") {
                image(candidate, arrow = false)
                val r = compare()
                check(r.has("VISUAL_TILE"))
                check(!r.clean())
                check(r.metrics?.worstTileMae ?: 0.0 > 8.0)
                image(candidate)
            }
            test("different scenario data blocked before diff") {
                facts(b, allFacts.replace("param.steps=1200", "param.steps=12"))
                check(compare().let { it.has("VISUAL_SCENARIO_MISMATCH") && it.metrics == null })
                facts(b)
            }
            test("different instant, AOD, target, palette, surface and evidence are blocked") {
                for ((old, replacement) in
                    listOf(
                        "10:08:12Z" to "10:08:13Z",
                        "mode=ACTIVE" to "mode=AOD",
                        "target_wff=4" to "target_wff=3",
                        "palette=blue" to "palette=red",
                        "surface=LIVE" to "surface=PICKER_PREVIEW",
                        "evidence=HOST_RENDER" to "evidence=DEVICE_SCREENSHOT",
                    )) {
                    facts(b, allFacts.replace(old, replacement))
                    check(compare().has("VISUAL_SCENARIO_MISMATCH"))
                }
                facts(b)
            }
            test("device photographs blocked, not pixel proof") {
                val photo = allFacts.replace("evidence=HOST_RENDER", "evidence=DEVICE_PHOTO")
                facts(a, photo)
                facts(b, photo)
                check(
                    compare().let { it.has("VISUAL_EVIDENCE_DEVICE_PHOTO") && it.metrics == null }
                )
                facts(a)
                facts(b)
            }
            test("static preview cannot establish live parity") {
                val asset =
                    allFacts
                        .replace("evidence=HOST_RENDER", "evidence=STATIC_PREVIEW")
                        .replace("surface=LIVE", "surface=STATIC_ASSET")
                facts(a, asset)
                facts(b, asset)
                check(compare().has("VISUAL_EVIDENCE_STATIC_PREVIEW"))
                facts(a)
                facts(b)
            }
            test("blank and insufficient contrast are errors") {
                image(candidate, blank = true)
                val r = VisualVerifier.inspect(candidate, b)
                check(r.has("VISUAL_BLANK"))
                check(r.has("VISUAL_CONTRAST"))
                image(candidate)
            }
            test("bright AOD fails area policy") {
                facts(b, allFacts.replace("mode=ACTIVE", "mode=AOD"))
                image(candidate, wide = true)
                check(VisualVerifier.inspect(candidate, b).has("VISUAL_AOD_AREA"))
                facts(b)
                image(candidate)
            }
            test("corner leakage and alpha difference fail") {
                image(candidate, outside = true)
                check(compare().has("VISUAL_CIRCLE"))
                image(candidate, alpha = true)
                check(compare().has("VISUAL_ALPHA"))
                image(candidate)
            }
            test("dimension mismatch and CRC corruption blocked") {
                image(candidate, dim = 80)
                check(compare().has("VISUAL_INPUT"))
                image(candidate)
                val bytes = Files.readAllBytes(candidate)
                bytes[bytes.size - 5] = (bytes[bytes.size - 5].toInt() xor 1).toByte()
                Files.write(candidate, bytes)
                check(compare().has("VISUAL_INPUT"))
                image(candidate)
            }
            test("trailing bytes and truncated PNG blocked") {
                val clean = Files.readAllBytes(candidate)
                Files.write(candidate, clean + byteArrayOf(1))
                check(compare().has("VISUAL_INPUT"))
                Files.write(candidate, clean.copyOf(clean.size - 3))
                check(compare().has("VISUAL_INPUT"))
                image(candidate)
            }
            test("duplicate metadata and missing explicit scenario data blocked") {
                facts(b, "$allFacts\npalette=blue")
                check(compare().has("VISUAL_INPUT"))
                facts(
                    b,
                    allFacts
                        .lineSequence()
                        .filterNot { it.startsWith("param.") }
                        .joinToString("\n"),
                )
                check(compare().has("VISUAL_INPUT"))
                facts(b)
            }
            test("mask requires a reason and cannot hide most pixels") {
                val m = dir.resolve("mask.png")
                val bitmap = BufferedImage(96, 96, BufferedImage.TYPE_INT_RGB)
                ImageIO.write(bitmap, "png", m.toFile())
                check(compare(mask = m).has("VISUAL_INPUT"))
                check(
                    compare(mask = m, policy = VisualPolicy(maskReason = "unstable fixture"))
                        .has("VISUAL_INPUT")
                )
                val g = bitmap.createGraphics()
                g.color = Color.WHITE
                g.fillRect(0, 0, 96, 96)
                g.color = Color.BLACK
                g.fillRect(46, 46, 4, 4)
                g.dispose()
                ImageIO.write(bitmap, "png", m.toFile())
                val r = compare(mask = m, policy = VisualPolicy(maskReason = "unstable fixture"))
                check(r.clean() && r.has("VISUAL_MASK"))
            }
            test("same path not independent, existing diff never overwritten") {
                check(VisualVerifier.compare(ref, ref, a, b).has("VISUAL_INPUT"))
                val diff = dir.resolve("diff.png")
                val before = Files.readAllBytes(diff)
                check(compare(diff = diff).has("VISUAL_DIFF_WRITE"))
                check(Files.readAllBytes(diff).contentEquals(before))
            }
            test("named READY time ROI catches sparse feature hidden in global averages") {
                val regions = dir.resolve("regions.tsv")
                val spec =
                    listOf(
                            "face\tturnpoint",
                            "mode\tACTIVE",
                            "surface\tLIVE",
                            "viewport\t96x96",
                            "bind\tparam.route\tREADY",
                            "id\tx\ty\twidth\theight\tmin_lit_fraction\tmax_lit_fraction\tmin_luma_range\tmax_mae\tmax_changed_fraction",
                            "ready_time\t54\t50\t10\t10\t0.01\t0.5\t10\t0.5\t0.01",
                        )
                        .joinToString("\n")
                Files.writeString(regions, spec)
                image(ref)
                image(candidate)
                val full = ImageIO.read(ref.toFile())
                // Two dim pixels in a tiny required time region: below global tolerance.
                full.setRGB(57, 55, Color(40, 40, 40).rgb)
                full.setRGB(58, 55, Color(40, 40, 40).rgb)
                ImageIO.write(full, "png", ref.toFile())
                check(compare().clean())
                check(VisualVerifier.verifyRegions(ref, a, regions).clean())
                val missing = VisualVerifier.verifyRegions(candidate, b, regions)
                check(missing.has("VISUAL_REGION_MISSING"))
                check(missing.has("VISUAL_REGION_CONTRAST"))
                check(
                    VisualVerifier.compareRegions(ref, candidate, a, b, regions)
                        .has("VISUAL_REGION_MAE")
                )
                check(
                    VisualVerifier.compareRegions(ref, candidate, a, b, regions)
                        .has("VISUAL_REGION_CHANGED")
                )
                check(missing == VisualVerifier.verifyRegions(candidate, b, regions))
                image(ref)
                image(candidate)
            }
            test("region schema, metadata and photo failures are blocked") {
                val regions = dir.resolve("regions.tsv")
                val valid = Files.readString(regions)
                check(
                    VisualVerifier.verifyRegions(
                            candidate,
                            dir.resolve("missing.properties"),
                            regions,
                        )
                        .has("VISUAL_REGION_INPUT")
                )
                facts(b, allFacts.replace("param.route=READY", "param.route=ACTIVE"))
                check(
                    VisualVerifier.verifyRegions(candidate, b, regions).has("VISUAL_REGION_INPUT")
                )
                facts(b)
                Files.writeString(regions, valid.replace("ready_time\t54\t50", "ready_time\t0\t0"))
                check(
                    VisualVerifier.verifyRegions(candidate, b, regions).has("VISUAL_REGION_INPUT")
                )
                Files.writeString(regions, valid.replace("0.01\t0.5", "NaN\t0.5"))
                check(
                    VisualVerifier.verifyRegions(candidate, b, regions).has("VISUAL_REGION_INPUT")
                )
                Files.writeString(regions, valid)
                facts(b, allFacts.replace("evidence=HOST_RENDER", "evidence=DEVICE_PHOTO"))
                check(
                    VisualVerifier.verifyRegions(candidate, b, regions)
                        .has("VISUAL_EVIDENCE_DEVICE_PHOTO")
                )
                facts(b)
            }
            println("$tests visual test groups passed")
        } finally {
            Files.walk(dir).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
            }
        }
    }
}
