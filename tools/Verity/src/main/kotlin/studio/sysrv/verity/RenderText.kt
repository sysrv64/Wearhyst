// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.awt.AlphaComposite
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.font.TextAttribute
import java.awt.font.TextLayout
import java.awt.geom.AffineTransform
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.time.LocalTime
import java.util.Locale
import kotlin.math.min
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * WFF text layout on a host graphics surface. Semantics from Android Developers WFF Text, Font,
 * Template and TimeText references. Java2D metrics/rasterization are deliberately not claimed
 * identical to Android Skia.
 */
object RenderText {
    private val conversion = Regex("%([0-9]{0,3})(?:\\.([0-9]{1,2}))?([sdfeEgG%])")
    private const val MAX_TEXT = 4096

    /** The catalogue uses a bounded, sequential printf subset; unsupported syntax is rejected. */
    internal fun template(pattern: String, values: List<Value>): String {
        require(pattern.length <= MAX_TEXT && values.size <= 128) { "Template budget exceeded" }
        val result = StringBuilder()
        var next = 0
        var index = 0
        while (index < pattern.length) {
            if (pattern[index] != '%') {
                result.append(pattern[index++])
                continue
            }
            val m = conversion.matchAt(pattern, index) ?: error("Unsupported template conversion")
            val width = m.groupValues[1].toIntOrNull() ?: 0
            val precision = m.groupValues[2].toIntOrNull()
            require(width <= 128 && (precision ?: 0) <= 24) {
                "Template width/precision exceeds budget"
            }
            val token = m.value
            val kind = m.groupValues[3].single()
            index += token.length
            if (kind == '%') {
                require(token == "%%")
                result.append('%')
                continue
            }
            require(next < values.size) { "Template requires more parameters" }
            val value = values[next++]
            val arg: Any =
                when (kind) {
                    's' ->
                        when (value) {
                            is Value.Str -> value.value
                            is Value.Num -> {
                                require(value.value.isFinite())
                                if (value.value == value.value.toLong().toDouble())
                                    value.value.toLong().toString()
                                else value.value.toString()
                            }
                            is Value.Bool -> value.value.toString()
                            Value.Null -> error("Missing template value")
                        }
                    'd' -> {
                        val n =
                            (value as? Value.Num)?.value
                                ?: error("Integer conversion requires a number")
                        require(
                            n.isFinite() &&
                                n >= Long.MIN_VALUE.toDouble() &&
                                n < Long.MAX_VALUE.toDouble()
                        ) {
                            "Invalid integer template value"
                        }
                        n.toLong()
                    }
                    else ->
                        (value as? Value.Num)?.value?.takeIf { it.isFinite() }
                            ?: error("Float conversion requires a finite number")
                }
            result.append(String.format(Locale.ROOT, token, arg))
            require(result.length <= MAX_TEXT) { "Formatted text budget exceeded" }
        }
        require(next == values.size) { "Unused template arguments" }
        return result.toString()
    }

    /** WFF digit selectors are part of its time syntax, not Java date pattern letters. */
    internal fun clock(format: String, time: LocalTime, is24Hour: Boolean): String {
        val h = if (is24Hour) time.hour else ((time.hour + 11) % 12 + 1)
        val m = time.minute
        val s = time.second
        val hh = "%02d".format(Locale.ROOT, h)
        val mm = "%02d".format(Locale.ROOT, m)
        val ss = "%02d".format(Locale.ROOT, s)
        val tokens =
            linkedMapOf(
                "hh_10" to hh.substring(0, 1),
                "hh_1" to hh.substring(1),
                "mm_10" to mm.substring(0, 1),
                "mm_1" to mm.substring(1),
                "ss_10" to ss.substring(0, 1),
                "ss_1" to ss.substring(1),
                "hh" to hh,
                "mm" to mm,
                "ss" to ss,
                "h" to h.toString(),
                "m" to m.toString(),
                "s" to s.toString(),
            )
        require(format.length in 1..128)
        val out = StringBuilder()
        var i = 0
        while (i < format.length) {
            val tok = tokens.keys.firstOrNull { format.startsWith(it, i) }
            if (tok != null) {
                out.append(tokens.getValue(tok))
                i += tok.length
            } else {
                require(format[i] in " :.-") { "Unsupported TimeText format token at $i" }
                out.append(format[i++])
            }
        }
        return out.toString()
    }

