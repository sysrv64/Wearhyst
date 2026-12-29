// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

/** Known failures and independently calculated clock/calendar/zone scenarios. */
object RegressionFixtureTest {
    @JvmStatic
    fun main(args: Array<String>) {
        var checks = 0
        fun pass(ok: Boolean, label: String) {
            check(ok) { label }
            checks++
        }
        val draw =
            """<PartDraw x="0" y="0" width="480" height="480"><Line startX="0" startY="0" endX="200" endY="200"><Stroke color="#ffffff" thickness="2"/></Line></PartDraw>"""
        fun face(body: String, config: String = "") =
            """<WatchFace width="480" height="480"><Metadata key="PREVIEW_TIME" value="09:49:00"/>$config<Scene>$body</Scene></WatchFace>"""
        fun verify(body: String, config: String = "", budget: Int = 1024) =
            SceneVerifier.verify(face(body, config).toByteArray(), budget)
        fun has(result: List<Finding>, code: String, level: Severity = Severity.ERROR) =
            result.any {
                it.code == code && it.severity == level
            }
        fun cond(expr: String, then: String, otherwise: String = draw) =
            """<Condition><Expressions><Expression name="test">$expr</Expression></Expressions><Compare expression="test">$then</Compare><Default>$otherwise</Default></Condition>"""
        pass(
            has(verify(cond("true", draw + draw)), "SCENE_BRANCH_CHILD_COUNT"),
            "multi-child Compare must fail",
        )
        pass(
            has(verify(cond("true", draw, "")), "SCENE_BRANCH_CHILD_COUNT"),
            "empty Default must fail",
        )
        pass(
            has(
                verify(
                    cond("true", draw)
                        .replace("</Condition>", "<Default>$draw</Default></Condition>")
                ),
                "SCENE_CONDITION_DEFAULT_ORDER",
            ),
            "duplicate default",
        )
        pass(
            has(verify("""<Compare expression="test">$draw</Compare>"""), "SCENE_CONDITION_ORPHAN"),
            "orphan Compare",
        )
        pass(
            has(verify(cond("&quot;text&quot;", draw)), "SCENE_CONDITION_TYPE"),
            "string predicate must fail typed condition",
        )
        val boolClamp =
            """<PartDraw width="480" height="480"><Transform target="alpha" value="clamp([WEATHER.IS_AVAILABLE],0,1)*255"/><Line startX="0" startY="0" endX="1" endY="1"><Stroke thickness="1" color="#FFFFFF"/></Line></PartDraw>"""
        pass(
            has(verify(draw + boolClamp), "SCENE_EVALUATION"),
            "WFF boolean numeric clamp must fail",
        )
        val fixed =
            boolClamp.replace(
                "clamp([WEATHER.IS_AVAILABLE],0,1)",
                "([WEATHER.IS_AVAILABLE] ? 1 : 0)",
            )
        pass(
            verify(draw + fixed).none { it.severity == Severity.ERROR },
            "typed bool ternary repair",
        )
        val collapsed = """<Group scaleX="0">$draw</Group>"""
        pass(has(verify(collapsed), "SCENE_EMPTY"), "zero scale must not count as visible")
        val controlConfig =
            """<UserConfigurations><ColorConfiguration id="palette" defaultValue="a"><ColorOption id="a" colors="#FFFFFF"/><ColorOption id="b" colors="#000000"/></ColorConfiguration></UserConfigurations>"""
        val onlyAlt = cond("[CONFIGURATION.palette] == &quot;b&quot;", boolClamp)
        val alt = verify(onlyAlt, controlConfig, 128)
        pass(
            alt.any { it.code == "SCENE_EVALUATION" && it.witness?.contains("palette=b") == true },
            "non-default palette failure detected",
        )
        pass(
            has(verify(draw, controlConfig, 1), "SCENE_EDITOR_COVERAGE", Severity.BLOCKED),
            "missing options must be explicit",
        )
        pass(
            has(verify(draw, budget = 1), "SCENE_MODE_COVERAGE", Severity.BLOCKED),
            "missing modes must be explicit",
        )
        val midnight =
            cond("[DAY] == 29 &amp;&amp; [MONTH] == 2 &amp;&amp; [HOUR_0_23] == 23", boolClamp)
        pass(
            verify(midnight).any {
                it.code == "SCENE_EVALUATION" && it.witness?.contains("2024-02-29") == true
            },
            "leap-day end exercised",
        )
        fun contract(scenario: String) = """<WffContract version="1">$scenario</WffContract>"""
        fun image(resource: String) = """<PartImage><Image resource="$resource"/></PartImage>"""
        val lon = cond("[HOUR_0_23] == 1", image("one"), image("other"))
        val ala = cond("[HOUR_0_23] == 5", image("five"), image("other"))
        val localized =
            face(
                """<Group name="london"><Localization timeZone="Europe/London"/>$lon</Group><Group name="almaty"><Localization timeZone="Asia/Almaty"/>$ala</Group>"""
            )
        val scenario =
            """<Scenario id="dst" mode="ACTIVE" date="2026-07-01" time="00:00:00" zone="UTC"><Resources id="lon" select="//Group[@name='london']//Image" equals="one"/><Resources id="ala" select="//Group[@name='almaty']//Image" equals="five"/></Scenario>"""
        fun c(spec: String, xml: String = localized) =
            ContractVerifier.verify(xml.toByteArray(), contract(spec).toByteArray())
        pass(
            c(scenario).none { it.severity != Severity.INFO },
            "same instant across London DST and Almaty",
        )
        pass(
            c(scenario, localized.replace("Europe/London", "UTC")).any {
                it.severity == Severity.ERROR
            },
            "zone substitution cannot falsely pass",
        )
        pass(
            c(scenario.replace(" zone=\"UTC\"", "")).any { it.severity == Severity.BLOCKED },
            "zone absent is blocked",
        )
        val wrongZone =
            scenario.replace(
                "<Resources id=\"lon\"",
                "<Set name=\"TIMEZONE_ID\" type=\"string\" value=\"Europe/London\"/><Resources id=\"lon\"",
            )
        pass(
            c(wrongZone).any { it.code == "CONTRACT_SCENARIO" && it.severity == Severity.ERROR },
            "contradictory scenario zone rejected",
        )
        val inconsistent =
            """<Scenario id="contradict" mode="ACTIVE" time="03:04:05.500"><Set name="SECOND_MILLISECOND" type="number" value="0"/><Value expression="[SECOND_MILLISECOND]" equals="0"/></Scenario>"""
        pass(
            c(inconsistent, face(draw)).any {
                it.code == "CONTRACT_SCENARIO" && it.severity == Severity.ERROR
            },
            "can't override time",
        )
        val calendar =
            """<Scenario id="leap" mode="AMBIENT" time="23:59:59.999" date="2024-02-29"><Value expression="[DAYS_IN_MONTH]" equals="29"/><Value expression="[DAY_OF_WEEK]" equals="5"/><Value expression="[SECOND_MILLISECOND]" equals="59.999"/></Scenario>"""
        pass(
            c(calendar, face(draw)).none { it.severity != Severity.INFO },
            "calendar and subsecond coherent",
        )
        val changed = calendar.replace("2024-02-29", "2023-02-28")
        pass(
            c(changed, face(draw)).any { it.severity == Severity.ERROR },
            "nonleap cannot satisfy leap",
        )
        val palette =
            """<Scenario id="palette" mode="ACTIVE" time="12:34:56"><Set name="CONFIGURATION.palette" type="string" value="b"/><Attribute select="//PartDraw" target="tintColor" equals="#000000"/></Scenario>"""
        val colorXml =
            face(
                draw.replace("<PartDraw ", "<PartDraw tintColor=\"[CONFIGURATION.palette.0]\" "),
                controlConfig,
            )
        pass(
            c(palette, colorXml).none { it.severity != Severity.INFO },
            "palette color follows actual selected option",
        )
        pass(
            c(palette.replace("value=\"b\"", "value=\"a\""), colorXml).any {
                it.severity == Severity.ERROR
            },
            "wrong palette fails exact color",
        )
        println("RegressionFixtureTest: $checks independent checks passed")
    }
}
