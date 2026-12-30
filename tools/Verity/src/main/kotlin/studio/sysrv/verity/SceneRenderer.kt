// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.awt.AlphaComposite
import java.awt.Color
import java.awt.Composite
import java.awt.CompositeContext
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.geom.Ellipse2D
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.awt.image.ColorModel
import java.awt.image.Raster
import java.awt.image.WritableRaster
import java.io.ByteArrayInputStream
import java.nio.file.Path
import java.time.ZoneId
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.*
import org.w3c.dom.Element

/**
 * Bounded host reference renderer. Unsupported device properties are explicit diagnostics. A raster
 * with BLOCKED findings is partial evidence, not a pass.
 */
object SceneRenderer {
    private const val MAX_XML = 16 * 1024 * 1024
    private const val MAX_NODES = 80_000
    private const val MAX_DEPTH = 96
    private val nonPaint =
        setOf(
            "Transform",
            "Variant",
            "Reference",
            "Localization",
            "ScreenReader",
            "Launch",
            "DefaultProviderPolicy",
            "BoundingBox",
            "BoundingRoundBox",
        )

    fun render(xml: ByteArray, res: Path, fixture: RenderFixture = RenderFixture()): RenderResult {
        if (fixture.surface !in setOf("LIVE", "PICKER_PREVIEW"))
            return RenderResult(
                null,
                listOf(
                    Finding(Severity.BLOCKED, "RENDER_SURFACE", "/", "Unsupported render surface")
                ),
                emptyList(),
            )
        if (
            xml.size > MAX_XML ||
                fixture.width !in 32..2048 ||
                fixture.height !in 32..2048 ||
                fixture.width.toLong() * fixture.height > 4_194_304
        )
            return RenderResult(
                null,
                listOf(
                    Finding(Severity.BLOCKED, "RENDER_BUDGET", "/", "XML/viewport exceeds bounds")
                ),
                emptyList(),
            )
        val issues = linkedMapOf<String, Finding>()
        var ctx: RenderContext? = null
        var output: BufferedImage? = null
        try {
            val f = DocumentBuilderFactory.newInstance()
            f.isNamespaceAware = true
            f.isExpandEntityReferences = false
            f.isXIncludeAware = false
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            f.setFeature("http://xml.org/sax/features/external-general-entities", false)
            f.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
            val root = f.newDocumentBuilder().parse(ByteArrayInputStream(xml)).documentElement
            if (root.tagName != "WatchFace") throw RenderInvalid("Expected WatchFace")
            val queue = ArrayDeque<Pair<Element, Int>>()
            queue.add(root to 0)
            var count = 0
            val referenceNames = mutableSetOf<String>()
            while (queue.isNotEmpty()) {
                val (e, d) = queue.removeLast()
                if (++count > MAX_NODES || d > MAX_DEPTH)
                    throw RenderBlocked("XML node/depth budget")
                if (e.tagName == "Reference" && !referenceNames.add(e.getAttribute("name")))
                    throw RenderInvalid("Duplicate reference ${e.getAttribute("name")}")
                for (i in 0 until e.childNodes.length) (e.childNodes.item(i) as? Element)?.let {
                    queue.add(it to d + 1)
                }
            }
            val c = RenderContext(res, fixture, root, issues)
            ctx = c
            val w = c.num(root, "width")
            val h = c.num(root, "height")
            if (w <= 0 || h <= 0) throw RenderInvalid("Invalid canvas")
            val scene =
                c.children(root).singleOrNull { it.tagName == "Scene" }
                    ?: throw RenderInvalid("Exactly one Scene required")
            val im = BufferedImage(fixture.width, fixture.height, BufferedImage.TYPE_INT_ARGB)
            output = im
            val g = im.createGraphics()
            try {
                configure(g)
                g.clip(
                    Ellipse2D.Double(0.0, 0.0, fixture.width.toDouble(), fixture.height.toDouble())
                )
                if (abs(fixture.width / w - fixture.height / h) > 1e-9)
                    c.issue(
                        root,
                        "RENDER_ASPECT_RATIO",
                        "Nonuniform viewport scaling is a host approximation",
                    )
                g.scale(fixture.width / w, fixture.height / h)
                when (c.attr(root, "clipShape", "NONE")) {
                    "NONE",
                    "CIRCLE" -> Unit // physical round viewport, plus any authored circle
                    "RECTANGLE" -> {
                        val rx = c.num(root, "cornerRadiusX")
                        val ry = c.num(root, "cornerRadiusY")
                        if (rx < 0 || ry < 0) throw RenderInvalid("Negative clip radius")
                        g.clip(RoundRectangle2D.Double(0.0, 0.0, w, h, rx * 2, ry * 2))
                    }
                    else -> c.issue(root, "RENDER_CLIP_SHAPE", "Unsupported authored clip shape")
                }
                g.color = c.color(scene, "backgroundColor", Color.BLACK)
                g.fill(Rectangle2D.Double(0.0, 0.0, w, h))
                val r = Painter(c)
                r.paint(scene, g, 0)
                if (c.events.isEmpty())
                    c.issue(
                        scene,
                        "RENDER_EMPTY",
                        "No painted parts in this frame",
                        if (issues.values.any { it.severity == Severity.BLOCKED }) Severity.BLOCKED
                        else Severity.ERROR,
                    )
            } finally {
                g.dispose()
            }
        } catch (e: Exception) {
            issues["fatal"] =
                Finding(
                    if (e is RenderBlocked) Severity.BLOCKED else Severity.ERROR,
                    "RENDER_FATAL",
                    "/",
                    e.message ?: e.javaClass.simpleName,
                )
            output = null
        }
        return RenderResult(output, issues.values.toList(), ctx?.events?.toList().orEmpty())
    }

