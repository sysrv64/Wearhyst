// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.awa

import java.security.MessageDigest
import org.xml.sax.Attributes

/**
 * Optional fractional-second motion only for audited active-only geometry. WFF's native
 * SECOND_MILLISECOND data source is a float in 0..59.999 seconds; the OS owns its rendering rate.
 * This is not a request for fixed frame rate.
 */
object SmoothMotion {
    internal data class Key(val parent: String, val target: String, val expression: String)

    internal data class Rule(
        val key: Key,
        val occurrences: Int,
        val interpolate: Boolean,
        val parentName: String? = null,
    )

    internal data class FacePlan(
        val groups: Set<String>,
        val rules: List<Rule>,
        val untouchedSecondsSha256: String? = null,
    )

    // These strings are exact keys for the authored WFF expressions. Compose repeated
    // geometry here rather than duplicating a 690-character literal for each axis.
    private const val SLING_PROGRESS =
        "((72 + ([REFERENCE.span] - 134) * [SECOND] / 60.0) / clamp([REFERENCE.span],1,480))"
    private const val SLING_ALONG =
        "(0.96 * $SLING_PROGRESS + 0.12 * pow($SLING_PROGRESS,2) - 0.08 * pow($SLING_PROGRESS,3))"
    private const val SLING_BEND =
        "(3 * $SLING_PROGRESS * (1 - $SLING_PROGRESS) * (1 - 2 * $SLING_PROGRESS))"

    private fun slingExpression(
        hour: String,
        axis: String,
        perpendicularAxis: String,
        bendSign: String,
        radius: String,
    ): String =
        "([REFERENCE.$hour] + [REFERENCE.$axis] * $SLING_ALONG " +
            "$bendSign [REFERENCE.$perpendicularAxis] * [REFERENCE.bend] * $SLING_BEND) - $radius"

