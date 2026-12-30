// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.awt.Color
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

/** Presets are references to authored settings and scene slots, not extra declarations. */
object FlavorSupportTest {
    private const val face =
        """
<WatchFace width="100" height="100">
  <UserConfigurations>
    <ColorConfiguration id="palette" defaultValue="red" displayName="Palette">
      <ColorOption id="red" colors="#FF0000"/>
      <ColorOption id="blue" colors="#00FFFF"/>
    </ColorConfiguration>
    <BooleanConfiguration id="show" defaultValue="TRUE" displayName="Show"/>
    <Flavors defaultValue="bluePreset">
      <Flavor id="bluePreset" displayName="Blue preset">
        <Configuration id="palette" optionId="blue"/>
        <Configuration id="show" optionId="FALSE"/>
        <ComplicationSlot slotId="1"><DefaultProviderPolicy defaultSystemProvider="EMPTY" defaultSystemProviderType="EMPTY"/></ComplicationSlot>
      </Flavor>
      <Flavor id="redPreset" displayName="Red preset">
        <Configuration id="palette" optionId="red"/>
        <ComplicationSlot slotId="1"><DefaultProviderPolicy defaultSystemProvider="DATE" defaultSystemProviderType="SHORT_TEXT"/></ComplicationSlot>
      </Flavor>
    </Flavors>
  </UserConfigurations>
  <Scene backgroundColor="#000000">
    <PartDraw x="0" y="0" width="100" height="100">
      <Variant mode="AMBIENT" target="alpha" value="255"/>
      <Rectangle x="20" y="20" width="60" height="60"><Fill color="[CONFIGURATION.palette.0]"/></Rectangle>
    </PartDraw>
    <ComplicationSlot slotId="1" x="10" y="40" width="20" height="20" supportedTypes="SHORT_TEXT">
      <BoundingBox x="0" y="0" width="20" height="20"/>
      <DefaultProviderPolicy defaultSystemProvider="DATE" defaultSystemProviderType="SHORT_TEXT"/>
      <Complication type="SHORT_TEXT">
        <PartDraw x="0" y="0" width="20" height="20">
          <Rectangle x="0" y="0" width="20" height="20"><Fill color="#00ff00"/></Rectangle>
        </PartDraw>
      </Complication>
    </ComplicationSlot>
  </Scene>
</WatchFace>
"""
    private const val info =
        """<WatchFaceInfo><Preview value="@drawable/preview"/><MultipleInstancesAllowed value="true"/><FlavorsSupported value="true"/></WatchFaceInfo>"""
    private const val manifest =
        """<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="studio.test"><uses-feature android:name="android.hardware.type.watch" android:required="true"/><application android:hasCode="false"><property android:name="com.google.wear.watchface.format.version" android:value="2"/></application></manifest>"""

