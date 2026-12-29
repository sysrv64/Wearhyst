// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.awt.Color
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.time.Instant
import javax.imageio.ImageIO

object SceneRendererTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val p = Files.createTempDirectory("verity-render-core")
        try {
            val res = Files.createDirectory(p.resolve("drawable-nodpi"))
            val raster =
                BufferedImage(24, 24, BufferedImage.TYPE_INT_ARGB).apply {
                    for (y in 0 until height) for (x in 0 until width) setRGB(
                        x,
                        y,
                        if (x < 12) Color.WHITE.rgb else 0,
                    )
                }
            ImageIO.write(raster, "PNG", res.resolve("needle.png").toFile())
            val fixture =
                RenderFixture(
                    instant = Instant.parse("2026-01-01T00:15:00Z"),
                    width = 128,
                    height = 128,
                )
            fun render(s: String, f: RenderFixture = fixture) =
                SceneRenderer.render(
                    ("<WatchFace width=\"128\" height=\"128\"><Scene backgroundColor=\"#000000\">$s</Scene></WatchFace>")
                        .toByteArray(),
                    p,
                    f,
                )
            val src =
                """
                <Group name="dial" x="12" y="12" width="100" height="100">
                    <PartDraw x="22" y="22" width="56" height="56">
                        <Ellipse x="12" y="12" width="32" height="32"><Fill color="#ff0000"/></Ellipse>
                    </PartDraw>
                    <Group name="needle" x="38" y="38" width="24" height="24" pivotX="0.5" pivotY="0.5">
                        <Transform target="angle" value="[MINUTE]*6"/>
                        <PartImage x="0" y="0" width="24" height="24" tintColor="#00ff00"><Image resource="needle"/></PartImage>
                        <Variant target="alpha" mode="AMBIENT" value="0"/>
                    </Group>
                </Group>
            """
            val r = render(src)
            check(r.findings.none { it.severity in setOf(Severity.ERROR, Severity.BLOCKED) }) {
                r.findings
            }
            val im = checkNotNull(r.image)
            check(im.getRGB(64, 55) == Color.GREEN.rgb)
            check(im.getRGB(55, 64) == Color.RED.rgb)
            check(r.events.last().angle == 90.0)
            val a = render(src, fixture.copy(ambient = true))
            check(a.findings.none { it.severity == Severity.ERROR }) { a.findings }
            check(a.image!!.getRGB(64, 55) == Color.RED.rgb)
            check(a.events.none { it.tag == "PartImage" })
            val q =
                render(
                    """<Condition><Expressions><Expression name="hit">[MINUTE]==15</Expression></Expressions><Compare expression="hit"><PartDraw x="0" y="0" width="128" height="128"><Ellipse x="40" y="40" width="40" height="40"><Fill color="#ffffff"/></Ellipse></PartDraw></Compare><Default><PartDraw x="0" y="0" width="128" height="128"><Ellipse x="40" y="40" width="40" height="40"><Fill color="#ff0000"/></Ellipse></PartDraw></Default></Condition>"""
                )
            check(q.image!!.getRGB(64, 64) == Color.WHITE.rgb)
            check(q.events.size == 1)
            val packed =
                render(
                    """<PartDraw x="0" y="0" width="128" height="128"><Ellipse x="40" y="40" width="40" height="40"><Fill color="#ffffff"><Transform target="color" value="colorRgb(13,21,34)"/></Fill></Ellipse></PartDraw>"""
                )
            check(packed.findings.none { it.severity in setOf(Severity.ERROR, Severity.BLOCKED) }) {
                packed.findings
            }
            check(packed.image!!.getRGB(64, 64) == Color(13, 21, 34).rgb)
            val conflict = render(src, fixture.copy(data = mapOf("MINUTE" to Value.Num(1.0))))
            check(conflict.image == null && conflict.findings.any { it.severity == Severity.ERROR })
            val layers =
                """
                <Group name="mask" x="0" y="0" width="128" height="128">
                    <PartDraw x="0" y="0" width="128" height="128"><Rectangle x="32" y="32" width="64" height="64"><Fill color="#808000"/></Rectangle></PartDraw>
                    <PartDraw x="0" y="0" width="128" height="128" renderMode="MASK"><Rectangle x="60" y="32" width="20" height="64"><Fill color="#ffffff"/></Rectangle></PartDraw>
                    <PartDraw x="0" y="0" width="128" height="128" blendMode="SCREEN"><Rectangle x="32" y="32" width="64" height="64"><Fill color="#800080"/></Rectangle></PartDraw>
                </Group>
            """
            val mask = render(layers)
            check(
                mask.findings.none {
                    it.severity == Severity.ERROR || it.severity == Severity.BLOCKED
                }
            ) {
                mask.findings
            }
            check(mask.image!!.getRGB(70, 60) == Color(192, 128, 128).rgb) {
                Integer.toHexString(mask.image.getRGB(70, 60))
            }
            check(mask.image.getRGB(50, 60) == Color.BLACK.rgb)
            check(screenArgb(0x80ff0000.toInt(), 0x8000ff00.toInt(), 1.0) == 0xc0aaaa00.toInt())
            check(screenArgb(0x00ffffff, 0x80446688.toInt(), 1.0) == 0x80446688.toInt())
            check(screenArgb(0xffffffff.toInt(), 0xff000000.toInt(), .5) == 0xff808080.toInt())
            val bad =
                render(
                    """<PartImage x="0" y="0" width="128" height="128"><Image resource="unknown"/></PartImage>"""
                )
            check(bad.findings.any { it.severity == Severity.BLOCKED })
            val missing =
                render(
                    """<PartDraw x="0" y="0" width="128" height="128"><Transform target="angle" value="[BATTERY_PERCENT]"/><Ellipse x="40" y="40" width="40" height="40"><Fill color="#ffffff"/></Ellipse></PartDraw>"""
                )
            check(missing.findings.any { it.severity == Severity.BLOCKED })
            val xx =
                SceneRenderer.render(
                    """<!DOCTYPE WatchFace [<!ENTITY ext SYSTEM "file:///etc/passwd">]><WatchFace width="128" height="128">&ext;</WatchFace>"""
                        .toByteArray(),
                    p,
                    fixture,
                )
            check(xx.image == null && xx.findings.any { it.severity == Severity.ERROR })
            println(
                "SceneRendererTest: PASS (affine pivot/tint composition, ambient, condition, packed ARGB, SCREEN premultiplied blend/mask scope, conflicting time data, missing asset/data, rejected XXE)"
            )
        } finally {
            p.toFile().deleteRecursively()
        }
    }
}