    private val plans =
        mapOf(
            "escapement" to
                FacePlan(
                    setOf("Active_sage", "Active_steel", "Active_mono"),
                    listOf(
                        Rule(Key("Arc", "endAngle", """-90+3*([MINUTE]+[SECOND]/60.0)"""), 1, true),
                        // Rev12 hybrid accent splits the original Fill/Stroke ellipse into
                        // two coincident native shapes; interpolate both together.
                        Rule(Key("Ellipse", "x", """(161+158*[SECOND]/60.0)-4.4"""), 2, true),
                        Rule(
                            Key(
                                "Line",
                                "startX",
                                """240+11*sin(rad(-90+3*([MINUTE]+[SECOND]/60.0)))""",
                            ),
                            1,
                            true,
                        ),
                        Rule(
                            Key(
                                "Line",
                                "startY",
                                """253-11*cos(rad(-90+3*([MINUTE]+[SECOND]/60.0)))""",
                            ),
                            1,
                            true,
                        ),
                        Rule(
                            Key(
                                "Line",
                                "endX",
                                """240+80*sin(rad(-90+3*([MINUTE]+[SECOND]/60.0)))""",
                            ),
                            1,
                            true,
                        ),
                        Rule(
                            Key(
                                "Line",
                                "endY",
                                """253-80*cos(rad(-90+3*([MINUTE]+[SECOND]/60.0)))""",
                            ),
                            1,
                            true,
                        ),
                        Rule(
                            Key(
                                "Line",
                                "startX",
                                """240+169.5*sin(rad(-90+3*([MINUTE]+[SECOND]/60.0)))""",
                            ),
                            1,
                            true,
                        ),
                        Rule(
                            Key(
                                "Line",
                                "startY",
                                """253-169.5*cos(rad(-90+3*([MINUTE]+[SECOND]/60.0)))""",
                            ),
                            1,
                            true,
                        ),
                        Rule(
                            Key(
                                "Line",
                                "endX",
                                """240+179*sin(rad(-90+3*([MINUTE]+[SECOND]/60.0)))""",
                            ),
                            1,
                            true,
                        ),
                        Rule(
                            Key(
                                "Line",
                                "endY",
                                """253-179*cos(rad(-90+3*([MINUTE]+[SECOND]/60.0)))""",
                            ),
                            1,
                            true,
                        ),
                        Rule(
                            Key(
                                "Ellipse",
                                "x",
                                """(240+124*sin(rad(-90+3*([MINUTE]+[SECOND]/60.0))))-44""",
                            ),
                            1,
                            true,
                        ),
                        Rule(
                            Key(
                                "Ellipse",
                                "y",
                                """(253-124*cos(rad(-90+3*([MINUTE]+[SECOND]/60.0))))-44""",
                            ),
                            1,
                            true,
                        ),
                        Rule(
                            Key(
                                "Ellipse",
                                "x",
                                """(240+124*sin(rad(-90+3*([MINUTE]+[SECOND]/60.0))))-42""",
                            ),
                            1,
                            true,
                        ),
                        Rule(
                            Key(
                                "Ellipse",
                                "y",
                                """(253-124*cos(rad(-90+3*([MINUTE]+[SECOND]/60.0))))-42""",
                            ),
                            1,
                            true,
                        ),
                        Rule(
                            Key(
                                "PartImage",
                                "x",
                                """(240+124*sin(rad(-90+3*([MINUTE]+[SECOND]/60.0))))-42""",
                            ),
                            24,
                            true,
                        ),
                        Rule(
                            Key(
                                "PartImage",
                                "y",
                                """(253-124*cos(rad(-90+3*([MINUTE]+[SECOND]/60.0))))-42""",
                            ),
                            24,
                            true,
                        ),
                    ),
                ),
            // Flux's bead accumulation and minute rollover deliberately remain stepped.
            // The native leading marker alone follows continuous clock time. Bind the
            // remaining SECOND transforms by digest rather than rewriting 181 of them.
            "flux" to
                FacePlan(
                    setOf("Oil foreground"),
                    listOf(
                        Rule(
                            Key("Group", "angle", "[SECOND] * 6"),
                            1,
                            true,
                            parentName = "Leading second",
                        )
                    ),
                    untouchedSecondsSha256 =
                        "ee170358d24e65dc4cda892caec1c4b87607387ad822328dd9ff31618028812f",
                ),
            "folio" to
                FacePlan(
                    setOf("Active"),
                    listOf(
                        Rule(
                            Key(
                                "Ellipse",
                                "x",
                                """(240 + (223) * sin(rad(30 + 2 * [SECOND]))) - 10""",
                            ),
                            1,
                            true,
                        ),
                        Rule(
                            Key(
                                "Ellipse",
                                "y",
                                """(240 - (223) * cos(rad(30 + 2 * [SECOND]))) - 10""",
                            ),
                            1,
                            true,
                        ),
                        Rule(
                            Key(
                                "Ellipse",
                                "x",
                                """(240 + (223) * sin(rad(30 + 2 * [SECOND]))) - 6.5""",
                            ),
                            1,
                            true,
                        ),
                        Rule(
                            Key(
                                "Ellipse",
                                "y",
                                """(240 - (223) * cos(rad(30 + 2 * [SECOND]))) - 6.5""",
                            ),
                            1,
                            true,
                        ),
                    ),
                ),
            "orbit" to
                FacePlan(
                    setOf("Active"),
                    listOf(
                        Rule(
                            Key("Line", "endX", """240 + (194) * sin(rad([SECOND] * 6))"""),
                            2,
                            true,
                        ),
                        Rule(
                            Key("Line", "endY", """240 - (194) * cos(rad([SECOND] * 6))"""),
                            2,
                            true,
                        ),
                        Rule(
                            Key("Ellipse", "x", """(240 + (194) * sin(rad([SECOND] * 6))) - 6.5"""),
                            1,
                            true,
                        ),
                        Rule(
                            Key("Ellipse", "y", """(240 - (194) * cos(rad([SECOND] * 6))) - 6.5"""),
                            1,
                            true,
                        ),
                    ),
                ),
            "nodal" to
                FacePlan(
                    setOf("Interactive"),
                    listOf(
                        Rule(
                            Key(
                                "Group",
                                "angle",
                                """[CONFIGURATION.field_motion] == "live" ? [SECOND] * 6 : 0""",
                            ),
                            1,
                            true,
                        ),
                        Rule(Key("Group", "angle", """[SECOND] * 6"""), 1, true),
                        Rule(
                            Key(
                                "Group",
                                "alpha",
                                """[CONFIGURATION.hour_effect] == "on" && [MINUTE] == 0 && [SECOND] < 2 ? 255 : 0""",
                            ),
                            1,
                            false,
                        ),
                        Rule(Key("Group", "angle", """[SECOND] * 90"""), 1, true),
                        Rule(
                            Key(
                                "Group",
                                "alpha",
                                """[CONFIGURATION.hour_effect] == "on" && [MINUTE] == 0 && [SECOND] == 0 ? 108 : 255""",
                            ),
                            1,
                            false,
                        ),
                    ),
                ),
            "sling" to
                FacePlan(
                    setOf("Active"),
                    listOf(
                        Rule(
                            Key(
                                "Ellipse",
                                "x",
                                slingExpression("hour0", "vx", "vy", "+", "15"),
                            ),
                            1,
                            true,
                        ),
                        Rule(
                            Key(
                                "Ellipse",
                                "y",
                                slingExpression("hour1", "vy", "vx", "-", "15"),
                            ),
                            1,
                            true,
                        ),
                        Rule(
                            Key(
                                "Ellipse",
                                "x",
                                slingExpression("hour0", "vx", "vy", "+", "9.5"),
                            ),
                            1,
                            true,
                        ),
                        Rule(
                            Key(
                                "Ellipse",
                                "y",
                                slingExpression("hour1", "vy", "vx", "-", "9.5"),
                            ),
                            1,
                            true,
                        ),
                        Rule(
                            Key("Ellipse", "x", """(240 + (219) * sin(rad(6 * [SECOND]))) - 10"""),
                            1,
                            true,
                        ),
                        Rule(
                            Key("Ellipse", "y", """(240 - (219) * cos(rad(6 * [SECOND]))) - 10"""),
                            1,
                            true,
                        ),
                        Rule(
                            Key("Ellipse", "x", """(240 + (219) * sin(rad(6 * [SECOND]))) - 6.5"""),
                            1,
                            true,
                        ),
                        Rule(
                            Key("Ellipse", "y", """(240 - (219) * cos(rad(6 * [SECOND]))) - 6.5"""),
                            1,
                            true,
                        ),
                    ),
                ),
            "sunshift" to
                FacePlan(
                    setOf(
                        "Active_dark",
                        "Active_dark_violet",
                        "Active_dark_forest",
                        "Active_light",
                        "Active_graphite",
                        "Active_sandstone",
                    ),
                    listOf(
                        Rule(Key("PartImage", "angle", """([MINUTE]*6+[SECOND]*0.1)"""), 4, false),
                        Rule(
                            Key(
                                "PartImage",
                                "y",
                                """(abs(([HOUR_0_11]*30+[MINUTE]*0.5)-270) < 22 || abs(([MINUTE]*6+[SECOND]*0.1)-270) < 22) ? 135 : 199""",
                            ),
                            1,
                            false,
                        ),
                        Rule(
                            Key(
                                "PartText",
                                "y",
                                """(abs(([HOUR_0_11]*30+[MINUTE]*0.5)-270) < 22 || abs(([MINUTE]*6+[SECOND]*0.1)-270) < 22) ? 165 : 229""",
                            ),
                            1,
                            false,
                        ),
                        Rule(
                            Key(
                                "PartText",
                                "y",
                                """(abs(([HOUR_0_11]*30+[MINUTE]*0.5)-90) < 22 || abs(([MINUTE]*6+[SECOND]*0.1)-90) < 22) ? 143 : 207""",
                            ),
                            1,
                            false,
                        ),
                        Rule(
                            Key(
                                "PartText",
                                "y",
                                """(abs(([HOUR_0_11]*30+[MINUTE]*0.5)-90) < 22 || abs(([MINUTE]*6+[SECOND]*0.1)-90) < 22) ? 165 : 229""",
                            ),
                            1,
                            false,
                        ),
                        Rule(Key("Line", "startX", """240-37*sin(rad([SECOND]*6))"""), 1, true),
                        Rule(Key("Line", "startY", """240+37*cos(rad([SECOND]*6))"""), 1, true),
                        Rule(Key("Line", "endX", """240+208*sin(rad([SECOND]*6))"""), 1, true),
                        Rule(Key("Line", "endY", """240-208*cos(rad([SECOND]*6))"""), 1, true),
                        Rule(Key("Line", "startX", """240-53*sin(rad([SECOND]*6))"""), 1, true),
                        Rule(Key("Line", "startY", """240+53*cos(rad([SECOND]*6))"""), 1, true),
                        Rule(Key("Line", "endX", """240-20*sin(rad([SECOND]*6))"""), 1, true),
                        Rule(Key("Line", "endY", """240+20*cos(rad([SECOND]*6))"""), 1, true),
                    ),
                ),
        )
    // FastWWF 2/3 inline Sling's cable reference equations into extremely
    // long expressions. Do not evaluate those huge equations per frame on
    // older profiles. Sunshift's typed text wrapper is an exact audited
    // lowering of one unchanged, discrete collision-avoidance expression.
    private val loweredSunshift =
        plans.getValue("sunshift").let { base ->
            base.copy(
                rules =
                    base.rules.map { rule ->
                        if (
                            rule.key.parent == "PartText" &&
                                rule.key.target == "y" &&
                                !rule.interpolate &&
                                "-270" in rule.key.expression &&
                                rule.key.expression.endsWith("? 165 : 229")
                        )
                            rule.copy(key = Key("Group", "y", "(" + rule.key.expression + ")-229"))
                        else rule
                    }
            )
        }