    @JvmStatic
    fun main(args: Array<String>) {
        val root = Files.createTempDirectory("verity-flavors-").toRealPath()
        try {
            val raw = Files.createDirectories(root.resolve("res/raw"))
            val infoPath =
                Files.createDirectories(root.resolve("res/xml")).resolve("watch_face_info.xml")
            val draw = Files.createDirectories(root.resolve("res/drawable-nodpi"))
            val xml = raw.resolve("watchface.xml")
            Files.writeString(root.resolve("AndroidManifest.xml"), manifest)
            Files.writeString(infoPath, info)
            Files.writeString(xml, face)
            ImageIO.write(
                BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB),
                "png",
                draw.resolve("preview.png").toFile(),
            )
            fun scene(text: String = face, budget: Int = 1024) =
                SceneVerifier.verify(text.toByteArray(), budget)
            fun render(
                text: String = face,
                fixture: RenderFixture = RenderFixture(width = 100, height = 100),
            ) = SceneRenderer.render(text.toByteArray(), root.resolve("res"), fixture)
            fun pack(text: String = face, metadata: String = info): List<Finding> {
                Files.writeString(xml, text)
                Files.writeString(infoPath, metadata)
                return PackageVerifier.verify(root)
            }
            val normal = scene()
            check(normal.none { it.severity == Severity.ERROR }) { normal }
            check(pack().none { it.severity == Severity.ERROR }) { pack() }
            check(scene(budget = 1).any { it.code == "SCENE_FLAVOR_COVERAGE" })
            val def = render()
            check(def.findings.none { it.severity != Severity.INFO }) { def.findings }
            check(def.image!!.getRGB(50, 50) == Color.CYAN.rgb)
            // Default Flavor overrides scene-level SHORT_TEXT with EMPTY. No spurious slot.
            check(def.image.getRGB(15, 50) == Color.BLACK.rgb)
            val red =
                render(fixture = RenderFixture(width = 100, height = 100, flavor = "redPreset"))
            check(red.image!!.getRGB(50, 50) == Color.RED.rgb)
            check(red.image.getRGB(15, 50) == Color.GREEN.rgb)
            check(
                red.findings.any {
                    it.code == "RENDER_COMPLICATION_PROVIDER" && it.severity == Severity.BLOCKED
                }
            )
            val supplied =
                render(
                    fixture =
                        RenderFixture(
                            width = 100,
                            height = 100,
                            flavor = "redPreset",
                            data = mapOf("slot.1.type" to Value.Str("SHORT_TEXT")),
                        )
                )
            check(supplied.findings.none { it.severity != Severity.INFO }) { supplied.findings }
            check(
                render(
                        fixture =
                            RenderFixture(
                                width = 100,
                                height = 100,
                                config = mapOf("palette" to "red"),
                            )
                    )
                    .image!!
                    .getRGB(50, 50) == Color.RED.rgb
            )
            check(
                render(fixture = RenderFixture(width = 100, height = 100, flavor = "missing"))
                    .findings
                    .any { it.severity == Severity.ERROR }
            )
            val contract =
                """
<WffContract version="1"><Scenario id="default" mode="ACTIVE" time="12:00:00">
<Value expression="[CONFIGURATION.palette.0]" equals="#00FFFF"/>
<Value expression="[CONFIGURATION.show]" equals="FALSE"/>
</Scenario></WffContract>"""
            val semantic = ContractVerifier.verify(face.toByteArray(), contract.toByteArray())
            check(
                semantic.none { it.severity == Severity.ERROR || it.severity == Severity.BLOCKED }
            ) {
                semantic
            }

            val invalid =
                listOf(
                    face.replace("defaultValue=\"bluePreset\"", "defaultValue=\"missing\""),
                    face.replace("id=\"redPreset\"", "id=\"bluePreset\""),
                    face.replace("optionId=\"blue\"", "optionId=\"missing\""),
                    face.replace("optionId=\"FALSE\"", "optionId=\"INVALID\""),
                    face.replace(
                        "id=\"palette\" optionId=\"blue\"",
                        "id=\"unknown\" optionId=\"blue\"",
                    ),
                    face.replace(
                        "<Configuration id=\"show\" optionId=\"FALSE\"/>",
                        "<Configuration id=\"palette\" optionId=\"red\"/>",
                    ),
                    face.replace(
                        "<ComplicationSlot slotId=\"1\"><DefaultProviderPolicy",
                        "<ComplicationSlot slotId=\"42\"><DefaultProviderPolicy",
                    ),
                    face.replace(
                        "defaultSystemProviderType=\"EMPTY\"/></ComplicationSlot>",
                        "defaultSystemProviderType=\"LONG_TEXT\"/></ComplicationSlot>",
                    ),
                    face.replace("<Configuration id=\"palette\" optionId=\"red\"/>", ""),
                )
            for (bad in invalid) {
                check(
                    scene(bad).any { it.code == "SCENE_FLAVORS" && it.severity == Severity.ERROR }
                )
                check(
                    pack(bad).any { it.code == "FLAVOR_REFERENCE" && it.severity == Severity.ERROR }
                )
                check(render(bad).findings.any { it.severity == Severity.ERROR })
            }
            check(
                pack(metadata = info.replace("<FlavorsSupported value=\"true\"/>", "")).any {
                    it.code == "FLAVOR_INFO"
                }
            )
            check(
                pack(metadata = info.replace("<MultipleInstancesAllowed value=\"true\"/>", ""))
                    .any { it.code == "FLAVOR_INFO" }
            )
            // Actual CLI path and metadata bind the selected flavor and effective options.
            check(pack().none { it.severity == Severity.ERROR })
            fun cli(name: String, extra: String): Pair<List<Finding>, String> {
                val case = root.resolve("$name.case")
                val out = root.resolve("$name.png")
                val meta = root.resolve("$name.meta")
                Files.writeString(
                    case,
                    """
face=test
instant=2026-12-28T10:08:32Z
zone=UTC
mode=ACTIVE
surface=LIVE
target_wff=2
viewport=100x100
$extra
"""
                        .trimIndent(),
                )
                val findings = RenderCli.render(root, case, out, meta)
                return findings to Files.readString(meta)
            }
            val (defaultFindings, defaultMeta) = cli("default", "")
            check(defaultFindings.none { it.severity != Severity.INFO }) { defaultFindings }
            check(
                "param.flavor=bluePreset" in defaultMeta && "param.cfg.palette=blue" in defaultMeta
            )
            val (redFindings, redMeta) =
                cli("red", "flavor=redPreset\ndata.slot.1.type=s:SHORT_TEXT")
            check(redFindings.none { it.severity != Severity.INFO }) { redFindings }
            check("param.flavor=redPreset" in redMeta && "param.cfg.palette=red" in redMeta)
            println(
                "Flavor support passed: structural, package, fixture, semantic, CLI, 9 invalid presets"
            )
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