    fun render(ctx: RenderContext, e: Element, g: Graphics2D) {
        when (e.tagName) {
            "DigitalClock" ->
                for (child in ctx.children(e)) {
                    when (child.tagName) {
                        "TimeText" -> {
                            val cg = ctx.localGraphics(child, g)
                            if (
                                ctx.num(child, "alpha", 255.0) != 255.0 ||
                                    ctx.attr(child, "tintColor", "").isNotBlank()
                            ) {
                                ctx.issue(
                                    child,
                                    "RENDER_CLOCK_COMPOSITING",
                                    "TimeText child alpha/tint requires a local composition surface",
                                )
                            }
                            try {
                                render(ctx, child, cg)
                            } finally {
                                cg.dispose()
                            }
                        }
                        "Transform",
                        "Variant",
                        "Reference" -> Unit
                        else ->
                            ctx.issue(
                                child,
                                "RENDER_CLOCK_CHILD",
                                "Unsupported DigitalClock child ${child.tagName}",
                            )
                    }
                }
            "PartText" -> {
                val parts =
                    ctx.children(e).filter { it.tagName == "Text" || it.tagName == "TextCircular" }
                if (parts.size != 1 || parts.first().tagName != "Text") {
                    ctx.issue(
                        e,
                        "RENDER_TEXT_LAYOUT",
                        "Expected one plain Text layout; circular or malformed layout unsupported",
                    )
                    return
                }
                renderLayout(ctx, e, parts.single(), g, null)
            }
            "TimeText" -> {
                val time =
                    try {
                        val is24 =
                            when (ctx.attr(e, "hourFormat", "SYNC_TO_DEVICE")) {
                                "24" -> true
                                "12" -> false
                                "SYNC_TO_DEVICE" ->
                                    (ctx.resolve("IS_24_HOUR_MODE") as? Value.Bool)?.value
                                        ?: error("Missing hour mode")
                                else -> error("Unknown hourFormat")
                            }
                        clock(ctx.attr(e, "format"), ctx.localDateTime.toLocalTime(), is24)
                    } catch (x: Exception) {
                        ctx.issue(
                            e,
                            "RENDER_TIME_FORMAT",
                            x.message ?: "Unavailable TimeText format",
                        )
                        return
                    }
                renderLayout(ctx, e, e, g, time)
            }
            else -> ctx.issue(e, "RENDER_TEXT_UNSUPPORTED", "Unsupported text element ${e.tagName}")
        }
    }

    private fun rawText(e: Element): String =
        (0 until e.childNodes.length)
            .map { e.childNodes.item(it) }
            .filter { it.nodeType == Node.TEXT_NODE || it.nodeType == Node.CDATA_SECTION_NODE }
            .joinToString("") { it.nodeValue }
            .trim()

    private fun content(ctx: RenderContext, e: Element): String {
        val out = StringBuilder()
        for (i in 0 until e.childNodes.length) {
            val node = e.childNodes.item(i)
            when (node.nodeType) {
                Node.TEXT_NODE,
                Node.CDATA_SECTION_NODE -> out.append(node.nodeValue)
                Node.ELEMENT_NODE -> {
                    val child = node as Element
                    when (child.tagName) {
                        "Template" ->
                            out.append(
                                template(
                                    rawText(child),
                                    ctx.children(child)
                                        .filter { it.tagName == "Parameter" }
                                        .map { ctx.eval(it.getAttribute("expression")) },
                                )
                            )
                        "Upper" -> out.append(content(ctx, child).uppercase(Locale.ROOT))
                        "Lower" -> out.append(content(ctx, child).lowercase(Locale.ROOT))
                        "Transform",
                        "Variant",
                        "Reference" -> Unit
                        else -> error("Unsupported font content/effect ${child.tagName}")
                    }
                }
            }
            require(out.length <= MAX_TEXT) { "Text content budget exceeded" }
        }
        val result = out.toString().trim()
        require(!result.matches(Regex("""@(?:[a-z]+/)?[A-Za-z0-9_]+"""))) {
            "Android string-resource text needs explicit locale/resource resolution"
        }
        return result
    }