    private fun plan(faceId: String, wff: Int): FacePlan? =
        when {
            wff !in 2..5 -> null
            faceId == "sling" && wff < 4 -> null
            faceId == "sunshift" && wff < 4 -> loweredSunshift
            else -> plans[faceId]
        }

    fun supports(faceId: String, wff: Int = 4): Boolean = plan(faceId, wff) != null

    internal fun expectedChanges(faceId: String, wff: Int): Int =
        plan(faceId, wff)?.let {
            it.groups.size * it.rules.filter { r -> r.interpolate }.sumOf { r -> r.occurrences }
        } ?: 0

    internal fun tracker(faceId: String, wff: Int): Tracker? =
        plan(faceId, wff)?.let { current ->
            // Keep the previously audited catalogue variant, not a per-rule
            // permissive range. A complete scene must match one whole plan.
            val legacy =
                when (faceId) {
                    "escapement" ->
                        current.copy(
                            rules =
                                current.rules.map { rule ->
                                    if (
                                        rule.key ==
                                            Key("Ellipse", "x", "(161+158*[SECOND]/60.0)-4.4")
                                    )
                                        rule.copy(occurrences = 1)
                                    else rule
                                }
                        )
                    "sunshift" ->
                        current.copy(
                            groups =
                                current.groups - setOf("Active_dark_violet", "Active_dark_forest")
                        )
                    else -> null
                }
            Tracker(listOfNotNull(current, legacy))
        }

