// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.awt.Color
import java.awt.Font
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.time.LocalTime
import javax.imageio.ImageIO
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import org.w3c.dom.Element

/** Analytic time/format assertions and independent raster bounds/negative controls. */
object RenderTextTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val t = LocalTime.of(0, 4, 9)
        check(RenderText.clock("hh:mm:ss", t, true) == "00:04:09")
        check(RenderText.clock("h:mm", t, false) == "12:04")
        check(RenderText.clock("hh_10 hh_1:mm_10 mm_1:ss_10 ss_1", t, false) == "1 2:0 4:0 9")
        check(RenderText.clock("hh:mm", LocalTime.of(23, 58), false) == "11:58")
        check(runCatching { RenderText.clock("unsupported", t, true) }.isFailure)
        check(
            RenderText.template(
                "%s %02d %% %s",
                listOf(Value.Str("MON"), Value.Num(4.0), Value.Num(80.0)),
            ) == "MON 04 % 80"
        )
        check(RenderText.template("%s:%02d", listOf(Value.Num(12.0), Value.Num(0.0))) == "12:00")
        check(RenderText.template("%d°", listOf(Value.Num(-2.0))) == "-2°")
        check(RenderText.template("%.2f", listOf(Value.Num(3.125))) == "3.13")
        check(runCatching { RenderText.template("%d", listOf(Value.Str("x"))) }.isFailure)
        check(runCatching { RenderText.template("%128000d", listOf(Value.Num(1.0))) }.isFailure)
        check(runCatching { RenderText.template("%s", emptyList()) }.isFailure)
        check(runCatching { RenderText.template("%s", listOf(Value.Null)) }.isFailure)
        check(
            runCatching { RenderText.template("%s", listOf(Value.Str("x".repeat(5000)))) }.isFailure
        )
        fun raster(
            text: String,
            w: Int,
            h: Int,
            alignment: String,
            vertical: String,
            auto: Boolean,
            ellipsis: Boolean,
        ): Pair<BufferedImage, RenderText.LineInfo> {
            val image = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
            val g = image.createGraphics()
            try {
                return image to
                    RenderText.paintLine(
                        g,
                        text,
                        Font(Font.MONOSPACED, Font.PLAIN, 24),
                        24f,
                        w.toDouble(),
                        h.toDouble(),
                        alignment,
                        vertical,
                        auto,
                        ellipsis,
                        12f,
                        Color.WHITE,
                    )
            } finally {
                g.dispose()
            }
        }
        fun bounds(image: BufferedImage): IntArray {
            val xs = mutableListOf<Int>()
            val ys = mutableListOf<Int>()
            for (y in 0 until image.height) for (x in 0 until image.width) if (
                image.getRGB(x, y) ushr 24 > 127
            ) {
                xs += x
                ys += y
            }
            check(xs.isNotEmpty())
            return intArrayOf(xs.min(), ys.min(), xs.max(), ys.max())
        }
        val (center, c) = raster("12:00", 150, 70, "CENTER", "CENTER", false, false)
        val cb = bounds(center)
        check(abs((cb[0] + cb[2]) / 2.0 - 75) < 5)
        check(abs((cb[1] + cb[3]) / 2.0 - 35) < 7)
        check(!c.clipped)
        val (left, l) = raster("12:00", 150, 70, "START", "TOP", false, false)
        val (right, r) = raster("12:00", 150, 70, "END", "BOTTOM", false, false)
        check(l.x == 0f && r.x > c.x)
        check(bounds(left)[0] < cb[0] && bounds(right)[0] > cb[0])
        check(bounds(left)[1] < cb[1] && bounds(right)[1] > cb[1])
        val (_, baseline) = raster("12", 120, 80, "CENTER", "CENTER_ON_BASELINE", false, false)
        check(baseline.baseline == 40f)
        val (fit, shrunk) = raster("LONG", 45, 26, "CENTER", "CENTER", true, false)
        check(shrunk.fontSize in 12f..<24f && !shrunk.clipped)
        bounds(fit)
        val (_, el) = raster("LONG DISPLAY", 55, 30, "CENTER", "CENTER", true, true)
        check(el.fontSize == 12f && el.rendered.endsWith("…") && !el.clipped)
        val (_, clip) = raster("LONG DISPLAY", 55, 30, "CENTER", "CENTER", false, false)
        check(clip.clipped)
        val (same, _) = raster("12:00", 150, 70, "CENTER", "CENTER", false, false)
        check(
            (0 until 70).all { y ->
                (0 until 150).all { x -> same.getRGB(x, y) == center.getRGB(x, y) }
            }
        )
        val (missing, _) = raster("12:01", 150, 70, "CENTER", "CENTER", false, false)
        check(
            (0 until 70).any { y ->
                (0 until 150).any { x -> missing.getRGB(x, y) != center.getRGB(x, y) }
            }
        )
        // Actual DOM, WFF expression resolver, transformed Font color and rendered
        // pixels—not merely independent helper math. No system-font fidelity claim.
        val xml =
            """<WatchFace width="100" height="50"><Scene><PartText x="0" y="0" width="100" height="50"><Text maxLines="1" align="CENTER"><Font family="SYNC_TO_DEVICE" size="20" color="#FFFFFF"><Transform target="color" value="[CONFIGURATION.theme.0]"/><Template>%02d:%02d<Parameter expression="[HOUR_0_23]"/><Parameter expression="[MINUTE]"/></Template></Font></Text></PartText></Scene><UserConfigurations><ColorConfiguration id="theme" defaultValue="red"><ColorOption id="red" colors="#FF0000"/></ColorConfiguration></UserConfigurations></WatchFace>"""
        val doc =
            DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream())
        val root = doc.documentElement
        val part = doc.getElementsByTagName("PartText").item(0) as Element
        val temp = Files.createTempDirectory("verity-render-text-")
        try {
            val findings = mutableMapOf<String, Finding>()
            val ctx = RenderContext(temp, RenderFixture(), root, findings)
            val im = BufferedImage(100, 50, BufferedImage.TYPE_INT_ARGB)
            val g = im.createGraphics()
            try {
                RenderText.render(ctx, part, g)
            } finally {
                g.dispose()
            }
            val visible =
                (0 until 50)
                    .flatMap { y -> (0 until 100).map { x -> im.getRGB(x, y) } }
                    .filter { it ushr 24 > 127 }
            check(visible.isNotEmpty())
            check(
                visible.all {
                    (it shr 16 and 255) > 200 && (it shr 8 and 255) == 0 && (it and 255) == 0
                }
            )
            check(
                findings.values.any {
                    it.code == "RENDER_DEVICE_FONT" && it.severity == Severity.BLOCKED
                }
            )
            check(findings.values.none { it.code == "RENDER_TEMPLATE" })
        } finally {
            Files.deleteIfExists(temp)
        }
        val bitmapDir = Files.createTempDirectory("verity-bitmap-text-")
        try {
            val images = Files.createDirectory(bitmapDir.resolve("drawable-nodpi"))
            fun image(name: String, width: Int, height: Int, color: Int) {
                val im = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
                for (y in 0 until height) for (x in 0 until width) im.setRGB(x, y, color)
                check(ImageIO.write(im, "png", images.resolve("$name.png").toFile()))
            }
            image("ten", 12, 8, 0xFFFFFFFF.toInt())
            image("ten2x", 24, 16, 0xFFFFFFFF.toInt())
            image("one", 4, 8, 0xFFFF0000.toInt())
            image("zero", 4, 8, 0xFF00FF00.toInt())
            val definitions =
                """<BitmapFonts><BitmapFont name="test"><Word name="10" resource="ten" width="12" height="8"/><Character name="1" resource="one" width="4" height="8"/><Character name="0" resource="zero" width="4" height="8"/></BitmapFont></BitmapFonts>"""
            fun bitmap(
                value: String,
                size: Int = 8,
                extra: String = "",
                def: String = definitions,
            ): RenderResult {
                val xml =
                    """<WatchFace width="32" height="32">$def<Scene backgroundColor="#00000000"><PartText x="0" y="0" width="32" height="32"><Text align="CENTER" maxLines="1" verticalAlign="CENTER"><BitmapFont family="test" size="$size" $extra>$value</BitmapFont></Text></PartText></Scene></WatchFace>"""
                return SceneRenderer.render(
                    xml.toByteArray(),
                    bitmapDir,
                    RenderFixture(width = 32, height = 32),
                )
            }
            val word = bitmap("10")
            check(word.findings.none { it.severity in setOf(Severity.ERROR, Severity.BLOCKED) }) {
                word.findings.toString()
            }
            check(bounds(word.image!!) contentEquals intArrayOf(10, 12, 21, 19))
            val dense =
                bitmap("10", def = definitions.replace("resource=\"ten\"", "resource=\"ten2x\""))
            check(dense.findings.none { it.severity in setOf(Severity.ERROR, Severity.BLOCKED) }) {
                dense.findings.toString()
            }
            check(bounds(dense.image!!) contentEquals bounds(word.image))
            val chars = bitmap("01")
            check(chars.findings.none { it.severity in setOf(Severity.ERROR, Severity.BLOCKED) }) {
                chars.findings.toString()
            }
            check(bounds(chars.image!!) contentEquals intArrayOf(12, 12, 19, 19))
            check(chars.image.getRGB(12, 12) == 0xFF00FF00.toInt())
            check(chars.image.getRGB(19, 12) == 0xFFFF0000.toInt())
            val template =
                bitmap(
                    """<Template>%02d<Parameter expression="[HOUR_0_23]"/></Template>""",
                    extra = """color="#4488EE" """,
                )
            check(
                template.findings.none { it.severity in setOf(Severity.ERROR, Severity.BLOCKED) }
            ) {
                template.findings.toString()
            }
            check(template.image!!.getRGB(10, 12) == 0xFF4488EE.toInt())
            for (failure in
                listOf(
                    bitmap("11", 10),
                    bitmap("99"),
                    bitmap("100"),
                    bitmap("10", def = definitions.replace("""width="12"""", """width="11"""")),
                )) check(
                failure.findings.any {
                    it.code == "RENDER_BITMAP_FONT" && it.severity == Severity.BLOCKED
                }
            )
            val duplicate =
                bitmap(
                    "10",
                    def =
                        definitions.replace(
                            "</BitmapFont>",
                            """<Word name="10" resource="ten" width="12" height="8"/></BitmapFont>""",
                        ),
                )
            check(
                duplicate.findings.any {
                    it.code == "RENDER_BITMAP_FONT" && it.severity == Severity.ERROR
                }
            )
        } finally {
            bitmapDir.toFile().deleteRecursively()
        }
        println(
            "RenderTextTest: formatting, raster bounds, negative controls and DOM+fixture integration passed"
        )
    }
}
