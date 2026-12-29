/* SPDX-License-Identifier: Apache-2.0 */
package studio.sysrv.fastwwf

import org.w3c.dom.Document
import org.w3c.dom.Element

/** Resource-only WFF compatibility compiler, independent of Android SDK and processes. */
object Compiler {
    @JvmStatic
    @JvmOverloads
    fun lower(
        xml: ByteArray,
        target: WffVersion,
        options: LoweringOptions = LoweringOptions(),
    ): LoweringResult {
        val s = Session(target, options)
        return try {
            val doc = SecureXml.parse(xml, s)
            if (options.useKnownProfiles && target.number < 4 && options.profile != null) {
                val fingerprint = digest(xml)
                val plugin = options.profile
                if (plugin.supports(fingerprint, target)) {
                    val result =
                        try {
                            plugin.rewrite(doc, fingerprint, target)
                        } catch (e: Exception) {
                            s.fail(
                                "PROFILE_FAILURE",
                                "Trusted compatibility profile failed: ${e.message?.take(300)?:e.javaClass.simpleName}",
                            )
                        }
                    if (result.sourceSha256 != fingerprint || result.count < 0)
                        s.fail(
                            "PROFILE_FINGERPRINT",
                            "Compatibility profile result is not bound to input XML",
                        )
                    if (result.exact)
                        s.info("EXACT_PROFILE", result.name + ": " + result.message, result.count)
                    else s.warn("LOSSY_PROFILE", result.name + ": " + result.message, result.count)
                    SecureXml.checkBounds(doc, s)
                }
            }
            if (target.number < 4) {
                References.lower(doc, s)
                Colors.lower(doc, s)
            }
            lowerFeatures(doc, s)
            rejectUnsupportedExpressions(doc, s)
            SecureXml.checkBounds(doc, s)
            // Keep original bytes for unchanged documents (no-op WFF4/5).
            val output = if (s.diagnostics.isEmpty()) xml.copyOf() else SecureXml.serialize(doc, s)
            LoweringResult(target, output, s.diagnostics.toList())
        } catch (e: LoweringFailure) {
            LoweringResult(target, null, s.diagnostics.toList() + e.diagnostic)
        } catch (e: Exception) {
            LoweringResult(
                target,
                null,
                s.diagnostics.toList() +
                    Diagnostic(
                        Severity.ERROR,
                        "COMPILER_FAILURE",
                        "Lowering failed: ${e.message?.take(300)?:e.javaClass.simpleName}",
                    ),
            )
        }
    }

    private fun lowerFeatures(doc: Document, s: Session) {
        val els = doc.documentElement.descendants()
        if (s.target.number < 4) {
            val tuning =
                listOf("duration", "startOffset", "interpolation", "controls", "angleDirection")
            val variants = els.filter { it.tagName == "Variant" }
            if (variants.isNotEmpty()) {
                val authored = variants.count { v -> tuning.any { v.hasAttribute(it) } }
                if (authored > 0)
                    s.warn(
                        "AMBIENT_TRANSITION_AUTHORED",
                        "Explicitly authored WFF4 ambient animation timing/interpolation is unavailable in WFF2/3. Active/AOD endpoints are preserved; transition is platform-owned.",
                        authored,
                    )
                if (variants.size > authored)
                    s.info(
                        "AMBIENT_ENDPOINTS",
                        "Untuned ambient Variants preserve declared visual endpoints. Native OS ambient transition timing may differ.",
                        variants.size - authored,
                    )
                variants.forEach { v -> tuning.forEach { v.removeAttribute(it) } }
            }
        }
        val autosize = els.filter { e ->
            (e.tagName == "Text" && s.target.number < 3 ||
                e.tagName == "TextCircular" && s.target.number < 5) && e.hasAttribute("isAutoSize")
        }
        var fitted = 0
        var falseFlags = 0
        for (e in autosize) {
            val value = e.attr("isAutoSize")!!
            val enabled = value.equals("true", true) || value == "1"
            e.removeAttribute("isAutoSize")
            if (enabled) {
                e.setAttribute("ellipsis", "TRUE")
                fitted++
            } else falseFlags++
        }
        if (fitted > 0)
            s.warn(
                "AUTOSIZE_FALLBACK",
                "Target has no native text autosizing. Original font size is preserved, with ellipsis for overlong labels/provider strings; long strings may truncate.",
                fitted,
            )
        if (falseFlags > 0)
            s.info(
                "AUTOSIZE_DEFAULT",
                "Removed unsupported, explicitly disabled text autosize.",
                falseFlags,
            )
        for (e in els) {
            if (e.hasAttribute("blendMode")) {
                val introduced = if (e.tagName in setOf("Group", "ComplicationSlot")) 5 else 3
                if (s.target.number < introduced) {
                    if (e.attr("blendMode") == "SRC_OVER") {
                        e.removeAttribute("blendMode")
                        s.info("BLEND_DEFAULT", "Removed explicit default source-over blending.")
                    } else
                        s.fail(
                            "UNSUPPORTED_BLEND_MODE",
                            "${e.tagName} blend mode ${e.attr("blendMode")} requires WFF$introduced; native masks are preserved but other blend modes are not silently dropped.",
                            e.location(),
                        )
                }
            }
            if (s.target.number < 5) {
                if (e.hasAttribute("childSettingIds") || e.hasAttribute("complicationSlotIds"))
                    s.fail(
                        "HIERARCHICAL_SETTINGS",
                        "WFF5 settings/complication visibility dependency cannot be represented without changing editor behavior.",
                        e.location(),
                    )
                if (e.hasAttribute("verticalAlign") || e.hasAttribute("lineSpacing"))
                    s.fail(
                        "TEXT_LAYOUT_V5",
                        "WFF5 vertical/baseline alignment or line spacing needs an explicit layout profile.",
                        e.location(),
                    )
                if (e.hasAttribute("minSize")) {
                    if (e.attr("minSize") == "12") {
                        e.removeAttribute("minSize")
                        s.info("FONT_MIN_DEFAULT", "Removed explicit default font minimum size.")
                    } else
                        s.fail(
                            "FONT_MIN_V5",
                            "Custom font minimum size requires WFF5.",
                            e.location(),
                        )
                }
                if (e.hasAttribute("join"))
                    s.fail(
                        "STROKE_JOIN_V5",
                        "Explicit stroke join requires WFF5; cannot guarantee identical geometry.",
                        e.location(),
                    )
            }
        }
    }