    private fun renderLayout(
        ctx: RenderContext,
        part: Element,
        text: Element,
        g: Graphics2D,
        time: String?,
    ) {
        val fonts = ctx.children(text).filter { it.tagName == "Font" || it.tagName == "BitmapFont" }
        if (fonts.size != 1) {
            ctx.issue(
                text,
                "RENDER_FONT_LAYOUT",
                "Multiple font runs need additional shaping",
            )
            return
        }
        val f = fonts.single()
        ctx.applyProperties(f)
        ctx.references(f, true)
        val width = ctx.num(part, "width")
        val height = ctx.num(part, "height")
        val size = ctx.num(f, "size")
        if (
            !(width > 0 &&
                height > 0 &&
                size > 0 &&
                width <= 8192 &&
                height <= 8192 &&
                size <= 2048)
        ) {
            ctx.issue(
                f,
                "RENDER_TEXT_BOUNDS",
                "Invalid or oversized text dimensions",
                Severity.ERROR,
            )
            return
        }
        if (f.tagName == "BitmapFont") {
            renderBitmapLine(ctx, part, text, f, g, time)
            return
        }
        val source = ctx.attr(f, "family", "SYNC_TO_DEVICE")
        val font =
            if (source == "SYNC_TO_DEVICE") {
                Font(Font.SANS_SERIF, Font.PLAIN, 1).deriveFont(size.toFloat())
            } else
                ctx.font(source, size.toFloat())
                    ?: run {
                        ctx.issue(
                            f,
                            "RENDER_FONT_MISSING",
                            "No decoded font for ${source.take(100)}",
                        )
                        return
                    }
        if (source == "SYNC_TO_DEVICE")
            ctx.issue(
                f,
                "RENDER_DEVICE_FONT",
                "Device-selected font cannot be proved by host rendering",
            )
        val weight =
            when (ctx.attr(f, "weight", "NORMAL")) {
                "THIN",
                "ULTRA_LIGHT",
                "EXTRA_LIGHT" -> TextAttribute.WEIGHT_EXTRA_LIGHT
                "LIGHT" -> TextAttribute.WEIGHT_LIGHT
                "NORMAL",
                "REGULAR" -> TextAttribute.WEIGHT_REGULAR
                "MEDIUM" -> TextAttribute.WEIGHT_MEDIUM
                "SEMIBOLD",
                "SEMI_BOLD" -> TextAttribute.WEIGHT_SEMIBOLD
                "BOLD" -> TextAttribute.WEIGHT_BOLD
                "ULTRA_BOLD",
                "EXTRA_BOLD" -> TextAttribute.WEIGHT_EXTRABOLD
                "BLACK",
                "EXTRA_BLACK" -> TextAttribute.WEIGHT_ULTRABOLD
                else -> {
                    ctx.issue(f, "RENDER_FONT_WEIGHT", "Unsupported Font weight")
                    return
                }
            }
        if (ctx.attr(f, "width", "NORMAL") != "NORMAL") {
            ctx.issue(f, "RENDER_FONT_WIDTH", "Font width family variant unsupported")
            return
        }
        if (
            f.hasAttribute("weight") &&
                source != "SYNC_TO_DEVICE" &&
                ctx.attr(f, "weight", "NORMAL") != "NORMAL"
        )
            ctx.issue(
                f,
                "RENDER_FONT_WEIGHT_MATCH",
                "Host derived font weight may differ from Android family variant",
            )
        val spacing = ctx.num(f, "letterSpacing")
        if (!spacing.isFinite() || spacing !in -1.0..2.0) {
            ctx.issue(f, "RENDER_TEXT_SPACING", "Unsupported letter spacing")
            return
        }
        val style = ctx.attr(f, "slant", "NORMAL")
        if (style !in setOf("NORMAL", "ITALIC")) {
            ctx.issue(f, "RENDER_FONT_SLANT", "Unsupported slant")
            return
        }
        // Preserve an explicitly loaded file's authored weight unless a weight was requested.
        val attrs = mutableMapOf<TextAttribute, Any>(TextAttribute.TRACKING to spacing.toFloat())
        if (f.hasAttribute("weight") || source == "SYNC_TO_DEVICE")
            attrs[TextAttribute.WEIGHT] = weight
        if (style == "ITALIC") attrs[TextAttribute.POSTURE] = TextAttribute.POSTURE_OBLIQUE
        val value =
            try {
                time ?: content(ctx, f)
            } catch (x: Exception) {
                ctx.issue(f, "RENDER_TEMPLATE", x.message ?: "Unavailable formatted text")
                return
            }
        if (value.isEmpty()) return
        if (font.canDisplayUpTo(value) != -1) {
            ctx.issue(f, "RENDER_MISSING_GLYPH", "Selected font lacks a required glyph")
            return
        }
        if (value.contains('\n') || ctx.attr(text, "maxLines", "1") != "1") {
            ctx.issue(
                text,
                "RENDER_MULTILINE",
                "Multiline shaping is not implemented; no single-line substitute",
            )
            return
        }
        val align = ctx.attr(text, "align", if (time == null) "CENTER" else "START")
        val vertical = ctx.attr(text, "verticalAlign", "CENTER")
        val auto = ctx.attr(text, "isAutoSize", "FALSE").equals("TRUE", true)
        val ellipsis = ctx.attr(text, "ellipsis", "FALSE").equals("TRUE", true)
        val minSize = ctx.num(f, "minSize", 12.0).coerceIn(min(size, 1.0), size)
        val color = ctx.color(f, "color", Color.WHITE)
        try {
            val info =
                paintLine(
                    g,
                    value,
                    font.deriveFont(attrs),
                    size.toFloat(),
                    width,
                    height,
                    align,
                    vertical,
                    auto,
                    ellipsis,
                    minSize.toFloat(),
                    color,
                )
            if (info.clipped)
                ctx.issue(
                    part,
                    "RENDER_TEXT_CLIPPED",
                    "Host text bounds extend past containing box",
                    Severity.WARNING,
                )
        } catch (x: Exception) {
            ctx.issue(text, "RENDER_TEXT_PAINT", x.message ?: "Text layout unavailable")
        }
    }

