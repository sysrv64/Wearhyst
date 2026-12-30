// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

/** Dependency-free tests, callable from the project's host verifier test harness. */
object SceneVerifierTest {
    @JvmStatic
    fun main(args: Array<String>) {
        run()
        println("SceneVerifier tests passed")
    }

    fun run() {
        fun run(body: String, budget: Int = 1024) =
            SceneVerifier.verify(
                """<WatchFace width="480" height="480"><Metadata key="PREVIEW_TIME" value="09:49:00"/><Scene>$body</Scene></WatchFace>"""
                    .toByteArray(),
                budget,
            )
        fun has(f: List<Finding>, code: String) = f.any { it.code == code }
        val draw =
            """<PartDraw x="0" y="0" width="480" height="480"><Line startX="0" startY="0" endX="200" endY="200"><Stroke color="#ffffff" thickness="2"/></Line></PartDraw>"""
        val valid = run(draw)
        check(valid.none { it.severity == Severity.ERROR || it.severity == Severity.BLOCKED })
        check(has(valid, "SCENE_COVERAGE"))
        check(
            has(
                run(
                    """<Condition><Expressions><Expression name="show">true</Expression></Expressions><Compare expression="show">$draw$draw</Compare></Condition>"""
                ),
                "SCENE_BRANCH_CHILD_COUNT",
            )
        )
        val ellipse =
            """<PartDraw x="0" y="0" width="480" height="480"><Ellipse x="0" y="0" width="10" height="10"><Fill color="#ffffff"/></Ellipse></PartDraw>"""
        check(!has(run(ellipse), "SCENE_DRAW_STYLE_CARDINALITY"))
        val invalidStyle =
            ellipse.replace("</Ellipse>", "<Stroke color=\"#ffffff\" thickness=\"1\"/></Ellipse>")
        val hiddenStyle =
            run(
                """$draw<Condition><Expressions><Expression name="never">false</Expression></Expressions><Compare expression="never">$invalidStyle</Compare></Condition>"""
            )
        check(
            hiddenStyle.any {
                it.code == "SCENE_DRAW_STYLE_CARDINALITY" && it.severity == Severity.ERROR
            }
        )
        for (shape in listOf("Rectangle", "RoundRectangle")) {
            check(
                run(invalidStyle.replace("Ellipse", shape)).any {
                    it.code == "SCENE_DRAW_STYLE_CARDINALITY" && it.severity == Severity.ERROR
                }
            )
        }
        val division =
            run(
                draw.replace(
                    "<Stroke",
                    """<Transform target="endX" value="1/([HOUR_0_23]-9)"/><Stroke""",
                )
            )
        check(has(division, "SCENE_EVALUATION"))
        check(
            division.first { it.code == "SCENE_EVALUATION" }.witness?.contains("09:49:00") == true
        )
        val unknown = run(draw.replace("endX=\"200\"", "endX=\"[NOT_A_WFF_SOURCE]\""))
        check(
            unknown.any { it.severity == Severity.BLOCKED && it.code == "SCENE_SOURCE_UNMODELLED" }
        )
        val unknownHidden =
            run(
                """$draw<Condition><Expressions><Expression name="never">false</Expression></Expressions><Compare expression="never">${draw.replace("endX=\"200\"","endX=\"[NOT_A_WFF_SOURCE]\"")}</Compare></Condition>"""
            )
        check(has(unknownHidden, "SCENE_SOURCE_UNMODELLED"))
        val noAmbient =
            run(
                """<Group x="0" y="0" width="480" height="480"><Variant mode="AMBIENT" target="alpha" value="0"/>$draw</Group>"""
            )
        check(
            noAmbient.any {
                it.code == "SCENE_EMPTY" && it.witness?.contains("mode=AMBIENT") == true
            }
        )
        val badTemplate =
            run(
                """$draw<PartText x="0" y="0" width="100" height="30"><Text><Font family="SYNC_TO_DEVICE" size="18"><Template>%02d:%02d<Parameter expression="[MINUTE]"/></Template></Font></Text></PartText>"""
            )
        check(has(badTemplate, "SCENE_TEMPLATE_ARITY"))
        val negative = run(draw.replace("width=\"480\"", "width=\"-1\""))
        check(has(negative, "SCENE_GEOMETRY_RANGE"))
        val reference =
            run(
                """<Group x="0" y="0" width="480" height="480"><Variant mode="AMBIENT" target="alpha" value="0"/><PartDraw x="0" y="0" width="480" height="480"><Line startX="10" startY="0" endX="200" endY="200"><Transform target="startX" value="10"/><Reference name="r" source="startX" defaultValue="2"/><Stroke color="#ffffff" thickness="2"/></Line></PartDraw></Group>$draw<PartDraw x="0" y="0" width="480" height="480"><Transform target="x" value="1/([REFERENCE.r]-2)"/></PartDraw>"""
            )
        check(
            reference.any {
                it.code == "SCENE_EVALUATION" && it.witness?.contains("mode=AMBIENT") == true
            }
        )
        check(!has(reference, "SCENE_SOURCE_UNAVAILABLE"))
        val dead =
            run(
                """$draw<Condition><Expressions><Expression name="never">false</Expression></Expressions><Compare expression="never">$draw</Compare></Condition>"""
            )
        check(has(dead, "SCENE_BRANCH_UNCOVERED"))
        val budget = run(draw, 1)
        check(has(budget, "SCENE_COVERAGE_BUDGET"))
        val xxe =
            """<!DOCTYPE WatchFace [<!ENTITY x SYSTEM "file:///etc/passwd">]><WatchFace width="480" height="480"><Scene>&x;</Scene></WatchFace>"""
        check(has(SceneVerifier.verify(xxe.toByteArray()), "SCENE_XML"))
        check(valid == run(draw)) // deterministic stable findings and witness order
        val brokenScope = run(draw.replace("endX=\"200\"", "endX=\"[REFERENCE.nonexistent]\""))
        check(has(brokenScope, "SCENE_REFERENCE_MISSING"))
        fun hand(timing: String) =
            """
<AnalogClock x="0" y="0" width="480" height="480">
<SecondHand x="236" y="0" width="8" height="240" resource="hand">
$timing
</SecondHand>
</AnalogClock>"""
                .trimIndent()
        for (timing in
            listOf(
                """<Sweep frequency="15"/>""",
                """<Sweep frequency="SYNC_TO_DEVICE"/>""",
                """<Tick duration="0.2" strength="0.5"/>""",
            )) {
            val native = run(hand(timing))
            check(native.none { it.severity == Severity.ERROR }) { native }
            check(
                native.any {
                    it.severity == Severity.BLOCKED && it.code == "SCENE_NATIVE_HAND_TIMING"
                }
            )
            check(!has(native, "SCENE_TAG_UNMODELLED"))
        }
        for (timing in
            listOf(
                """<Sweep frequency="60"/>""",
                """<Tick duration="0" strength="0.5"/>""",
                """<Tick duration="0.2" strength="2"/>""",
                """<Sweep frequency="15"/><Tick duration="0.2" strength="0.5"/>""",
            )) {
            check(
                run(hand(timing)).any {
                    it.severity == Severity.ERROR && it.code == "SCENE_HAND_TIMING"
                }
            )
        }
        check(
            run(draw + """<Sweep frequency="15"/>""").any {
                it.severity == Severity.ERROR && it.code == "SCENE_HAND_TIMING"
            }
        )
    }
}
