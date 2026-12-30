// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.*
import java.time.format.TextStyle
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.math.abs
import org.w3c.dom.Element

/** Explicit inputs to a reproducible host still-frame, not an OEM sensor simulation. */
data class RenderFixture(
    val instant: Instant = Instant.parse("2026-12-28T10:08:32Z"),
    val zone: ZoneId = ZoneOffset.UTC,
    val ambient: Boolean = false,
    val config: Map<String, String> = emptyMap(),
    val data: Map<String, Value> = emptyMap(),
    val width: Int = 480,
    val height: Int = 480,
    val surface: String = "LIVE",
    val flavor: String? = null,
)

data class RenderEvent(
    val location: String,
    val tag: String,
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double,
    val angle: Double,
    val alpha: Double,
)

data class RenderResult(
    val image: BufferedImage?,
    val findings: List<Finding>,
    val events: List<RenderEvent>,
)

internal class RenderBlocked(message: String) : RuntimeException(message)

internal class RenderInvalid(message: String) : RuntimeException(message)

class RenderContext
internal constructor(
    val res: Path,
    val fixture: RenderFixture,
    root: Element,
    private val issues: MutableMap<String, Finding>,
) {
    private val config = linkedMapOf<String, Pair<String, Map<String, List<String>>>>()
    private val flavor: FlavorSupport.Preset?
    private val overrides = java.util.IdentityHashMap<Element, MutableMap<String, Value>>()
    private val refs = mutableMapOf<String, Value>()
    private val compiled = mutableMapOf<String, CompiledExpression>()
    private val raster = object : LinkedHashMap<String, BufferedImage>(32, .75f, true) {}
    private val fonts = mutableMapOf<String, Font>()
    private val bitmapFonts = linkedMapOf<String, Element>()

    private var cachedPixels = 0L
    private var expressions = 0
    var localDateTime: ZonedDateTime = fixture.instant.atZone(fixture.zone)
        internal set

    val events = mutableListOf<RenderEvent>()
    internal val scalar =
        setOf(
            "x",
            "y",
            "width",
            "height",
            "alpha",
            "angle",
            "pivotX",
            "pivotY",
            "scaleX",
            "scaleY",
            "centerX",
            "centerY",
            "startX",
            "startY",
            "endX",
            "endY",
            "startAngle",
            "endAngle",
            "thickness",
            "size",
            "radius",
            "cornerRadius",
            "cornerRadiusX",
            "cornerRadiusY",
            "letterSpacing",
            "brightness",
            "hueRotate",
            "saturate",
        )
    private val boundClockSources =
        setOf(
            "HOUR_0_23",
            "HOUR_0_11",
            "HOUR_1_12",
            "HOUR_1_24",
            "HOUR_0_23_Z",
            "HOUR_1_12_Z",
            "MINUTE",
            "MINUTE_Z",
            "MINUTE_TENS_DIGIT",
            "MINUTE_UNITS_DIGIT",
            "MINUTE_SECOND",
            "SECOND",
            "SECOND_Z",
            "SECOND_TENS_DIGIT",
            "SECOND_UNITS_DIGIT",
            "MILLISECOND",
            "SECOND_MILLISECOND",
            "SECONDS_IN_DAY",
            "AMPM_STATE",
            "AMPM_STRING",
            "DAY",
            "DAY_Z",
            "DAY_OF_YEAR",
            "YEAR",
            "MONTH",
            "MONTH_Z",
            "MONTH_S",
            "DAY_OF_WEEK",
            "DAY_OF_WEEK_S",
            "DAYS_IN_MONTH",
            "TIMEZONE_ID",
            "TIMEZONE_OFFSET_MINUTES_DST",
        )

    init {
        if (
            fixture.data.keys.any {
                it in boundClockSources ||
                    it.startsWith("REFERENCE.") ||
                    it.startsWith("CONFIGURATION.")
            }
        )
            throw RenderInvalid(
                "Fixture data cannot override instant/zone or authored configuration/reference sources"
            )
        val presets = FlavorSupport.read(root)
        flavor =
            if (fixture.flavor == null) presets?.default
            else
                presets?.all?.singleOrNull { it.id == fixture.flavor }
                    ?: throw RenderInvalid("Unknown flavor ${fixture.flavor}")
        for (c in FlavorSupport.definitions(root)) {
            val id = c.getAttribute("id")
            val chosen =
                fixture.config[id] ?: flavor?.options?.get(id) ?: c.getAttribute("defaultValue")
            val opts =
                children(c).associate {
                    it.getAttribute("id") to
                        it.getAttribute("colors").split(Regex("\\s+")).filter(String::isNotBlank)
                }
            if (
                id.isBlank() ||
                    id in config ||
                    (opts.isNotEmpty() && chosen !in opts) ||
                    (c.tagName == "BooleanConfiguration" && chosen !in setOf("TRUE", "FALSE"))
            )
                throw RenderInvalid("Invalid or unknown configuration $id=$chosen")
            config[id] = chosen to opts
        }
        for (family in children(root).filter { it.tagName == "BitmapFonts" }.flatMap(::children)) {
            val name = family.getAttribute("name")
            if (
                family.tagName != "BitmapFont" ||
                    name.isBlank() ||
                    bitmapFonts.put(name, family) != null
            )
                throw RenderInvalid("Invalid or duplicate bitmap font family")
        }
        if (fixture.config.keys.any { it !in config })
            throw RenderInvalid(
                "Fixture specifies unknown configuration: ${fixture.config.keys-config.keys}"
            )
    }

    internal fun flavorPolicy(slotId: String): Element? = flavor?.policies?.get(slotId)

    fun children(e: Element): List<Element> =
        (0 until e.childNodes.length).mapNotNull { e.childNodes.item(it) as? Element }

    fun path(e: Element): String {
        val pieces = ArrayDeque<String>()
        var n: Element? = e
        while (n != null) {
            val cur = n
            var idx = 1
            var sib = cur.previousSibling
            while (sib != null) {
                if (sib is Element && sib.tagName == cur.tagName) idx++
                sib = sib.previousSibling
            }
            pieces.addFirst(
                cur.tagName +
                    "[" +
                    idx +
                    "]" +
                    cur.getAttribute("name").takeIf(String::isNotBlank)?.let { "($it)" }.orEmpty()
            )
            n = cur.parentNode as? Element
        }
        return "/" + pieces.joinToString("/")
    }

    fun animationKey(e: Element): String =
        "animation." +
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(path(e).toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
                .take(24) +
            ".frame"

    fun issue(e: Element, code: String, msg: String, severity: Severity = Severity.BLOCKED) {
        val key = "$severity:$code:${path(e)}:$msg"
        if (issues.size >= 2000) {
            issues.putIfAbsent(
                "limit",
                Finding(Severity.BLOCKED, "RENDER_ISSUE_LIMIT", "/", "Diagnostic budget exhausted"),
            )
            return
        }
        issues.putIfAbsent(key, Finding(severity, code, path(e), msg, fixture.instant.toString()))
    }

    fun resolve(name: String): Value {
        val t = localDateTime
        val h = t.hour
        val m = t.minute
        val s = t.second
        val milli = t.nano / 1_000_000
        fun n(x: Number) = Value.Num(x.toDouble())
        fun st(x: String) = Value.Str(x)
        if (name.startsWith("REFERENCE."))
            return refs[name.substringAfter("REFERENCE.")]
                ?: throw RenderBlocked(
                    "Reference [$name] unavailable in current selected branch/evaluation order"
                )
        if (name.startsWith("CONFIGURATION.")) {
            val p = name.substringAfter("CONFIGURATION.").split('.')
            val c = config[p.first()] ?: throw RenderBlocked("Unknown configuration [$name]")
            return if (p.size == 1) st(c.first)
            else
                c.second[c.first]?.getOrNull(p[1].toIntOrNull() ?: -1)?.let(::st)
                    ?: throw RenderBlocked("Unknown palette entry [$name]")
        }
        if (name in fixture.data) return fixture.data.getValue(name)
        return when (name) {
            "HOUR_0_23" -> n(h)
            "HOUR_0_11" -> n(h % 12)
            "HOUR_1_12" -> n(if (h % 12 == 0) 12 else h % 12)
            "HOUR_1_24" -> n(if (h == 0) 24 else h)
            "HOUR_0_23_Z" -> st("%02d".format(Locale.ROOT, h))
            "HOUR_1_12_Z" -> st("%02d".format(Locale.ROOT, if (h % 12 == 0) 12 else h % 12))
            "MINUTE" -> n(m)
            "MINUTE_Z" -> st("%02d".format(Locale.ROOT, m))
            "MINUTE_TENS_DIGIT" -> n(m / 10)
            "MINUTE_UNITS_DIGIT" -> n(m % 10)
            "MINUTE_SECOND" -> n(m + s / 60.0)
            "SECOND" -> n(s)
            "SECOND_Z" -> st("%02d".format(Locale.ROOT, s))
            "SECOND_TENS_DIGIT" -> n(s / 10)
            "SECOND_UNITS_DIGIT" -> n(s % 10)
            "MILLISECOND" -> n(milli)
            "SECOND_MILLISECOND" -> n(s + milli / 1000.0)
            "SECONDS_IN_DAY" -> n(t.toLocalTime().toSecondOfDay())
            "AMPM_STATE" -> n(if (h < 12) 0 else 1)
            "AMPM_STRING" -> st(if (h < 12) "AM" else "PM")
            "DAY" -> n(t.dayOfMonth)
            "DAY_Z" -> st("%02d".format(Locale.ROOT, t.dayOfMonth))
            "DAY_OF_YEAR" -> n(t.dayOfYear)
            "YEAR" -> n(t.year.coerceIn(1902, 2100))
            "MONTH" -> n(t.monthValue)
            "MONTH_Z" -> st("%02d".format(Locale.ROOT, t.monthValue))
            "MONTH_S" -> st(t.month.getDisplayName(TextStyle.SHORT, Locale.US))
            "DAY_OF_WEEK" -> n(t.dayOfWeek.value % 7 + 1)
            "DAY_OF_WEEK_S" -> st(t.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US))
            "DAYS_IN_MONTH" -> n(t.toLocalDate().lengthOfMonth())
            "TIMEZONE_ID" -> st(t.zone.id)
            "TIMEZONE_OFFSET_MINUTES_DST" -> n(t.offset.totalSeconds / 60)
            else -> throw RenderBlocked("No explicit fixture data for [$name]")
        }
    }

    fun eval(s: String): Value {
        if (++expressions > 250_000) throw RenderBlocked("Frame expression budget exhausted")
        return try {
            compiled
                .getOrPut(s) {
                    if (compiled.size > 20_000)
                        throw RenderBlocked("Compiled expression budget exhausted")
                    WffExpression.compile(s)
                }
                .evaluate(::resolve)
        } catch (e: WffExpressionException) {
            throw RenderBlocked("Expression unsupported or invalid: ${e.message}")
        }
    }

    private fun literal(s: String): Value =
        s.toDoubleOrNull()?.let { Value.Num(it) } ?: Value.Str(s)

    private fun property(e: Element, k: String): Value? {
        if (overrides[e]?.containsKey(k) == true) return overrides[e]?.get(k)
        if (!e.hasAttribute(k)) return null
        val v = e.getAttribute(k)
        return if (v.contains('[')) eval(v) else literal(v)
    }

    internal fun hasProperty(e: Element, k: String): Boolean =
        overrides[e]?.containsKey(k) == true || e.hasAttribute(k)

    fun attr(e: Element, k: String, default: String = ""): String =
        when (val v = property(e, k)) {
            null -> default
            is Value.Str -> v.value
            is Value.Num -> v.value.toString().removeSuffix(".0")
            is Value.Bool -> v.value.toString().uppercase(Locale.ROOT)
            Value.Null -> throw RenderBlocked("Null attribute $k")
        }

    fun num(e: Element, k: String, default: Double = 0.0): Double {
        val v = property(e, k) ?: return default
        val n = (v as? Value.Num)?.value ?: throw RenderInvalid("Attribute $k is not numeric")
        if (!n.isFinite() || abs(n) > 1_000_000)
            throw RenderBlocked("Attribute $k exceeds geometry limits")
        return n
    }

    fun color(e: Element, k: String, default: Color = Color.WHITE): Color {
        val v = property(e, k) ?: return default
        // WFF colorRgb/colorArgb evaluate to packed 32-bit ARGB integers.
        if (v is Value.Num) {
            if (
                !v.value.isFinite() ||
                    v.value != kotlin.math.floor(v.value) ||
                    v.value !in Int.MIN_VALUE.toDouble()..4294967295.0
            )
                throw RenderInvalid("Color $k is not a packed 32-bit ARGB integer")
            return Color(v.value.toLong().toInt(), true)
        }
        val s =
            (v as? Value.Str)?.value
                ?: throw RenderInvalid("Color $k is neither hex string nor packed ARGB")
        return try {
            when (s.length) {
                7 -> Color(s.drop(1).toInt(16))
                9 -> Color(s.drop(1).toLong(16).toInt(), true)
                else -> throw IllegalArgumentException()
            }.also { if (!s.startsWith("#")) throw IllegalArgumentException() }
        } catch (_: Exception) {
            throw RenderBlocked("Unsupported color $s")
        }
    }

    internal fun applyProperties(e: Element) {
        val values = mutableMapOf<String, Value>()
        for (c in children(e)) {
            val kind = c.tagName
            if (kind !in setOf("Transform", "Variant")) continue
            if (kind == "Variant") {
                val mode = c.getAttribute("mode")
                if (mode !in setOf("AMBIENT", "ACTIVE")) {
                    issue(c, "RENDER_VARIANT", "Unknown mode $mode")
                    continue
                }
                if ((mode == "AMBIENT") != fixture.ambient) continue
            }
            val target = c.getAttribute("target")
            if (target !in scalar + setOf("color", "tintColor", "resource", "backgroundColor")) {
                issue(c, "RENDER_TRANSFORM_TARGET", "Unsupported property $target")
                continue
            }
            if (children(c).any { it.tagName == "Animation" })
                issue(
                    c,
                    "RENDER_ANIMATION_STATE",
                    "Animation history not supplied; still shows evaluated endpoint",
                )
            val raw = c.getAttribute("value")
            values[target] =
                if (kind == "Transform" || raw.contains('[')) eval(raw) else literal(raw)
        }
        overrides[e] = values
    }

    internal fun references(e: Element, visible: Boolean) {
        for (r in children(e).filter { it.tagName == "Reference" }) {
            val key = r.getAttribute("name")
            if (key.isBlank()) throw RenderInvalid("Empty reference name")
            val v = if (visible) property(e, r.getAttribute("source")) else null
            if (v == null && !r.hasAttribute("defaultValue"))
                throw RenderBlocked("Reference $key unavailable")
            refs[key] = v ?: literal(r.getAttribute("defaultValue"))
        }
    }

    internal fun hidden(e: Element) {
        if (e.tagName == "Reference") {
            if (e.hasAttribute("defaultValue"))
                refs[e.getAttribute("name")] = literal(e.getAttribute("defaultValue"))
            return
        }
        children(e).forEach(::hidden)
    }

    internal fun condition(e: Element): Element? {
        val nodes = children(e)
        val exprNodes = nodes.filter { it.tagName == "Expressions" }
        val expressions = exprNodes.flatMap(::children)
        val ex = expressions.associateBy { it.getAttribute("name") }
        val branches = nodes.filter { it.tagName in setOf("Compare", "Default") }
        if (
            exprNodes.size != 1 ||
                nodes.firstOrNull() != exprNodes.firstOrNull() ||
                expressions.isEmpty() ||
                expressions.any {
                    it.tagName != "Expression" || it.getAttribute("name").isBlank()
                } ||
                ex.size != expressions.size ||
                branches.none { it.tagName == "Compare" } ||
                nodes.size != 1 + branches.size ||
                branches.count { it.tagName == "Default" } > 1 ||
                branches.dropLast(1).any { it.tagName == "Default" } ||
                branches.any { children(it).size != 1 }
        )
            throw RenderInvalid("Malformed conditional tree")
        for (b in branches) {
            val yes =
                if (b.tagName == "Default") true
                else {
                    val expr =
                        ex[b.getAttribute("expression")]
                            ?: throw RenderInvalid("Unknown Compare expression")
                    when (val v = eval(expr.textContent.trim())) {
                        is Value.Bool -> v.value
                        is Value.Num -> v.value != 0.0
                        else -> throw RenderInvalid("Condition is not boolean/numeric")
                    }
                }
            if (yes) {
                branches.filter { it !== b }.forEach(::hidden)
                return b
            }
        }
        branches.forEach(::hidden)
        return null
    }

    fun localGraphics(e: Element, g: Graphics2D): Graphics2D {
        applyProperties(e)
        val x = num(e, "x")
        val y = num(e, "y")
        val w = num(e, "width")
        val h = num(e, "height")
        val pX = w * num(e, "pivotX", .5)
        val pY = h * num(e, "pivotY", .5)
        val a = num(e, "angle")
        val sx = num(e, "scaleX", 1.0)
        val sy = num(e, "scaleY", 1.0)
        if (abs(sx) > 1000 || abs(sy) > 1000) throw RenderBlocked("Scaling exceeds render bounds")
        if (w < 0 || h < 0) throw RenderInvalid("Negative geometry")
        return (g.create() as Graphics2D).also {
            it.translate(x, y)
            it.translate(pX, pY)
            it.rotate(Math.toRadians(a))
            it.scale(sx, sy)
            it.translate(-pX, -pY)
        }
    }

    private fun resource(name: String, dirs: Set<String>, ext: Set<String>): Path {
        val clean = name.removePrefix("@drawable/").removePrefix("@font/")
        if (!clean.matches(Regex("[a-zA-Z0-9_]+")))
            throw RenderBlocked("Unsupported resource reference $name")
        val candidates =
            dirs
                .flatMap { d -> ext.map { res.resolve(d).resolve("$clean.$it") } }
                .filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
        if (candidates.size != 1)
            throw RenderBlocked(
                "Resource $name missing or ambiguous: ${candidates.size} candidates"
            )
        val p = candidates.single()
        if (!p.toRealPath().startsWith(res.toRealPath()) || Files.size(p) > 32L * 1024 * 1024)
            throw RenderBlocked("Resource $name exceeds safe path/size limits")
        return p
    }

    fun image(resource: String): BufferedImage? {
        raster[resource]?.let {
            return it
        }
        val p =
            resource(
                resource,
                setOf("drawable", "drawable-nodpi", "drawable-anydpi", "raw"),
                setOf("png", "webp", "jpg", "jpeg", "gif", "xml"),
            )
        val image =
            ImageIO.createImageInputStream(p.toFile()).use { i ->
                if (i == null) throw RenderBlocked("No decoder for $resource")
                val readers = ImageIO.getImageReaders(i)
                if (!readers.hasNext()) throw RenderBlocked("No decoder for $resource")
                val r = readers.next()
                try {
                    r.input = i
                    val w = r.getWidth(0)
                    val h = r.getHeight(0)
                    if (w !in 1..4096 || h !in 1..4096 || w.toLong() * h > 8_000_000)
                        throw RenderBlocked("Image dimensions exceed budget")
                    if (r.getNumImages(true) != 1)
                        throw RenderBlocked("Animated raster requires playback state")
                    r.read(0) ?: throw RenderBlocked("Decode failed for $resource")
                } finally {
                    r.dispose()
                }
            }
        val px = image.width.toLong() * image.height
        while (cachedPixels + px > 16_000_000 && raster.isNotEmpty()) {
            val eldest = raster.entries.iterator().next()
            cachedPixels -= eldest.value.width.toLong() * eldest.value.height
            raster.remove(eldest.key)
        }
        raster[resource] = image
        cachedPixels += px
        return image
    }

    internal fun bitmapFont(family: String): Element =
        bitmapFonts[family]
            ?: throw RenderBlocked("No bitmap font definition for ${family.take(100)}")

    fun font(resource: String, size: Float): Font? {
        if (size !in 1f..4096f) throw RenderBlocked("Font size exceeds bounds")
        val f =
            fonts.getOrPut(resource) {
                if (fonts.size >= 32) throw RenderBlocked("Font cache budget exhausted")
                val p = resource(resource, setOf("font"), setOf("ttf", "otf"))
                Font.createFont(Font.TRUETYPE_FONT, p.toFile())
            }
        return f.deriveFont(size)
    }
}