    private fun configure(g: Graphics2D) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(
            RenderingHints.KEY_TEXT_ANTIALIASING,
            RenderingHints.VALUE_TEXT_ANTIALIAS_ON,
        )
        g.setRenderingHint(
            RenderingHints.KEY_FRACTIONALMETRICS,
            RenderingHints.VALUE_FRACTIONALMETRICS_ON,
        )
        g.setRenderingHint(
            RenderingHints.KEY_INTERPOLATION,
            RenderingHints.VALUE_INTERPOLATION_BILINEAR,
        )
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
    }

    private class Painter(val c: RenderContext) {
        var visited = 0
        var layerDepth = 0
        var layerPixels = 0L
        var filterPixels = 0L
        var effectiveAlpha = 255.0

        private fun report(e: Element, t: Exception) {
            c.issue(
                e,
                "RENDER_NODE",
                t.message ?: t.javaClass.simpleName,
                if (t is RenderInvalid) Severity.ERROR else Severity.BLOCKED,
            )
        }

        fun paint(e: Element, g: Graphics2D, depth: Int, maskAccepted: Boolean = false) {
            if (++visited > MAX_NODES || depth > MAX_DEPTH)
                throw RenderBlocked("Scene render visit/depth budget")
            if (e.tagName in nonPaint) return
            val oldTime = c.localDateTime
            try {
                c.children(e)
                    .firstOrNull { it.tagName == "Localization" }
                    ?.let { loc ->
                        if (loc.hasAttribute("timeZone"))
                            c.localDateTime =
                                c.fixture.instant.atZone(ZoneId.of(loc.getAttribute("timeZone")))
                        if (
                            loc.getAttribute("calendar").let {
                                it.isNotBlank() && it != "GREGORIAN"
                            }
                        )
                            c.issue(
                                loc,
                                "RENDER_CALENDAR",
                                "Non-Gregorian localization unsupported",
                            )
                        if (loc.getAttribute("locales").let { it.isNotBlank() && it != "en_US" })
                            c.issue(loc, "RENDER_LOCALE", "Only en_US fixture is modelled")
                    }
                when (e.tagName) {
                    "Scene",
                    "Compare",
                    "Default",
                    "Complication" -> {
                        paintChildren(e, g, depth)
                        return
                    }
                    "Condition" -> {
                        c.condition(e)?.let { paint(it, g, depth + 1) }
                        return
                    }
                    "Expressions",
                    "Expression" -> throw RenderInvalid("Orphan condition expression")
                    "Group",
                    "PartDraw",
                    "PartImage",
                    "PartAnimatedImage",
                    "PartText",
                    "DigitalClock",
                    "AnalogClock",
                    "ComplicationSlot",
                    "HourHand",
                    "MinuteHand",
                    "SecondHand" -> paintPart(e, g, depth, maskAccepted)
                    else ->
                        c.issue(e, "RENDER_TAG_UNSUPPORTED", "Unsupported visible tag ${e.tagName}")
                }
            } catch (t: Exception) {
                report(e, t)
            } finally {
                c.localDateTime = oldTime
            }
        }

        private fun paintPart(e: Element, g: Graphics2D, depth: Int, maskAccepted: Boolean) {
            val local = c.localGraphics(e, g)
            val priorAlpha = effectiveAlpha
            try {
                val alpha = c.num(e, "alpha", 255.0)
                val sx = c.num(e, "scaleX", 1.0)
                val sy = c.num(e, "scaleY", 1.0)
                if (alpha !in 0.0..255.0) throw RenderInvalid("Alpha outside 0..255")
                val visible = alpha > 0 && sx != 0.0 && sy != 0.0
                c.references(e, visible)
                if (!visible) {
                    c.hidden(e)
                    return
                }
                effectiveAlpha = priorAlpha * alpha / 255.0
                val blend = c.attr(e, "blendMode", "SRC_OVER")
                if (blend !in setOf("SRC_OVER", "SOURCE_OVER", "SCREEN"))
                    c.issue(e, "RENDER_BLEND", "Blend $blend not modelled; SRC_OVER approximation")
                val mode = c.attr(e, "renderMode", "SOURCE")
                if (mode != "SOURCE" && !maskAccepted) {
                    c.issue(e, "RENDER_MASK", "Mask/ALL outside modelled direct-child composition")
                    return
                }
                val tint = c.color(e, "tintColor", Color.WHITE)
                val hasTint = c.hasProperty(e, "tintColor")
                val needsLayer = alpha != 255.0 || hasTint || blend == "SCREEN"
                val partDraw: (Graphics2D) -> Unit = { p ->
                    when (e.tagName) {
                        "Group",
                        "AnalogClock" -> paintChildren(e, p, depth)
                        "PartDraw" -> {
                            record(e, p, alpha)
                            RenderDraw.render(c, e, p)
                        }
                        "PartText",
                        "DigitalClock" -> {
                            record(e, p, alpha)
                            RenderText.render(c, e, p)
                        }
                        "PartImage" -> {
                            record(e, p, alpha)
                            paintImage(e, p)
                        }
                        "PartAnimatedImage" -> {
                            record(e, p, alpha)
                            animated(e, p)
                        }
                        "ComplicationSlot" -> complication(e, p, depth)
                        "HourHand",
                        "MinuteHand",
                        "SecondHand" -> hand(e, p, alpha)
                    }
                }
                if (!needsLayer) partDraw(local)
                else
                    compositeLayer(e, g, local, alpha, if (hasTint) tint else null, blend, partDraw)
            } finally {
                local.dispose()
                effectiveAlpha = priorAlpha
            }
        }

        /**
         * WFF renderMode is scoped to direct siblings: paint sources in authored order, combine
         * mask alpha layers, then apply the mask with DST_IN. Mask position among siblings does not
         * affect the resulting clip.
         */
        private fun paintChildren(e: Element, g: Graphics2D, d: Int) {
            val children = c.children(e)
            val modes = children.map { it.getAttribute("renderMode").ifBlank { "SOURCE" } }
            if (modes.none { it == "MASK" || it == "ALL" }) {
                children.forEach { paint(it, g, d + 1) }
                return
            }
            if (e.tagName !in setOf("Group", "Scene")) {
                c.issue(
                    e,
                    "RENDER_MASK_PARENT",
                    "Masked conditional/complication parent scope not modelled",
                )
                children.forEach { paint(it, g, d + 1) }
                return
            }
            val w = c.fixture.width
            val h = c.fixture.height
            val n = w.toLong() * h
            if (++layerDepth > 12 || layerPixels + 2 * n > 300_000_000) {
                layerDepth--
                throw RenderBlocked("Mask layers exceed frame budget")
            }
            layerPixels += 2 * n
            try {
                val src = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
                val mask = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
                val sg = src.createGraphics()
                val mg = mask.createGraphics()
                try {
                    for (gg in listOf(sg, mg)) {
                        configure(gg)
                        gg.transform = g.transform
                        g.clip?.let { gg.clip = it }
                    }
                    for ((i, ch) in children.withIndex()) {
                        when (modes[i]) {
                            "MASK" -> paint(ch, mg, d + 1, true)
                            "ALL" -> {
                                // ALL participates in both operations. Re-evaluation may not be
                                // safe
                                // for reference carriers or non-default blending; mark such cases.
                                val blend = ch.getAttribute("blendMode")
                                if (blend.isNotBlank() && blend != "SRC_OVER")
                                    c.issue(
                                        ch,
                                        "RENDER_MASK_ALL_BLEND",
                                        "ALL with nondefault blend mask alpha not proven",
                                    )
                                paint(ch, sg, d + 1, true)
                                val size = c.events.size
                                paint(ch, mg, d + 1, true)
                                while (c.events.size > size) c.events.removeAt(c.events.lastIndex)
                            }
                            else -> paint(ch, sg, d + 1)
                        }
                    }
                } finally {
                    sg.dispose()
                    mg.dispose()
                }
                val clipg = src.createGraphics()
                try {
                    clipg.composite = AlphaComposite.DstIn
                    clipg.drawImage(mask, 0, 0, null)
                } finally {
                    clipg.dispose()
                }
                val dest = g.create() as Graphics2D
                try {
                    val clip = dest.clip?.let { dest.transform.createTransformedShape(it) }
                    dest.transform = AffineTransform()
                    dest.clip = clip
                    dest.drawImage(src, 0, 0, null)
                } finally {
                    dest.dispose()
                }
            } finally {
                layerDepth--
            }
        }

        private fun record(e: Element, g: Graphics2D, a: Double, extraAngle: Double = 0.0) {
            if (c.events.size >= MAX_NODES) throw RenderBlocked("Render event budget")
            val t = g.transform
            val w = c.num(e, "width")
            val h = c.num(e, "height")
            val b = t.createTransformedShape(Rectangle2D.Double(0.0, 0.0, w, h)).bounds2D
            val angle = Math.toDegrees(atan2(t.shearY, t.scaleX)) + extraAngle
            c.events +=
                RenderEvent(
                    c.path(e),
                    e.tagName,
                    b.x,
                    b.y,
                    b.width,
                    b.height,
                    angle,
                    effectiveAlpha,
                )
        }

        private fun compositeLayer(
            e: Element,
            parent: Graphics2D,
            local: Graphics2D,
            alpha: Double,
            tint: Color?,
            blend: String,
            draw: (Graphics2D) -> Unit,
        ) {
            val w = c.fixture.width
            val h = c.fixture.height
            val n = w.toLong() * h
            if (++layerDepth > 12 || layerPixels + n > 300_000_000) {
                layerDepth--
                throw RenderBlocked("Layer rendering exceeds budget")
            }
            layerPixels += n
            try {
                val image = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
                val lg = image.createGraphics()
                try {
                    configure(lg)
                    lg.transform = local.transform
                    local.clip?.let { lg.clip = it }
                    draw(lg)
                } finally {
                    lg.dispose()
                }
                if (tint != null) {
                    // WFF tint filter applies the selected color through source alpha.
                    // Java2D uses SRC_IN here, not per-child alpha multiplication.
                    val tg = image.createGraphics()
                    try {
                        tg.composite = AlphaComposite.SrcIn
                        tg.color = tint
                        tg.fillRect(0, 0, w, h)
                    } finally {
                        tg.dispose()
                    }
                }
                val dest = parent.create() as Graphics2D
                try {
                    val clip = dest.clip?.let { dest.transform.createTransformedShape(it) }
                    dest.transform = AffineTransform()
                    dest.clip = clip
                    dest.composite =
                        if (blend == "SCREEN") ScreenComposite(alpha / 255.0)
                        else
                            AlphaComposite.getInstance(
                                AlphaComposite.SRC_OVER,
                                (alpha / 255.0).toFloat(),
                            )
                    dest.drawImage(image, 0, 0, null)
                } finally {
                    dest.dispose()
                }
            } finally {
                layerDepth--
            }
        }

        private fun drawResource(e: Element, g: Graphics2D, resource: String) {
            val w = c.num(e, "width")
            val h = c.num(e, "height")
            if (w <= 0 || h <= 0) return
            var im =
                c.image(resource) ?: throw RenderBlocked("Image $resource could not be decoded")
            val filters = c.children(e).filter { it.tagName == "ImageFilters" }.flatMap(c::children)
            for (filter in filters) {
                if (filter.tagName != "HsbFilter") {
                    c.issue(filter, "RENDER_IMAGE_FILTER", "Unknown image filter")
                    continue
                }
                c.applyProperties(filter)
                val hue = c.num(filter, "hueRotate")
                val sat = c.num(filter, "saturate", 1.0)
                val bri = c.num(filter, "brightness", 1.0)
                if (sat !in 0.0..1.0 || bri !in 0.0..1.0)
                    throw RenderInvalid("HSB saturation/brightness out of documented bounds")
                if (hue % 360 != 0.0 || sat != 1.0 || bri != 1.0) {
                    // Conventional HSV rotation/scaling. WFF documentation does not prescribe exact
                    // OEM
                    // color-space rounding or a filter matrix; keep partial evidence honest.
                    c.issue(
                        filter,
                        "RENDER_HSB_MODEL",
                        "Host HSB approximation; OEM color matrix not proven",
                    )
                    filterPixels += im.width.toLong() * im.height
                    if (filterPixels > 32_000_000)
                        throw RenderBlocked("Image filter pixel budget exhausted")
                    val next = BufferedImage(im.width, im.height, BufferedImage.TYPE_INT_ARGB)
                    val hsv = FloatArray(3)
                    for (y in 0 until im.height) for (x in 0 until im.width) {
                        val px = im.getRGB(x, y)
                        Color.RGBtoHSB(px ushr 16 and 255, px ushr 8 and 255, px and 255, hsv)
                        val h2 = (((hsv[0] + hue / 360) % 1 + 1) % 1).toFloat()
                        val rgb =
                            Color.HSBtoRGB(h2, (hsv[1] * sat).toFloat(), (hsv[2] * bri).toFloat())
                        next.setRGB(x, y, (px and -0x1000000) or (rgb and 0xffffff))
                    }
                    im = next
                }
            }
            g.drawImage(im, AffineTransform.getScaleInstance(w / im.width, h / im.height), null)
        }

        private fun paintImage(e: Element, g: Graphics2D) {
            val inner = c.children(e)
            val image = inner.singleOrNull { it.tagName == "Image" }
            if (image == null) {
                c.issue(e, "RENDER_IMAGE_SELECTION", "Image history or photo resource unsupported")
                return
            }
            val resource = c.attr(image, "resource")
            drawResource(e, g, resource)
        }

        private fun animated(e: Element, g: Graphics2D) {
            val seq =
                c.children(e).singleOrNull { it.tagName == "SequenceImages" }
                    ?: throw RenderBlocked("Animated image not a sequence")
            val thumb = seq.getAttribute("thumbnail")
            if (c.fixture.surface == "PICKER_PREVIEW") {
                if (thumb.isBlank()) throw RenderBlocked("No authored picker thumbnail")
                drawResource(e, g, thumb)
                return
            }
            val supplied = c.fixture.data[c.animationKey(e)] as? Value.Num
            val images = c.children(seq).filter { it.tagName == "Image" }
            if (supplied != null) {
                val index = supplied.value.toInt()
                if (index.toDouble() != supplied.value || index !in images.indices)
                    throw RenderInvalid("Explicit animation frame index out of bounds")
                // Explicit frame index is a still fixture, not proof of the controller's timing.
                c.issue(
                    e,
                    "RENDER_PLAYBACK_TIMING",
                    "Explicit frame selected; playback timing unverified",
                )
                drawResource(e, g, c.attr(images[index], "resource"))
            } else {
                c.issue(
                    e,
                    "RENDER_PLAYBACK_STATE",
                    "No trigger/history supplied; only authored sequence thumbnail rendered. Explicit frame key: ${c.animationKey(e)}",
                )
                if (thumb.isNotBlank()) drawResource(e, g, thumb)
            }
        }

        private fun complication(e: Element, g: Graphics2D, d: Int) {
            val slot = c.attr(e, "slotId")
            val policy =
                c.flavorPolicy(slot)
                    ?: c.children(e).firstOrNull { it.tagName == "DefaultProviderPolicy" }
            val explicitType = (c.fixture.data["slot.$slot.type"] as? Value.Str)?.value
            if (
                explicitType == null &&
                    policy != null &&
                    listOf("primaryProvider", "secondaryProvider").any {
                        policy.getAttribute(it).isNotBlank()
                    }
            ) {
                c.issue(
                    e,
                    "RENDER_COMPLICATION_PROVIDER",
                    "Actual primary/secondary provider selection not supplied",
                )
            }
            val type = explicitType ?: policy?.getAttribute("defaultSystemProviderType").orEmpty()
            if (type.isBlank()) {
                c.issue(
                    e,
                    "RENDER_COMPLICATION_SELECTION",
                    "Slot $slot has no explicitly modelled type",
                )
                return
            }
            if (type == "EMPTY") {
                c.children(e)
                    .filter { it.tagName == "Complication" && it.getAttribute("type") != "EMPTY" }
                    .forEach(c::hidden)
                c.children(e)
                    .firstOrNull {
                        it.tagName == "Complication" && it.getAttribute("type") == "EMPTY"
                    }
                    ?.let { paint(it, g, d + 1) }
                return
            }
            // Provider data keys must be supplied; we do not generate plausible provider values.
            if ("slot.$slot.type" !in c.fixture.data)
                c.issue(e, "RENDER_COMPLICATION_PROVIDER", "Default provider content not supplied")
            val branch =
                c.children(e).singleOrNull {
                    it.tagName == "Complication" && it.getAttribute("type") == type
                } ?: throw RenderBlocked("Selected complication $type absent in slot $slot")
            c.children(e)
                .filter { it.tagName == "Complication" && it !== branch }
                .forEach(c::hidden)
            paint(branch, g, d + 1)
        }

        private fun hand(e: Element, g: Graphics2D, alpha: Double) {
            val t = c.localDateTime
            val second = t.second + t.nano / 1e9
            val sweep = c.children(e).any { it.tagName == "Sweep" }
            if (c.children(e).any { it.tagName == "Tick" } || sweep)
                c.issue(e, "RENDER_HAND_TIMING", "Native Sweep/Tick pacing unverified")
            if (t.second != 0 || t.nano != 0)
                c.issue(e, "RENDER_HAND_INTERPOLATION", "Native OEM sub-minute sampling unverified")
            val minute = t.minute + second / 60
            val angle =
                when (e.tagName) {
                    "HourHand" -> (t.hour % 12 + minute / 60) * 30
                    "MinuteHand" -> minute * 6
                    else -> (if (sweep) second else t.second.toDouble()) * 6
                }
            val w = c.num(e, "width")
            val h = c.num(e, "height")
            val pX = w * c.num(e, "pivotX", .5)
            val pY = h * c.num(e, "pivotY", .5)
            val gg = g.create() as Graphics2D
            try {
                gg.rotate(Math.toRadians(angle), pX, pY)
                record(e, gg, alpha)
                val resource = c.attr(e, "resource")
                if (resource.isBlank()) {
                    c.issue(e, "RENDER_HAND_RESOURCE", "No native hand resource")
                    return
                }
                drawResource(e, gg, resource)
            } finally {
                gg.dispose()
            }
        }
    }
}

