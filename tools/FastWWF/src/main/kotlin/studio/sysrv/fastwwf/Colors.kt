/* SPDX-License-Identifier: Apache-2.0 */
package studio.sysrv.fastwwf

import kotlin.math.floor
import org.w3c.dom.Document
import org.w3c.dom.Element

/**
 * WFF4 added color-expression transforms. Earlier versions allow literal color attributes and
 * ColorConfiguration data sources, but not arbitrary color transforms. Replace each renderable's
 * finite color decision DAG with mutually exclusive native conditions. Geometry/layers stay intact.
 */
internal object Colors {
    private val targets = setOf("color", "tintColor", "backgroundColor", "colors")
    private val roots = setOf("PartDraw", "PartText", "PartImage", "PartAnimatedImage", "Group")

    private data class Trace(val predicates: LinkedHashMap<String, Boolean>, val color: String)

    private data class Variant(
        val predicates: LinkedHashMap<String, Boolean>,
        val colors: List<String>,
    )

    private data class Affine(
        val base: Int,
        val delta: Int,
        val factor: String,
        val expression: String,
    )

    private fun merge(
        a: Map<String, Boolean>,
        b: Map<String, Boolean>,
    ): LinkedHashMap<String, Boolean>? {
        val out = LinkedHashMap(a)
        for ((k, v) in b) {
            val prior = out[k]
            if (prior != null && prior != v) return null
            out[k] = v
        }
        return out
    }

    private fun hex(channels: List<Int>, alpha: Boolean, s: Session): String {
        if (channels.any { it !in 0..255 })
            s.fail("COLOR_CHANNEL", "RGB/ARGB channel outside byte range")
        val nums = if (alpha) channels else channels
        return "#" + nums.joinToString("") { "%02X".format(java.util.Locale.ROOT, it) }
    }

    private fun affine(expr: String): Affine? {
        // A bounded exact compiler rule for affine channels driven by the
        // same scalar. Match the actual grammar used by the collection.
        val m =
            Regex(
                    "^round\\(\\s*([+-]?\\d+)\\s*\\+\\s*\\(([+-]?\\d+)\\)\\s*\\*\\s*\\((.*)\\)\\s*\\)$"
                )
                .matchEntire(expr.trim()) ?: return null
        return Affine(
            m.groupValues[1].toIntOrNull() ?: return null,
            m.groupValues[2].toIntOrNull() ?: return null,
            m.groupValues[3].trim(),
            expr,
        )
    }

    private fun affineColors(args: List<String>, alpha: Boolean, s: Session): List<Trace>? {
        val a = args.map { affine(it) ?: return null }
        if (a.map { it.factor }.toSet().size != 1) return null
        val factor = a.first().factor
        // Only proven bounded scalar, not guessed arbitrary expressions.
        val m =
            Regex("^([0-9]*\\.?[0-9]+)\\s*\\+\\s*([0-9]*\\.?[0-9]+)\\s*\\*\\s*cos\\((.*)\\)$")
                .matchEntire(factor) ?: return null
        val center = m.groupValues[1].toDoubleOrNull() ?: return null
        val radius = m.groupValues[2].toDoubleOrNull() ?: return null
        if (!center.isFinite() || !radius.isFinite()) return null
        val lo = center - radius
        val hi = center + radius
        if (
            a.any { v ->
                minOf(v.base + v.delta * lo, v.base + v.delta * hi) < -0.499999 ||
                    maxOf(v.base + v.delta * lo, v.base + v.delta * hi) > 255.499999
            }
        )
            return null
        val cuts = sortedSetOf(lo, hi)
        for (v in a) if (v.delta != 0)
            for (n in -1..255) {
                val t = (n + 0.5 - v.base) / v.delta
                if (t in lo..hi) cuts += t
            }
        val values = LinkedHashSet<List<Int>>()
        fun candidates(t: Double) {
            var groups = listOf(emptyList<Int>())
            for (ch in a) {
                val n = ch.base + ch.delta * t
                val options =
                    linkedSetOf(floor(n + 0.5 - 1e-7).toInt(), floor(n + 0.5 + 1e-7).toInt())
                        .filter { it in 0..255 }
                groups = groups.flatMap { old -> options.map { old + it } }
            }
            values.addAll(groups)
        }
        val points = cuts.toList()
        for (i in points.indices) {
            candidates(points[i])
            if (i + 1 < points.size) candidates((points[i] + points[i + 1]) / 2)
        }
        if (values.size > s.options.maxColorBranches)
            s.fail(
                "COLOR_BRANCH_LIMIT",
                "Affine RGB rule needs ${values.size} static colors; limit ${s.options.maxColorBranches}.",
            )
        // Guard using *the original rounded channel expressions*, not sampled
        // approximate threshold values. Exact channel ties remain native.
        return values.map { v ->
            val guard = args.zip(v).joinToString(" && ") { "(${it.first}) == ${it.second}" }
            Trace(linkedMapOf(guard to true), hex(v, alpha, s))
        }
    }

