/* SPDX-License-Identifier: Apache-2.0 */
package studio.sysrv.fastwwf

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node

internal object References {
    private data class Def(
        val name: String,
        val element: Element,
        val owner: Element,
        val expression: String,
    )

    private data class Localization(val zone: String, val calendar: String, val locales: String)

    private fun localization(e: Element): Localization {
        var z: String? = null
        var c: String? = null
        var l: String? = null
        for (p in e.ancestors()) {
            val loc = p.children("Localization").firstOrNull() ?: continue
            if (z == null) z = loc.attr("timeZone")
            if (c == null) c = loc.attr("calendar")
            if (l == null) l = loc.attr("locales")
        }
        return Localization(
            z?.takeUnless { it == "SYNC_TO_DEVICE" } ?: "",
            c ?: "GREGORIAN",
            l ?: "",
        )
    }

    private fun dynamicVisibility(e: Element): Set<Element> =
        e.ancestors()
            .filter {
                it.tagName in setOf("Compare", "Default") ||
                    (it.attr("alpha")?.let { a -> a != "255" } == true ||
                        it.children("Variant").any { v -> v.attr("target") == "alpha" } ||
                        it.children("Transform").any { v -> v.attr("target") == "alpha" })
            }
            .toSet()

    // Time fields and date/calendar values, but not UTC timestamps and health data.
    private fun isLocalTime(name: String): Boolean =
        name.startsWith("HOUR_") && !name.endsWith("_SINCE_EPOCH") ||
            name.startsWith("MINUTE") && !name.endsWith("_SINCE_EPOCH") ||
            name.startsWith("SECOND") && !name.endsWith("_SINCE_EPOCH") ||
            name == "MILLISECOND" ||
            name.startsWith("AMPM") ||
            name.startsWith("TIMEZONE") ||
            isDate(name)

    private fun isDate(name: String): Boolean =
        name == "DAY" ||
            name.startsWith("DAY_") ||
            name.startsWith("DAYS_") ||
            name.startsWith("MONTH") ||
            name.startsWith("YEAR") ||
            name.startsWith("WEEK")

    private fun checkContext(def: Def, use: Element, expanded: String, s: Session) {
        val ownerScope = dynamicVisibility(def.owner)
        val useScope = dynamicVisibility(use)
        if (!useScope.containsAll(ownerScope))
            s.fail(
                "REFERENCE_VISIBILITY",
                "Reference '${def.name}' may use its default outside the owner's visible branch. Lowering cannot preserve that conditional dependency.",
                use.location(),
            )
        val a = localization(def.owner)
        val b = localization(use)
        if (a == b) return
        val sources = Expressions.sources(expanded).map { it.value }
        if (a.zone != b.zone && sources.any { isLocalTime(it) })
            s.fail(
                "REFERENCE_LOCALIZATION",
                "Reference '${def.name}' reads a different timezone (${a.zone.ifEmpty{"device"}} vs ${b.zone.ifEmpty{"device"}}).",
                use.location(),
            )
        if (a.calendar != b.calendar && sources.any { isDate(it) })
            s.fail(
                "REFERENCE_CALENDAR",
                "Reference '${def.name}' reads a different calendar.",
                use.location(),
            )
        if (
            a.locales != b.locales &&
                (Regex("\\b(?:numberFormat|icuText|icuBestText)\\s*\\(")
                    .containsMatchIn(expanded) ||
                    sources.any {
                        it.endsWith("_Z") ||
                            it.endsWith("_F") ||
                            it.endsWith("_S") ||
                            it == "LANGUAGE_LOCALE_NAME" ||
                            it == "AMPM_STRING"
                    })
        )
            s.fail(
                "REFERENCE_LOCALE",
                "Reference '${def.name}' uses locale-sensitive formatting.",
                use.location(),
            )
    }

