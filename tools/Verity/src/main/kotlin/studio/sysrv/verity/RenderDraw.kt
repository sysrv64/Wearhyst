// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.awt.*
import java.awt.geom.*
import kotlin.math.abs
import kotlin.math.min
import org.w3c.dom.Element

/**
 * Local-coordinate WFF vector painter. No hidden fallbacks for unknown shapes/styles. The caller
 * establishes the PartDraw transform and layer composition. Geometry follows Android Developers WFF
 * shape/style documentation, not an OEM renderer.
 */
object RenderDraw {
    internal interface Access {
        fun children(e: Element): List<Element>

        fun prepare(e: Element) {}

        fun attr(e: Element, key: String, default: String = ""): String

        fun num(e: Element, key: String, default: Double = 0.0): Double

        fun color(e: Element, key: String, default: Color = Color.WHITE): Color

        fun issue(e: Element, code: String, message: String, severity: Severity = Severity.BLOCKED)
    }

    fun render(ctx: RenderContext, e: Element, g: Graphics2D) =
        render(
            object : Access {
                override fun children(e: Element) = ctx.children(e)

                override fun prepare(e: Element) {
                    ctx.applyProperties(e)
                    ctx.references(e, true)
                }

                override fun attr(e: Element, key: String, default: String) =
                    ctx.attr(e, key, default)

                override fun num(e: Element, key: String, default: Double) =
                    ctx.num(e, key, default)

                override fun color(e: Element, key: String, default: Color) =
                    ctx.color(e, key, default)

                override fun issue(e: Element, code: String, message: String, severity: Severity) {
                    ctx.issue(e, code, message, severity)
                }
            },
            e,
            g,
        )

    private val controls = setOf("Transform", "Variant", "Reference")

    private class Invalid(message: String) : IllegalArgumentException(message)

    private fun bounded(v: Double): Double {
        if (!v.isFinite() || abs(v) > 1e7)
            throw Invalid("Drawing coordinate out of supported bounds: $v")
        return v
    }

    internal fun render(a: Access, part: Element, g: Graphics2D) {
        for (shape in a.children(part)) {
            if (shape.tagName in controls) continue
            val child = g.create() as Graphics2D
            child.setRenderingHint(
                RenderingHints.KEY_STROKE_CONTROL,
                RenderingHints.VALUE_STROKE_PURE,
            )
            try {
                paint(a, shape, child)
            } catch (e: RenderBlocked) {
                a.issue(shape, "RENDER_DRAW_BLOCKED", e.message ?: "Unmodelled drawing state")
            } catch (e: RenderInvalid) {
                a.issue(
                    shape,
                    "RENDER_DRAW_INVALID",
                    e.message ?: "Invalid drawing state",
                    Severity.ERROR,
                )
            } catch (e: IllegalArgumentException) {
                a.issue(
                    shape,
                    "RENDER_DRAW_INVALID",
                    e.message ?: "Invalid geometry/style",
                    Severity.ERROR,
                )
            } finally {
                child.dispose()
            }
        }
    }