    private fun traces(expr: String, s: Session, depth: Int = 0): List<Trace> {
        if (depth > s.options.maxDepth) s.fail("COLOR_DEPTH", "Color ternary nesting too deep")
        val t = Expressions.unwrap(expr)
        val choice = Expressions.ternary(t)
        if (choice != null) {
            if (choice.predicate.isBlank()) s.fail("COLOR_EXPRESSION", "Empty color condition")
            fun side(v: String, test: Boolean) =
                traces(v, s, depth + 1).mapNotNull { tr ->
                    merge(linkedMapOf(choice.predicate to test), tr.predicates)?.let {
                        Trace(it, tr.color)
                    }
                }
            val out = side(choice.yes, true) + side(choice.no, false)
            if (out.size > s.options.maxColorBranches)
                s.fail("COLOR_BRANCH_LIMIT", "Color ternary exceeds branch budget")
            return out
        }
        if (t.matches(Regex("#(?:[0-9a-fA-F]{6}|[0-9a-fA-F]{8})")))
            return listOf(Trace(linkedMapOf(), t.uppercase(java.util.Locale.ROOT)))
        // A native ColorConfiguration slot is already an older literal-color
        // source; preserve it, and validate declared configuration separately.
        if (t.matches(Regex("\\[CONFIGURATION\\.[A-Za-z0-9_.-]+\\.[0-9]+]")))
            return listOf(Trace(linkedMapOf(), t))
        val fn =
            Regex("^(colorRgb|colorArgb)\\((.*)\\)$", RegexOption.DOT_MATCHES_ALL).matchEntire(t)
                ?: s.fail(
                    "UNSUPPORTED_COLOR_EXPRESSION",
                    "Cannot represent color expression with static WFF2/3 attributes: ${t.take(150)}",
                )
        val alpha = fn.groupValues[1] == "colorArgb"
        val args = Expressions.splitArgs(fn.groupValues[2])
        if (args.size != if (alpha) 4 else 3) s.fail("COLOR_ARITY", "Invalid color constructor")
        val nums = args.map { Expressions.unwrap(it).toIntOrNull() }
        if (nums.all { it != null })
            return listOf(Trace(linkedMapOf(), hex(nums.filterNotNull(), alpha, s)))
        return affineColors(args, alpha, s)
            ?: s.fail(
                "UNSUPPORTED_DYNAMIC_COLOR",
                "Continuous/non-finite RGB channels lack an exact older representation: ${t.take(150)}",
            )
    }

    private fun colorTransform(e: Element): Boolean =
        e.tagName == "Transform" && e.attr("target") in targets

    private fun owner(t: Element, s: Session): Element =
        t.up()?.ancestors()?.firstOrNull { it.tagName in roots }
            ?: s.fail("COLOR_OWNER", "Unsupported color-transform owner", t.location())

