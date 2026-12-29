// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.nio.file.Files
import java.nio.file.Path

object ContractVerifierTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val face =
            """<WatchFace width="480" height="480"><Metadata key="PREVIEW_TIME" value="09:49:00"/><Scene>
<PartDraw><Line startX="0"><Transform target="startX" value="[HOUR_0_23]"/><Reference name="hour" source="startX" defaultValue="0"/></Line></PartDraw>
<Group name="cream"/>
<Condition><Expressions><Expression name="route">[REFERENCE.hour] &lt; 12</Expression></Expressions><Compare expression="route"><Group name="route"><PartImage><Image resource="hand"/></PartImage></Group></Compare><Default><Group name="ready"><PartText><Text><Font>READY</Font></Text></PartText></Group></Default></Condition>
<Group name="aod" alpha="0"><Variant mode="AMBIENT" target="alpha" value="255"/><PartImage><Image resource="deadline"/></PartImage></Group>
</Scene></WatchFace>"""
        val contract =
            """<WffContract version="1">
<Scenario id="ready-live" mode="ACTIVE" time="20:11:00">
<Visible select="//Group[@name='cream']" count="1"/>
<Visible select="//Group[@name='route']//Image" count="0"/>
<TextValue select="//Group[@name='ready']//Font" equals="READY"/>
<Reference name="hour" equals="20"/>
<Visible select="//Group[@name='aod']" count="0"/>
</Scenario>
<Scenario id="preview" mode="PREVIEW" time="metadata">
<Visible select="//Group[@name='cream']" count="1"/>
<Resources select="//Group[@name='route']//Image" equals="hand"/>
<Visible select="//Group[@name='ready']" count="0"/>
</Scenario>
<Scenario id="aod" mode="AMBIENT" time="20:11:00">
<Resources select="//Group[@name='aod']//Image" equals="deadline"/>
</Scenario>
</WffContract>"""
        fun verify(xml: String = face, spec: String = contract) =
            ContractVerifier.verify(xml.toByteArray(), spec.toByteArray())
        fun errors(f: List<Finding>) = f.filter { it.severity == Severity.ERROR }
        fun blocked(f: List<Finding>) = f.filter { it.severity == Severity.BLOCKED }
        check(verify().none { it.severity in setOf(Severity.ERROR, Severity.BLOCKED) }) {
            verify().toString()
        }
        check(errors(verify(face.replace("READY", ""))).any { it.location.contains("ready-live") })
        check(
            errors(verify(face.replace("<Image resource=\"hand\"/>", ""))).any {
                it.location.contains("preview")
            }
        )
        check(
            errors(
                    verify(
                        face.replace(
                            "name=\"route\"><PartImage>",
                            "name=\"route\" alpha=\"0\"><PartImage>",
                        )
                    )
                )
                .any { it.location.contains("preview") }
        )
        check(
            errors(verify(face.replace("09:49:00", "20:00:00"))).any {
                it.location.contains("preview")
            }
        )
        check(blocked(verify(face.replace("[HOUR_0_23]", "[UNKNOWN_SOURCE]"))).isNotEmpty())
        check(
            blocked(
                    verify(
                        spec =
                            contract.replace(
                                "<Reference name=\"hour\" equals=\"20\"/>",
                                "<DeviceRender reason=\"OEM text rasterization\"/>",
                            )
                    )
                )
                .isNotEmpty()
        )
        check(
            errors(
                    verify(
                        spec = contract.replace("//Group[@name='aod']", "//Group[@name='missing']")
                    )
                )
                .isNotEmpty()
        )
        check(
            errors(verify("<!DOCTYPE x [<!ENTITY s SYSTEM 'file:///etc/passwd'>]>$face"))
                .isNotEmpty()
        )
        println("9 synthetic semantic contracts and negative controls passed")
        if (args.size == 2) {
            val xml = Files.readString(Path.of(args[0]))
            val spec = Files.readString(Path.of(args[1]))
            fun checkActual(text: String) = verify(text, spec)
            val result = checkActual(xml)
            check(result.none { it.severity in setOf(Severity.ERROR, Severity.BLOCKED) }) {
                result.toString()
            }
            check(
                errors(
                        checkActual(
                            xml.replace("\"READY\"", "\"BLANK\"")
                                .replace("&quot;READY&quot;", "&quot;BLANK&quot;")
                        )
                    )
                    .any { it.location.contains("ready-label") }
            )
            check(
                errors(
                        checkActual(
                            xml.replace(
                                Regex(
                                    "<TimeText\\b[^>]*>.*?</TimeText>",
                                    RegexOption.DOT_MATCHES_ALL,
                                ),
                                "",
                            )
                        )
                    )
                    .any { it.location.contains("current-clock") }
            ) // valid XML missing clock
            val removeRoute =
                xml.replace(
                    "name=\"Branch_scheduled_needle\"",
                    "name=\"Branch_scheduled_needle\" alpha=\"0\"",
                )
            check(
                errors(checkActual(removeRoute)).any {
                    it.location.contains("route-hand") || it.location.contains("second-hand")
                }
            )
            println("Actual Turnpoint contract and three negative controls passed")
        }
    }
}