    private fun paint(a: Access, e: Element, g: Graphics2D) {
        a.prepare(e)
        fun n(k: String) = bounded(a.num(e, k))
        val geometry: Shape =
            when (e.tagName) {
                "Line" -> Line2D.Double(n("startX"), n("startY"), n("endX"), n("endY"))
                "Ellipse",
                "Rectangle",
                "RoundRectangle" -> {
                    val (x, y, w, h) = listOf(n("x"), n("y"), n("width"), n("height"))
                    if (w < 0 || h < 0) throw Invalid("Negative shape dimensions")
                    when (e.tagName) {
                        "Ellipse" -> Ellipse2D.Double(x, y, w, h)
                        "Rectangle" -> Rectangle2D.Double(x, y, w, h)
                        else -> {
                            val rx = n("cornerRadiusX")
                            val ry = n("cornerRadiusY")
                            if (rx < 0 || ry < 0) throw Invalid("Negative corner radii")
                            RoundRectangle2D.Double(
                                x,
                                y,
                                w,
                                h,
                                2 * min(rx, w / 2),
                                2 * min(ry, h / 2),
                            )
                        }
                    }
                }
                "Arc" -> {
                    val w = n("width")
                    val h = n("height")
                    if (w < 0 || h < 0) throw Invalid("Negative arc dimensions")
                    val start = n("startAngle")
                    val end = n("endAngle")
                    val direction = a.attr(e, "direction", "CLOCKWISE")
                    val sweep = arcSweep(start, end, direction)
                    // WFF zero is twelve o'clock, positive clockwise. Java2D zero is
                    // three o'clock, positive counterclockwise; invert and offset.
                    Arc2D.Double(
                        n("centerX") - w / 2,
                        n("centerY") - h / 2,
                        w,
                        h,
                        90.0 - start,
                        -sweep,
                        Arc2D.OPEN,
                    )
                }
                else -> {
                    a.issue(
                        e,
                        "RENDER_DRAW_UNSUPPORTED",
                        "Unsupported vector primitive " + e.tagName,
                    )
                    return
                }
            }
        val children = a.children(e).filter { it.tagName !in controls }
        if (children.size != 1 || children.single().tagName !in setOf("Fill", "Stroke")) {
            a.issue(
                e,
                "RENDER_DRAW_STYLE_UNSUPPORTED",
                "Expected exactly one supported Fill/Stroke; got " + children.map { it.tagName },
            )
            return
        }
        val style = children.single()
        if (style.tagName == "Fill" && e.tagName in setOf("Line", "Arc")) {
            a.issue(
                style,
                "RENDER_DRAW_STYLE_INVALID",
                "Line and Arc require Stroke",
                Severity.ERROR,
            )
            return
        }
        val paint = paintStyle(a, style) ?: return
        g.paint = paint
        when (style.tagName) {
            "Fill" -> g.fill(geometry)
            "Stroke" -> {
                val thickness = bounded(a.num(style, "thickness"))
                if (thickness < 0.0) throw Invalid("Negative stroke thickness")
                if (thickness == 0.0) {
                    a.issue(
                        style,
                        "RENDER_ZERO_STROKE",
                        "Zero-width stroke semantics are device-dependent",
                    )
                    return
                }
                val cap =
                    when (a.attr(style, "cap", "BUTT")) {
                        "BUTT" -> BasicStroke.CAP_BUTT
                        "ROUND" -> BasicStroke.CAP_ROUND
                        "SQUARE" -> BasicStroke.CAP_SQUARE
                        else -> throw Invalid("Unsupported stroke cap")
                    }
                val join =
                    when (a.attr(style, "join", "MITER")) {
                        "MITER" -> BasicStroke.JOIN_MITER
                        "ROUND" -> BasicStroke.JOIN_ROUND
                        "BEVEL" -> BasicStroke.JOIN_BEVEL
                        else -> throw Invalid("Unsupported stroke join")
                    }
                val intervals = a.attr(style, "dashIntervals").trim()
                val dash =
                    if (intervals.isBlank()) null
                    else
                        intervals
                            .split(Regex("\\s+"))
                            .map {
                                it.toFloatOrNull()?.takeIf { x -> x.isFinite() && x > 0f }
                                    ?: throw Invalid("Invalid dash interval")
                            }
                            .toFloatArray()
                            .also {
                                if (it.size !in 2..256 || it.size % 2 != 0)
                                    throw Invalid("Expected bounded, even dash intervals")
                            }
                val phase =
                    if (dash == null) 0f
                    else {
                        val sum = dash.sum()
                        if (!sum.isFinite() || sum <= 0f) throw Invalid("Invalid dash period")
                        val d = bounded(a.num(style, "dashPhase")).toFloat()
                        ((d % sum) + sum) % sum
                    }
                g.stroke = BasicStroke(thickness.toFloat(), cap, join, 4f, dash, phase)
                g.draw(geometry)
            }
        }
    }