    /**
     * A full audited group must match before any expression is rewritten. If a newer authored scene
     * changes the group, leave it as authored.
     */
    internal class Tracker(private val alternatives: List<FacePlan>) {
        private val plan = alternatives.first()
        private val groupSet = alternatives.flatMap { it.groups }.toSet()
        private val paletteScoped = groupSet.all { it.startsWith("Active_") }

        private data class Scope(
            val name: String,
            val depth: Int,
            var ambientVariants: Int = 0,
            var hidden: Boolean = false,
            val seen: MutableMap<Key, Int> = mutableMapOf(),
            val untouched: MutableMap<Key, Int> = mutableMapOf(),
        )

        private var scope: Scope? = null
        private val completed = mutableMapOf<String, Map<Key, Int>>()
        private var valid = true
        var changes = 0
            private set

        private val rules = plan.rules.associateBy { it.key }
        private val groupNames = mutableMapOf<Int, String>()

        private fun fingerprint(entries: Map<Key, Int>): String {
            val digest = MessageDigest.getInstance("SHA-256")
            entries.entries
                .sortedWith(compareBy({ it.key.parent }, { it.key.target }, { it.key.expression }))
                .forEach { (key, count) ->
                    listOf(key.parent, key.target, key.expression, count.toString()).forEach {
                        digest.update(it.toByteArray(Charsets.UTF_8))
                        digest.update(0.toByte())
                    }
                }
            return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }

        fun enter(name: String, a: Attributes, stack: List<String>): String? {
            if (name == "Group") groupNames[stack.size] = a.getValue("name").orEmpty()
            if (name == "Group" && "Scene" in stack) {
                val group = a.getValue("name").orEmpty()
                if (group in groupSet) {
                    if (scope != null || group in completed) valid = false
                    else scope = Scope(group, stack.size)
                } else if (paletteScoped && group.startsWith("Active_")) {
                    // Escapement and Sunshift use an explicit top-level
                    // palette scope family. A new unreviewed active palette
                    // must not produce a partially interpolated face.
                    valid = false
                }
            }
            val current = scope ?: return null
            if (
                name == "Variant" &&
                    stack.size == current.depth + 1 &&
                    a.getValue("mode") == "AMBIENT" &&
                    a.getValue("target") == "alpha"
            ) {
                current.ambientVariants++
                current.hidden = a.getValue("value") == "0"
            }
            if (name != "Transform" || "ComplicationSlot" in stack) return null
            val value = a.getValue("value") ?: return null
            if ("[SECOND]" !in value) return null
            val key = Key(stack.lastOrNull().orEmpty(), a.getValue("target").orEmpty(), value)
            val rule = rules[key]
            if (!current.hidden || current.ambientVariants != 1) {
                valid = false
                return null
            }
            if (rule == null) {
                if (plan.untouchedSecondsSha256 == null) valid = false
                else current.untouched[key] = (current.untouched[key] ?: 0) + 1
                return null
            }
            if (rule.parentName != null && groupNames[stack.size - 1] != rule.parentName) {
                valid = false
                return null
            }
            current.seen[key] = (current.seen[key] ?: 0) + 1
            if (!rule.interpolate) return null
            changes++
            return value.replace("[SECOND]", "[SECOND_MILLISECOND]")
        }

        fun leave(name: String, stack: List<String>) {
            if (name == "Group") groupNames.remove(stack.size - 1)
            val current = scope ?: return
            if (name == "Group" && stack.size == current.depth + 1) {
                if (
                    current.ambientVariants != 1 ||
                        !current.hidden ||
                        (plan.untouchedSecondsSha256 != null &&
                            fingerprint(current.untouched) != plan.untouchedSecondsSha256)
                )
                    valid = false
                completed[current.name] = current.seen.toMap()
                scope = null
            }
        }

        fun verified(): Boolean =
            valid &&
                scope == null &&
                alternatives.any { accepted ->
                    val expected = accepted.rules.associate { it.key to it.occurrences }
                    completed.keys == accepted.groups &&
                        completed.values.all { it == expected } &&
                        changes ==
                            accepted.groups.size *
                                accepted.rules.filter { it.interpolate }.sumOf { it.occurrences }
                }
    }
}