    fun lower(doc: Document, s: Session) {
        val root = doc.documentElement
        val defs = LinkedHashMap<String, Def>()
        for (ref in root.descendants().filter { it.tagName == "Reference" }) {
            val name =
                ref.attr("name")
                    ?: s.fail("REFERENCE_NAME", "Missing Reference name", ref.location())
            if (!name.matches(Regex("[A-Za-z0-9_.-]{1,120}")))
                s.fail("REFERENCE_NAME", "Invalid Reference name", ref.location())
            if (defs.containsKey(name))
                s.fail("REFERENCE_DUPLICATE", "Duplicate Reference '$name'", ref.location())
            val owner =
                ref.up() ?: s.fail("REFERENCE_OWNER", "Reference has no owner", ref.location())
            val attr =
                ref.attr("source")
                    ?: s.fail("REFERENCE_SOURCE", "Missing Reference source", ref.location())
            if (ref.attr("defaultValue") == null)
                s.fail("REFERENCE_DEFAULT", "Missing Reference defaultValue", ref.location())
            val transforms = owner.children("Transform").filter { it.attr("target") == attr }
            if (
                transforms.size > 1 ||
                    transforms.any { it.children("Animation").isNotEmpty() } ||
                    owner.children("Variant").any { it.attr("target") == attr }
            )
                s.fail(
                    "REFERENCE_ANIMATION",
                    "Reference '$name' depends on animated/variant attribute '$attr'.",
                    ref.location(),
                )
            val value =
                transforms.singleOrNull()?.attr("value")
                    ?: owner.attr(attr)
                    ?: s.fail(
                        "REFERENCE_SOURCE",
                        "Reference '$name' points to an absent attribute '$attr'.",
                        ref.location(),
                    )
            if (owner.children("Gyro").isNotEmpty())
                s.fail(
                    "REFERENCE_GYRO",
                    "Reference '$name' has a gyro-dependent owner.",
                    ref.location(),
                )
            defs[name] = Def(name, ref, owner, value)
        }
        val memo = HashMap<String, String>()
        val visiting = LinkedHashSet<String>()
        var expansionChars = 0L
        fun expand(text: String, use: Element, get: (String) -> String): String {
            val tokens = Expressions.sources(text).filter { it.value.startsWith("REFERENCE.") }
            if (tokens.isEmpty()) return text
            val out = StringBuilder(minOf(text.length * 2, s.options.maxExpressionChars))
            var start = 0
            for (t in tokens) {
                val key = t.value.removePrefix("REFERENCE.")
                val def =
                    defs[key]
                        ?: s.fail(
                            "REFERENCE_UNDEFINED",
                            "Undefined Reference '$key'",
                            use.location(),
                        )
                val replacement = get(key)
                checkContext(def, use, replacement, s)
                if (
                    out.length.toLong() + t.start - start + replacement.length + 2 >
                        s.options.maxExpressionChars
                )
                    s.fail(
                        "REFERENCE_EXPANSION_LIMIT",
                        "Inlining '$key' would exceed ${s.options.maxExpressionChars} characters in one expression; a bounded compatibility profile is required.",
                        use.location(),
                    )
                out.append(text, start, t.start).append('(').append(replacement).append(')')
                start = t.end
            }
            out.append(text, start, text.length)
            if (out.length > s.options.maxExpressionChars)
                s.fail(
                    "REFERENCE_EXPANSION_LIMIT",
                    "Expanded expression exceeds ${s.options.maxExpressionChars} characters.",
                    use.location(),
                )
            return out.toString()
        }
        fun resolve(name: String): String {
            memo[name]?.let {
                return it
            }
            val def = defs[name] ?: s.fail("REFERENCE_UNDEFINED", "Undefined Reference '$name'")
            if (!visiting.add(name))
                s.fail(
                    "REFERENCE_CYCLE",
                    "Cyclic references: ${visiting.joinToString(" -> ")} -> $name",
                    def.element.location(),
                )
            if (visiting.size > s.options.maxDepth)
                s.fail(
                    "REFERENCE_DEPTH",
                    "Reference dependency depth exceeds compiler limit.",
                    def.element.location(),
                )
            val out = expand(def.expression, def.owner, ::resolve)
            visiting.remove(name)
            memo[name] = out
            return out
        }
        // Explicitly validate every declaration, even one not used elsewhere.
        for (name in defs.keys) resolve(name)
        var uses = 0
        for (el in root.descendants()) {
            if (el.tagName == "Reference") continue
            for (i in 0 until el.attributes.length) {
                val at = el.attributes.item(i)
                val old = at.nodeValue
                if (Expressions.sources(old).none { it.value.startsWith("REFERENCE.") }) continue
                val value = expand(old, el, ::resolve)
                expansionChars += value.length
                if (expansionChars > s.options.maxOutputBytes.toLong())
                    s.fail(
                        "REFERENCE_TOTAL_LIMIT",
                        "Expanded reference expressions exceed output budget ${s.options.maxOutputBytes} bytes.",
                        el.location(),
                    )
                at.nodeValue = value
                uses++
            }
            // WFF Expression may carry CDATA; replace text only here.
            if (el.tagName == "Expression") {
                val old = el.textContent
                if (Expressions.sources(old).any { it.value.startsWith("REFERENCE.") }) {
                    val value = expand(old, el, ::resolve)
                    expansionChars += value.length
                    if (expansionChars > s.options.maxOutputBytes)
                        s.fail(
                            "REFERENCE_TOTAL_LIMIT",
                            "Expanded reference expressions exceed output budget.",
                            el.location(),
                        )
                    el.textContent = value
                    uses++
                }
            }
        }
        for (def in defs.values) def.owner.removeChild(def.element)
        if (defs.isNotEmpty())
            s.info(
                "REFERENCE_INLINED",
                "Inlined ${defs.size} reference definitions into $uses expressions using guarded localization/visibility and expansion limits.",
                defs.size,
            )
    }
}