    /**
     * Restricted, deterministic host model for bitmap text at its authored pixel size. Complete
     * Word matches take precedence over individual characters. We deliberately block ambiguous
     * mixed word runs, auto-fit, baselines and scaled fonts until the platform's layout rules are
     * verified. A host raster remains distinct from OEM proof.
     */
    private fun renderBitmapLine(
        ctx: RenderContext,
        part: Element,
        text: Element,
        font: Element,
        g: Graphics2D,
        time: String?,
    ) {
        data class Glyph(val resource: String, val width: Int, val height: Int)
        try {
            val value = time ?: content(ctx, font)
            if (value.isEmpty()) return
            require(value.length <= 128 && '\n' !in value) {
                "Bitmap text exceeds single-run budget"
            }
            if (
                ctx.attr(text, "maxLines", "1") != "1" ||
                    ctx.attr(text, "isAutoSize", "FALSE").equals("TRUE", true) ||
                    ctx.attr(text, "ellipsis", "FALSE").equals("TRUE", true)
            )
                throw RenderBlocked("Bitmap multiline or auto-fit needs platform layout proof")
            val family = ctx.bitmapFont(ctx.attr(font, "family"))
            val definitions = ctx.children(family)
            if (definitions.size !in 1..4096)
                throw RenderBlocked("Bitmap glyph count exceeds budget")
            val chars = mutableMapOf<String, Glyph>()
            val words = mutableMapOf<String, Glyph>()
            for (e in definitions) {
                val name = e.getAttribute("name")
                val resource = e.getAttribute("resource")
                val w =
                    e.getAttribute("width").toIntOrNull()
                        ?: throw RenderInvalid("Invalid glyph width")
                val h =
                    e.getAttribute("height").toIntOrNull()
                        ?: throw RenderInvalid("Invalid glyph height")
                if (
                    name.isEmpty() ||
                        resource.isEmpty() ||
                        w !in 1..4096 ||
                        h !in 1..4096 ||
                        w.toLong() * h > 8_000_000
                )
                    throw RenderInvalid("Invalid bitmap glyph definition")
                val target =
                    when (e.tagName) {
                        "Character" -> {
                            if (name.codePointCount(0, name.length) != 1)
                                throw RenderInvalid("Character must name one Unicode code point")
                            chars
                        }
                        "Word" -> words
                        else -> throw RenderInvalid("Unknown bitmap glyph type")
                    }
                if (target.put(name, Glyph(resource, w, h)) != null)
                    throw RenderInvalid("Duplicate bitmap glyph name")
            }
            val run =
                words[value]?.let(::listOf)
                    ?: run {
                        if (words.keys.any { it in value })
                            throw RenderBlocked(
                                "Mixed bitmap Word/Character tokenization is ambiguous"
                            )
                        value.codePoints().toArray().map {
                            val key = String(Character.toChars(it))
                            chars[key]
                                ?: throw RenderBlocked("Missing bitmap glyph for ${key.take(16)}")
                        }
                    }
            val size = ctx.num(font, "size")
            if (run.any { it.height.toDouble() != size })
                throw RenderBlocked("Bitmap font scaling or differing glyph heights not proved")
            val width = ctx.num(part, "width")
            val height = ctx.num(part, "height")
            val runWidth = run.sumOf { it.width }.toDouble()
            val runHeight = run.maxOf { it.height }.toDouble()
            if (runWidth > width || runHeight > height)
                throw RenderBlocked("Bitmap text exceeds fixed layout bounds")
            var x =
                when (ctx.attr(text, "align", if (time == null) "CENTER" else "START")) {
                    "START" -> 0.0
                    "CENTER" -> (width - runWidth) / 2.0
                    "END" -> width - runWidth
                    else -> throw RenderBlocked("Unsupported bitmap alignment")
                }
            val y =
                when (ctx.attr(text, "verticalAlign", "CENTER")) {
                    "TOP" -> 0.0
                    "CENTER" -> (height - runHeight) / 2.0
                    "BOTTOM" -> height - runHeight
                    else -> throw RenderBlocked("Bitmap baseline alignment not proved")
                }
            val tint = if (ctx.hasProperty(font, "color")) ctx.color(font, "color") else null
            val local = g.create() as Graphics2D
            try {
                local.clip(Rectangle2D.Double(0.0, 0.0, width, height))
                var pixels = 0L
                for (glyph in run) {
                    val image =
                        ctx.image(glyph.resource) ?: throw RenderBlocked("Missing bitmap asset")
                    if (
                        image.width % glyph.width != 0 ||
                            image.height % glyph.height != 0 ||
                            image.width / glyph.width != image.height / glyph.height
                    )
                        throw RenderBlocked(
                            "Bitmap resource has non-uniform authored pixel density"
                        )
                    pixels += image.width.toLong() * image.height
                    if (pixels > 16_000_000)
                        throw RenderBlocked("Bitmap text pixel budget exceeded")
                    val drawable =
                        if (tint == null) image
                        else {
                            val colored =
                                BufferedImage(
                                    image.width,
                                    image.height,
                                    BufferedImage.TYPE_INT_ARGB,
                                )
                            val cg = colored.createGraphics()
                            try {
                                cg.drawImage(image, 0, 0, null)
                                cg.composite = AlphaComposite.SrcIn
                                cg.color = tint
                                cg.fillRect(0, 0, image.width, image.height)
                            } finally {
                                cg.dispose()
                            }
                            colored
                        }
                    local.setRenderingHint(
                        RenderingHints.KEY_INTERPOLATION,
                        RenderingHints.VALUE_INTERPOLATION_BILINEAR,
                    )
                    val transform = AffineTransform.getTranslateInstance(x, y)
                    transform.scale(
                        glyph.width.toDouble() / drawable.width,
                        glyph.height.toDouble() / drawable.height,
                    )
                    local.drawImage(drawable, transform, null)
                    x += glyph.width
                }
            } finally {
                local.dispose()
            }
        } catch (e: Exception) {
            ctx.issue(
                font,
                "RENDER_BITMAP_FONT",
                e.message ?: "Bitmap font unavailable",
                if (e is RenderInvalid) Severity.ERROR else Severity.BLOCKED,
            )
        }
    }