/** Screen blend in normalized premultiplied sRGB. The host byte rounding is deterministic. */
internal fun screenArgb(src: Int, dst: Int, opacity: Double): Int {
    val sa = ((src ushr 24) and 255) / 255.0 * opacity
    val da = ((dst ushr 24) and 255) / 255.0
    val oa = sa + da - sa * da
    if (oa <= 0) return 0
    var result = ((oa * 255).roundToInt().coerceIn(0, 255) shl 24)
    for (shift in intArrayOf(16, 8, 0)) {
        val s = ((src ushr shift) and 255) / 255.0
        val d = ((dst ushr shift) and 255) / 255.0
        val premult = (1 - sa) * da * d + (1 - da) * sa * s + sa * da * (s + d - s * d)
        result = result or ((premult / oa * 255).roundToInt().coerceIn(0, 255) shl shift)
    }
    return result
}

private class ScreenComposite(private val opacity: Double) : Composite {
    override fun createContext(
        srcColorModel: ColorModel,
        dstColorModel: ColorModel,
        hints: RenderingHints?,
    ) =
        object : CompositeContext {
            override fun dispose() = Unit

            override fun compose(src: Raster, dstIn: Raster, dstOut: WritableRaster) {
                val w = minOf(src.width, dstIn.width, dstOut.width)
                val h = minOf(src.height, dstIn.height, dstOut.height)
                var sp: Any? = null
                var dp: Any? = null
                var out: Any? = null
                for (y in 0 until h) for (x in 0 until w) {
                    sp = src.getDataElements(src.minX + x, src.minY + y, sp)
                    dp = dstIn.getDataElements(dstIn.minX + x, dstIn.minY + y, dp)
                    val rgb =
                        screenArgb(srcColorModel.getRGB(sp), dstColorModel.getRGB(dp), opacity)
                    out = dstColorModel.getDataElements(rgb, out)
                    dstOut.setDataElements(dstOut.minX + x, dstOut.minY + y, out)
                }
            }
        }
}
