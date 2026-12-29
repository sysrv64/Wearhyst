// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

/** Real renderer CLI boundary, authenticated source identity and visual evidence safety. */
object RenderCliTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val root = Files.createTempDirectory("verity-render-cli-test-").toRealPath()
        try {
            val face = root.resolve("face")
            val raw = face.resolve("res/raw")
            Files.createDirectories(raw)
            val manifest =
                """<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="test.verity.face"><application android:hasCode="false"><property android:name="com.google.wear.watchface.format.version" android:value="4"/></application></manifest>"""
            Files.writeString(face.resolve("AndroidManifest.xml"), manifest)
            val xml =
                """<WatchFace width="96" height="96"><Scene backgroundColor="#000000">
                <PartDraw x="0" y="0" width="96" height="96">
                  <Ellipse x="43" y="43" width="10" height="10"><Fill color="#ffffff"/></Ellipse>
                </PartDraw>
                <PartDraw x="0" y="0" width="96" height="96">
                  <Transform target="angle" value="[MINUTE]*6"/>
                  <Variant mode="AMBIENT" target="alpha" value="0"/>
                  <Line startX="48" startY="48" endX="48" endY="10"><Stroke color="#ffffff" thickness="5"/></Line>
                </PartDraw>
                </Scene></WatchFace>"""
            val source = raw.resolve("watchface.xml")
            Files.writeString(source, xml)
            val facts =
                """
                face=control
                instant=2026-12-28T16:33:00Z
                zone=UTC
                mode=ACTIVE
                surface=LIVE
                target_wff=4
                viewport=96x96
                data.IS_24_HOUR_MODE=b:true
                """
                    .trimIndent()
            var count = 0
            fun test(label: String, fn: () -> Unit) {
                fn()
                count++
                println("PASS $label")
            }
            fun case(name: String, content: String = facts): Path =
                root.resolve("$name.case").also { Files.writeString(it, content) }
            fun render(name: String, c: Path): List<Finding> =
                RenderCli.render(
                    face,
                    c,
                    root.resolve("$name.png"),
                    root.resolve("$name.meta"),
                    root.resolve("$name.trace"),
                )
            fun failure(fn: () -> Unit) {
                check(runCatching(fn).isFailure)
            }
            val c = case("regular")
            test("actual render source and exact case facts") {
                val findings = render("base", c)
                check(findings.none { it.severity != Severity.INFO }) { findings.joinToString() }
                val file = root.resolve("base.png")
                check(ImageIO.read(file.toFile()).width == 96)
                val meta = Files.readString(root.resolve("base.meta"))
                check(
                    "evidence=HOST_RENDER" in meta &&
                        "origin=Verity-0.3\n" in meta &&
                        "param.data.IS_24_HOUR_MODE=b:true" in meta
                )
                check(Regex("build=[a-f0-9]{64}").containsMatchIn(meta))
                check(Files.readString(root.resolve("base.trace")).contains("PartDraw"))
            }
            test("render deterministic pixels and source binding") {
                check(render("repeat", c).none { it.severity != Severity.INFO })
                check(Files.mismatch(root.resolve("base.png"), root.resolve("repeat.png")) == -1L)
                check(Files.mismatch(root.resolve("base.meta"), root.resolve("repeat.meta")) == -1L)
            }
            test("cannot overwrite frame or report siblings") { failure { render("base", c) } }
            test("case invalid format and duplicate keys") {
                failure { render("dup", case("dup", "$facts\nzone=UTC")) }
                failure {
                    render("bad", case("bad", facts.replace("target_wff=4", "target_wff=3")))
                }
                failure { render("badtype", case("badtype", facts.replace("b:true", "truth"))) }
            }
            test("unknown configuration cannot create mislabeled golden") {
                failure { render("unknown", case("unknown", "$facts\ncfg.nonexistent=foo")) }
            }
            test("native preview surface explicitly incomplete") {
                val findings =
                    render(
                        "picker",
                        case("picker", facts.replace("surface=LIVE", "surface=PICKER_PREVIEW")),
                    )
                check(findings.any { it.code == "RENDER_SURFACE_UNMODELLED" })
                check("origin=Verity-0.3-PARTIAL" in Files.readString(root.resolve("picker.meta")))
                check(
                    VisualVerifier.inspect(root.resolve("picker.png"), root.resolve("picker.meta"))
                        .findings
                        .any { it.code == "VISUAL_PARTIAL_HOST" }
                )
            }
            test("capture vs host requires explicit direction and equal facts") {
                val cap = root.resolve("capture.png")
                Files.copy(root.resolve("base.png"), cap)
                val capMeta = root.resolve("capture.meta")
                val input =
                    Files.readString(root.resolve("base.meta"))
                        .replace("evidence=HOST_RENDER", "evidence=DEVICE_SCREENSHOT")
                        .replace("origin=Verity-0.3", "origin=synthetic-capture-test")
                Files.writeString(capMeta, input)
                val base = root.resolve("base.png")
                val bm = root.resolve("base.meta")
                check(
                    VisualVerifier.compare(base, cap, bm, capMeta).findings.any {
                        it.code == "VISUAL_SCENARIO_MISMATCH"
                    }
                )
                val comparison =
                    VisualVerifier.compare(base, cap, bm, capMeta, allowHostDevice = true)
                check(
                    comparison.metrics?.mae == 0.0 &&
                        comparison.findings.any { it.code == "VISUAL_HOST_DEVICE_COMPARISON" }
                )
                check(
                    VisualVerifier.compare(cap, base, capMeta, bm, allowHostDevice = true)
                        .findings
                        .any { it.code == "VISUAL_SCENARIO_MISMATCH" }
                )
                Files.writeString(capMeta, input.replace("16:33:00Z", "16:34:00Z"))
                check(
                    VisualVerifier.compare(base, cap, bm, capMeta, allowHostDevice = true)
                        .metrics == null
                )
            }
            test("explicit live vs picker parity, exact device build and facts") {
                val a = root.resolve("live.meta")
                val b = root.resolve("native-picker.meta")
                val native =
                    Files.readString(root.resolve("base.meta"))
                        .replace("evidence=HOST_RENDER", "evidence=DEVICE_SCREENSHOT")
                        .replace("origin=Verity-0.3", "origin=synthetic-device-fixture")
                Files.writeString(a, native)
                Files.writeString(b, native.replace("surface=LIVE", "surface=PICKER_PREVIEW"))
                val x = root.resolve("base.png")
                val y = root.resolve("repeat.png")
                check(VisualVerifier.compare(x, y, a, b).metrics == null)
                val r = VisualVerifier.compare(x, y, a, b, allowSurfaceParity = true)
                check(
                    r.metrics?.mae == 0.0 && r.findings.any { it.code == "VISUAL_SURFACE_PARITY" }
                )
                Files.writeString(
                    b,
                    native
                        .replace("surface=LIVE", "surface=PICKER_PREVIEW")
                        .replace("16:33:00Z", "16:34:00Z"),
                )
                check(VisualVerifier.compare(x, y, a, b, allowSurfaceParity = true).metrics == null)
                Files.writeString(
                    b,
                    native
                        .replace("surface=LIVE", "surface=PICKER_PREVIEW")
                        .replace("evidence=DEVICE_SCREENSHOT", "evidence=HOST_RENDER"),
                )
                check(
                    VisualVerifier.compare(x, y, a, b, allowSurfaceParity = true).findings.any {
                        it.code == "VISUAL_SURFACE_PARITY_INPUT"
                    }
                )
            }
            test("partial frame is never accepted as reference") {
                val partial = root.resolve("partial.meta")
                Files.writeString(
                    partial,
                    Files.readString(root.resolve("base.meta"))
                        .replace("origin=Verity-0.3", "origin=Verity-0.3-PARTIAL"),
                )
                val r =
                    VisualVerifier.compare(
                        root.resolve("base.png"),
                        root.resolve("repeat.png"),
                        partial,
                        root.resolve("repeat.meta"),
                    )
                check(r.metrics == null && r.findings.any { it.code == "VISUAL_PARTIAL_HOST" })
            }
            test("resource digest changes on genuine source mutation") {
                Files.writeString(source, xml.replace("[MINUTE]*6", "[MINUTE]*6+45"))
                check(render("mutated", c).none { it.severity != Severity.INFO })
                val r =
                    VisualVerifier.compare(
                        root.resolve("base.png"),
                        root.resolve("mutated.png"),
                        root.resolve("base.meta"),
                        root.resolve("mutated.meta"),
                    )
                check(
                    r.findings.any {
                        it.severity == Severity.ERROR && it.code.startsWith("VISUAL_")
                    }
                )
                check(
                    Files.readString(root.resolve("base.meta")) !=
                        Files.readString(root.resolve("mutated.meta"))
                )
                Files.writeString(source, xml)
            }
            test("symlink resources fail closed") {
                val alias = face.resolve("res/raw/alias")
                Files.createSymbolicLink(alias, source)
                failure { render("symlink", c) }
                Files.delete(alias)
            }
            test("invalid or executable manifest rejected") {
                Files.writeString(
                    face.resolve("AndroidManifest.xml"),
                    manifest.replace("hasCode=\"false\"", "hasCode=\"true\""),
                )
                failure { render("code", c) }
                Files.writeString(face.resolve("AndroidManifest.xml"), manifest)
            }
            println("RenderCliTest $count/$count")
        } finally {
            Files.walk(root).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
            }
        }
    }
}