    internal data class LineInfo(
        val rendered: String,
        val fontSize: Float,
        val x: Float,
        val baseline: Float,
        val clipped: Boolean,
    )

    internal fun paintLine(
        g: Graphics2D,
        text: String,
        font: Font,
        size: Float,
        width: Double,
        height: Double,
        align: String,
        vertical: String,
        auto: Boolean,
        ellipsis: Boolean,
        minSize: Float,
        color: Color,
    ): LineInfo {
        require(
            text.isNotEmpty() &&
                text.length <= MAX_TEXT &&
                width > 0 &&
                height > 0 &&
                size > 0 &&
                minSize in 0.01f..size
        )
        require(
            align in setOf("START", "CENTER", "END") &&
                vertical in setOf("TOP", "BOTTOM", "CENTER", "CENTER_ON_BASELINE")
        )
        val cg = g.create() as Graphics2D
        try {
            cg.setRenderingHint(
                RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON,
            )
            cg.setRenderingHint(
                RenderingHints.KEY_FRACTIONALMETRICS,
                RenderingHints.VALUE_FRACTIONALMETRICS_ON,
            )
            cg.color = color
            cg.clip(Rectangle2D.Double(0.0, 0.0, width, height))
            var fs = size
            fun layout(s: String, p: Float) =
                TextLayout(s, font.deriveFont(p), cg.fontRenderContext)
            fun fits(l: TextLayout) = l.advance <= width && l.ascent + l.descent <= height
            var actual = text
            var lay = layout(actual, fs)
            if (auto && !fits(lay)) {
                var lo = minSize
                var hi = size
                repeat(18) {
                    val mid = (lo + hi) / 2
                    if (fits(layout(actual, mid))) lo = mid else hi = mid
                }
                fs = lo
                lay = layout(actual, fs)
            }
            if (ellipsis && lay.advance > width) {
                val suffix = "…"
                var lo = 0
                var hi = text.codePointCount(0, text.length)
                while (lo < hi) {
                    val mid = (lo + hi + 1) / 2
                    val candidate = text.substring(0, text.offsetByCodePoints(0, mid)) + suffix
                    if (layout(candidate, fs).advance <= width) lo = mid else hi = mid - 1
                }
                actual = text.substring(0, text.offsetByCodePoints(0, lo)) + suffix
                lay = layout(actual, fs)
            }
            val x =
                when (align) {
                    "CENTER" -> (width - lay.advance) / 2
                    "START" -> if (lay.isLeftToRight) 0.0 else width - lay.advance
                    else -> if (lay.isLeftToRight) width - lay.advance else 0.0
                }.toFloat()
            val baseline =
                when (vertical) {
                    "TOP" -> lay.ascent.toDouble()
                    "BOTTOM" -> height - lay.descent
                    "CENTER_ON_BASELINE" -> height / 2
                    else -> (height + lay.ascent - lay.descent) / 2
                }.toFloat()
            val b = lay.bounds
            val clipped =
                x + b.minX < -0.5 ||
                    x + b.maxX > width + 0.5 ||
                    baseline + b.minY < -0.5 ||
                    baseline + b.maxY > height + 0.5
            lay.draw(cg, x, baseline)
            return LineInfo(actual, fs, x, baseline, clipped)
        } finally {
            cg.dispose()
        }
    }
}