    /** Distinguish empty (equal endpoints) and whole-turn arcs. */
    internal fun arcSweep(start: Double, end: Double, direction: String): Double {
        val signed =
            when (direction) {
                "CLOCKWISE" -> end - start
                "COUNTER_CLOCKWISE" -> start - end
                else -> throw Invalid("Unsupported arc direction $direction")
            }
        if (signed == 0.0) return 0.0
        if (abs(signed) >= 360.0) return if (direction == "CLOCKWISE") 360.0 else -360.0
        val sweep = (signed % 360.0 + 360.0) % 360.0
        return if (direction == "CLOCKWISE") sweep else -sweep
    }

    private fun paintStyle(a: Access, style: Element): Paint? {
        a.prepare(style)
        val base = a.color(style, "color")
        val grad = a.children(style).filter { it.tagName !in controls }
        if (grad.isEmpty()) return base
        if (grad.size != 1 || grad.single().tagName !in setOf("LinearGradient", "RadialGradient")) {
            a.issue(
                style,
                "RENDER_GRADIENT_UNSUPPORTED",
                "Unsupported/multiple gradient styles " + grad.map { it.tagName },
            )
            return null
        }
        val e = grad.single()
        a.prepare(e)
        val tokens = a.attr(e, "colors").trim().split(Regex("\\s+"))
        if (tokens.size !in 2..256) throw Invalid("Gradient requires 2–256 colors")
        val colors =
            tokens
                .map { raw ->
                    if (!raw.matches(Regex("#(?:[0-9a-fA-F]{6}|[0-9a-fA-F]{8})"))) {
                        a.issue(e, "RENDER_GRADIENT_COLOR", "Unsupported gradient color $raw")
                        return null
                    }
                    val c =
                        Color(
                            (raw.drop(1).toLong(16) or if (raw.length == 7) 0xff000000 else 0)
                                .toInt(),
                            true,
                        )
                    // Shader supplies color, paint alpha modulates shader opacity.
                    Color(c.red, c.green, c.blue, (c.alpha * base.alpha + 127) / 255)
                }
                .toTypedArray()
        val rawPos = a.attr(e, "positions").trim()
        val pos =
            if (rawPos.isBlank()) FloatArray(colors.size) { it.toFloat() / (colors.size - 1) }
            else
                rawPos
                    .split(Regex("\\s+"))
                    .map {
                        it.toFloatOrNull()?.takeIf { p -> p.isFinite() && p in 0f..1f }
                            ?: throw Invalid("Invalid gradient stop")
                    }
                    .toFloatArray()
        if (pos.size != colors.size) throw Invalid("Gradient colors and stop count differ")
        // Java2D cannot represent discontinuous duplicate stops exactly.
        if ((1 until pos.size).any { pos[it] <= pos[it - 1] }) {
            a.issue(
                e,
                "RENDER_GRADIENT_STOPS",
                "Gradient stops are not strictly increasing; abrupt stops unmodelled",
            )
            return null
        }
        fun n(k: String) = bounded(a.num(e, k))
        return when (e.tagName) {
            "LinearGradient" -> {
                val start = Point2D.Double(n("startX"), n("startY"))
                val end = Point2D.Double(n("endX"), n("endY"))
                if (start == end) {
                    a.issue(e, "RENDER_GRADIENT_DEGENERATE", "Zero-length gradient line")
                    null
                } else LinearGradientPaint(start, end, pos, colors)
            }
            "RadialGradient" -> {
                val radius = n("radius")
                if (radius <= 0.0) {
                    a.issue(e, "RENDER_GRADIENT_DEGENERATE", "Non-positive radial radius")
                    null
                } else
                    RadialGradientPaint(
                        Point2D.Double(n("centerX"), n("centerY")),
                        radius.toFloat(),
                        pos,
                        colors,
                    )
            }
            else -> error("unreachable")
        }
    }
}
