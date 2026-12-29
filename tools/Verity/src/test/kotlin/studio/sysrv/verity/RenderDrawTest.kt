// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

object RenderDrawTest {
    private class Fixture : RenderDraw.Access {
        val issues = mutableListOf<Pair<Severity, String>>()

        override fun children(e: Element) =
            (0 until e.childNodes.length).mapNotNull { e.childNodes.item(it) as? Element }

        override fun attr(e: Element, key: String, default: String) =
            e.getAttribute(key).ifEmpty { default }

        override fun num(e: Element, key: String, default: Double) =
            attr(e, key, default.toString()).toDouble()

        override fun color(e: Element, key: String, default: Color): Color {
            val color = attr(e, key)
            return if (color.isBlank()) default
            else
                Color(
                    (color.drop(1).toLong(16) or if (color.length == 7) 0xff000000L else 0L)
                        .toInt(),
                    true,
                )
        }

        override fun issue(e: Element, code: String, message: String, severity: Severity) {
            issues += severity to code
        }
    }

    private fun run(xml: String): Pair<BufferedImage, Fixture> {
        val root =
            DocumentBuilderFactory.newInstance()
                .newDocumentBuilder()
                .parse(ByteArrayInputStream(("<PartDraw>" + xml + "</PartDraw>").toByteArray()))
                .documentElement
        val image = BufferedImage(100, 100, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        val fixture = Fixture()
        try {
            RenderDraw.render(fixture, root, g)
        } finally {
            g.dispose()
        }
        return image to fixture
    }

    private fun alpha(i: BufferedImage, x: Int, y: Int) = i.getRGB(x, y) ushr 24

    @JvmStatic
    fun main(args: Array<String>) {
        var tests = 0
        fun test(f: () -> Unit) {
            f()
            tests++
        }
        test {
            val (i, f) =
                run(
                    """<Rectangle x="10" y="20" width="30" height="40"><Fill color="#ff123456"/></Rectangle>"""
                )
            check(i.getRGB(20, 30) == 0xff123456.toInt())
            check(alpha(i, 9, 30) == 0 && alpha(i, 40, 30) == 0)
            check(f.issues.isEmpty())
        }
        test {
            val (i, f) =
                run(
                    """<RoundRectangle x="10" y="10" width="30" height="40" cornerRadiusX="10" cornerRadiusY="9"><Fill color="#ffffff"/></RoundRectangle>"""
                )
            check(alpha(i, 10, 10) == 0)
            check(alpha(i, 25, 11) == 255)
            check(f.issues.isEmpty())
        }
        test {
            val (i, f) =
                run(
                    """<Ellipse x="20" y="10" width="30" height="40"><Fill color="#ffffff"/></Ellipse>"""
                )
            check(alpha(i, 35, 30) == 255)
            check(alpha(i, 20, 10) == 0)
            check(f.issues.isEmpty())
        }
        test {
            val (i, f) =
                run(
                    """<Line startX="20" startY="30" endX="70" endY="30"><Stroke cap="ROUND" thickness="10" color="#ffffff"/></Line>"""
                )
            check(alpha(i, 17, 30) == 255 && alpha(i, 73, 30) == 255 && alpha(i, 14, 30) == 0)
            check(f.issues.isEmpty())
        }
        test {
            val (i, f) =
                run(
                    """<Line startX="20" startY="30" endX="70" endY="30"><Stroke cap="BUTT" thickness="10" color="#ffffff"/></Line>"""
                )
            check(alpha(i, 19, 30) == 0 && alpha(i, 20, 30) == 255 && alpha(i, 70, 30) == 0)
            check(f.issues.isEmpty())
        }
        test {
            val (i, f) =
                run(
                    """<Arc centerX="50" centerY="50" width="60" height="60" startAngle="0" endAngle="90"><Stroke cap="ROUND" thickness="6" color="#ffffff"/></Arc>"""
                )
            check(alpha(i, 50, 20) == 255 && alpha(i, 80, 50) == 255 && alpha(i, 71, 29) > 200)
            check(alpha(i, 20, 50) == 0 && alpha(i, 50, 80) == 0)
            check(f.issues.isEmpty())
        }
        test {
            val (i, f) =
                run(
                    """<Arc centerX="50" centerY="50" width="60" height="60" startAngle="0" endAngle="270" direction="COUNTER_CLOCKWISE"><Stroke cap="ROUND" thickness="6" color="#ffffff"/></Arc>"""
                )
            check(alpha(i, 50, 20) == 255 && alpha(i, 20, 50) == 255 && alpha(i, 29, 29) > 200)
            check(alpha(i, 80, 50) == 0 && alpha(i, 50, 80) == 0)
            check(f.issues.isEmpty())
        }
        test {
            check(RenderDraw.arcSweep(350.0, 10.0, "CLOCKWISE") == 20.0)
            check(RenderDraw.arcSweep(10.0, 350.0, "COUNTER_CLOCKWISE") == -20.0)
            check(RenderDraw.arcSweep(0.0, 360.0, "CLOCKWISE") == 360.0)
            check(RenderDraw.arcSweep(10.0, 10.0, "CLOCKWISE") == 0.0)
        }
        test {
            val (i, f) =
                run(
                    """<Rectangle x="0" y="0" width="100" height="100"><Fill color="#ffffff"><LinearGradient startX="0" startY="0" endX="100" endY="0" colors="#ff0000 #0000ff" positions="0 1"/></Fill></Rectangle>"""
                )
            val left = Color(i.getRGB(10, 50))
            val right = Color(i.getRGB(90, 50))
            check(left.red > 220 && left.blue < 40)
            check(right.blue > 220 && right.red < 40)
            check(f.issues.isEmpty())
        }
        test {
            val (i, f) =
                run(
                    """<Rectangle x="0" y="0" width="100" height="100"><Fill color="#ffffff"><RadialGradient centerX="50" centerY="50" radius="25" colors="#ffffff #000000"/></Fill></Rectangle>"""
                )
            check(Color(i.getRGB(50, 50)).red > 245 && Color(i.getRGB(90, 50)).red == 0)
            check(f.issues.isEmpty())
        }
        test {
            val (i, f) =
                run(
                    """<Line startX="10" startY="10" endX="90" endY="10"><Stroke thickness="4" dashIntervals="10 10" color="#ffffff"/></Line>"""
                )
            check(alpha(i, 15, 10) == 255 && alpha(i, 25, 10) == 0 && alpha(i, 35, 10) == 255)
            check(f.issues.isEmpty())
        }
        test {
            val (i, f) = run("""<Polygon points="1 2 3"><Fill color="#ffffff"/></Polygon>""")
            check(alpha(i, 1, 2) == 0)
            check(f.issues.single().first == Severity.BLOCKED)
        }
        test {
            val (_, f) =
                run(
                    """<Ellipse x="2" y="2" width="-1" height="5"><Fill color="#ffffff"/></Ellipse>"""
                )
            check(f.issues.single().first == Severity.ERROR)
        }
        test {
            val (_, f) =
                run(
                    """<Rectangle x="0" y="0" width="100" height="100"><Fill color="#ffffff"><LinearGradient startX="0" startY="0" endX="100" endY="0" colors="#ff0000 #000000 #0000ff" positions="0 0 1"/></Fill></Rectangle>"""
                )
            check(f.issues.single().first == Severity.BLOCKED)
        }
        test {
            val (_, f) =
                run(
                    """<Line startX="20" startY="20" endX="30" endY="30"><Fill color="#ffffff"/></Line>"""
                )
            check(f.issues.single().first == Severity.ERROR)
        }
        test {
            val xml =
                """
                <WatchFace width="100" height="100"><Scene><PartDraw>
                  <Line startX="0" startY="0" endX="0" endY="0"><Stroke color="#00000000" thickness="1"/>
                    <Transform target="startX" value="[MINUTE]"/><Reference name="minuteX" source="startX" defaultValue="0"/>
                  </Line>
                  <Rectangle x="0" y="20" width="15" height="10"><Transform target="x" value="[REFERENCE.minuteX]"/>
                    <Fill color="#ff123456"><Variant mode="AMBIENT" target="color" value="#ffabcdef"/></Fill>
                  </Rectangle>
                </PartDraw></Scene></WatchFace>
                """
                    .trimIndent()
            val root =
                DocumentBuilderFactory.newInstance()
                    .newDocumentBuilder()
                    .parse(ByteArrayInputStream(xml.toByteArray()))
                    .documentElement
            val part = root.getElementsByTagName("PartDraw").item(0) as Element
            // This integration fixture checks sequential invisible-reference
            // evaluation and mode-specific style resolution, not stubs.
            for (ambient in listOf(false, true)) {
                val image = BufferedImage(100, 100, BufferedImage.TYPE_INT_ARGB)
                val issues = linkedMapOf<String, Finding>()
                val fixture =
                    RenderFixture(
                        instant = java.time.Instant.parse("2026-12-28T10:42:00Z"),
                        ambient = ambient,
                    )
                val ctx = RenderContext(java.nio.file.Path.of("."), fixture, root, issues)
                val g = image.createGraphics()
                try {
                    RenderDraw.render(ctx, part, g)
                } finally {
                    g.dispose()
                }
                check(
                    image.getRGB(45, 25) == if (ambient) 0xffabcdef.toInt() else 0xff123456.toInt()
                )
                check(alpha(image, 20, 25) == 0)
                check(issues.isEmpty()) { issues.toString() }
            }
        }
        println("RenderDrawTest: $tests analytic/negative/integration cases passed")
    }
}