    fun lower(doc: Document, s: Session) {
        val main = doc.documentElement
        val initial = main.descendants().filter(::colorTransform)
        if (initial.isEmpty()) return
        val groups = LinkedHashMap<Element, MutableList<Element>>()
        for (t in initial) groups.getOrPut(owner(t, s)) { ArrayList() }.add(t)
        // Nested renderable roots get lowered before a parent tint group.
        val ordered = groups.keys.sortedByDescending { it.ancestors().count() }
        var branches = 0
        var processed = 0
        // Budget clone count/size before each clone, not after allocation.
        var nodes = main.descendants().size.toLong()
        for (r in ordered) {
            val ts = r.descendants().filter { colorTransform(it) && owner(it, s) === r }
            if (ts.isEmpty()) continue
            val tree = ts.map { t ->
                if (t.children().isNotEmpty())
                    s.fail(
                        "COLOR_ANIMATION",
                        "Animated color Transform cannot be preserved by static branches.",
                        t.location(),
                    )
                val target = t.attr("target")!!
                if (target == "colors" || target == "backgroundColor")
                    s.fail(
                        "COLOR_TARGET",
                        "Unsupported dynamic attribute '$target' for older WFF.",
                        t.location(),
                    )
                if (t.up()?.hasAttribute(target) != true)
                    s.fail(
                        "COLOR_TARGET",
                        "Color Transform has no base attribute '$target'.",
                        t.location(),
                    )
                traces(
                    t.attr("value")
                        ?: s.fail("COLOR_VALUE", "Missing color Transform value", t.location()),
                    s,
                )
            }
            var all = listOf(Variant(linkedMapOf(), emptyList()))
            for (trs in tree) {
                val next = ArrayList<Variant>()
                for (prior in all) for (tr in trs) {
                    val p = merge(prior.predicates, tr.predicates) ?: continue
                    next += Variant(p, prior.colors + tr.color)
                    if (next.size > s.options.maxColorBranches)
                        s.fail(
                            "COLOR_BRANCH_LIMIT",
                            "Independent color decisions on a renderable exceed ${s.options.maxColorBranches} branches.",
                            r.location(),
                        )
                }
                all = next
            }
            if (all.isEmpty())
                s.fail("COLOR_NO_BRANCH", "No compatible color decision leaves.", r.location())
            fun apply(clone: Element, colors: List<String>) {
                val transforms =
                    clone.descendants().filter { colorTransform(it) && owner(it, s) === clone }
                if (transforms.size != colors.size)
                    s.fail("COLOR_INTERNAL", "Color clone transform count mismatch")
                for ((t, c) in transforms.zip(colors)) {
                    val parent = t.up()!!
                    parent.setAttribute(t.attr("target")!!, c)
                    parent.removeChild(t)
                }
            }
            // Unconditional static conversion does not touch rendering structure.
            if (all.size == 1 && all[0].predicates.isEmpty()) {
                apply(r, all[0].colors)
                processed += ts.size
                continue
            }
            if (r.attr("renderMode")?.let { it != "SOURCE" } == true)
                s.fail(
                    "COLOR_MASK",
                    "Cannot move a dynamic-color mask under a condition without changing mask scope.",
                    r.location(),
                )
            if (r.descendants().any { it.hasAttribute("id") })
                s.fail(
                    "COLOR_ID",
                    "Cloning a user-addressable element would duplicate IDs.",
                    r.location(),
                )
            val parent = r.up() ?: s.fail("COLOR_OWNER", "No renderable parent", r.location())
            if (parent.tagName !in setOf("Scene", "Group", "Compare", "Default", "Complication"))
                s.fail(
                    "COLOR_OWNER",
                    "Cannot insert a conditional renderable under ${parent.tagName}",
                    r.location(),
                )
            val per = r.descendants().size
            nodes += per.toLong() * (all.size - 1) + all.size * 3 + 2
            if (nodes > s.options.maxNodes)
                s.fail("COLOR_NODE_LIMIT", "Color branches would exceed node budget.", r.location())
            val c = doc.new("Condition")
            val es = c.append("Expressions")
            for ((index, variant) in all.withIndex()) {
                val guard =
                    variant.predicates.entries.joinToString(" && ") { (ex, yes) ->
                        if (yes) "($ex)" else "!($ex)"
                    }
                if (guard.length > s.options.maxExpressionChars)
                    s.fail(
                        "COLOR_EXPRESSION_LIMIT",
                        "Color predicate exceeds expression budget",
                        r.location(),
                    )
                val name = "fastwwf_color_$index"
                es.append("Expression", "name" to name).textContent = guard.ifEmpty { "1 == 1" }
                val branch = c.append("Compare", "expression" to name)
                val copy = r.cloneNode(true) as Element
                apply(copy, variant.colors)
                branch.appendChild(copy)
            }
            parent.replaceChild(c, r)
            processed += ts.size
            branches += all.size
        }
        if (processed > 0)
            s.info(
                "COLOR_BRANCHES",
                "Lowered $processed animated-capable color attributes to $branches static native branches without changing geometry or settings.",
                processed,
            )
    }
}