    private fun rejectUnsupportedExpressions(doc: Document, s: Session) {
        // Schema validation alone doesn't guarantee a Transform's target or
        // arithmetic source is a real capability. Audit known semantic deltas.
        val newerV3 =
            setOf(
                "HOURS_SINCE_EPOCH",
                "MINUTES_SINCE_EPOCH",
                "SECONDS_SINCE_EPOCH",
                "TIMEZONE_OFFSET_MINUTES",
                "TIMEZONE_OFFSET_MINUTES_DST",
            )
        val baseFunctions =
            setOf(
                "round",
                "floor",
                "ceil",
                "fract",
                "sin",
                "cos",
                "tan",
                "asin",
                "acos",
                "atan",
                "abs",
                "clamp",
                "rand",
                "log",
                "log2",
                "log10",
                "sqrt",
                "cbrt",
                "exp",
                "expm1",
                "deg",
                "rad",
                "pow",
                "numberFormat",
                "icuText",
                "icuBestText",
                "subText",
                "textLength",
            )
        val v4Functions =
            setOf(
                "colorRgb",
                "colorArgb",
                "extractColorFromColors",
                "extractColorFromWeightedColors",
            )
        val allowed = if (s.target.number < 4) baseFunctions else baseFunctions + v4Functions
        for (e in doc.documentElement.descendants()) {
            if (e.tagName == "Reference" && s.target.number < 4)
                s.fail(
                    "REFERENCE_REMAINS",
                    "Reference remains after compatibility pass.",
                    e.location(),
                )
            if (
                e.tagName == "Transform" &&
                    s.target.number < 4 &&
                    e.attr("target") in setOf("color", "tintColor", "colors", "backgroundColor")
            )
                s.fail("COLOR_REMAINS", "Unsupported dynamic color target remains.", e.location())
            val exprs =
                (0 until e.attributes.length).map { e.attributes.item(it).nodeValue } +
                    if (e.tagName == "Expression") listOf(e.textContent) else emptyList()
            val actualExpressions =
                when (e.tagName) {
                    "Transform",
                    "Variant" -> listOfNotNull(e.attr("value"))
                    "Parameter" -> listOfNotNull(e.attr("expression"))
                    "Expression" -> listOf(e.textContent)
                    else -> emptyList()
                }
            for (expr in actualExpressions) for (fn in Expressions.functions(expr)) {
                if (fn !in allowed)
                    s.fail(
                        "UNSUPPORTED_FUNCTION",
                        "Function '$fn' is not declared in WFF${s.target.number} official arithmetic schema.",
                        e.location(),
                    )
            }
            for (expr in exprs) {
                for (token in Expressions.sources(expr)) {
                    if (s.target.number < 4 && token.value.startsWith("REFERENCE."))
                        s.fail(
                            "REFERENCE_REMAINS",
                            "Unresolved Reference '${token.value}'.",
                            e.location(),
                        )
                    if (s.target.number < 3 && token.value in newerV3)
                        s.fail(
                            "DATA_SOURCE_V3",
                            "Data source [${token.value}] requires WFF3. No exact WFF2 substitute is available.",
                            e.location(),
                        )
                }
            }
        }
    }
}
