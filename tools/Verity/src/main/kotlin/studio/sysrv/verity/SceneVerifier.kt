// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.io.ByteArrayInputStream
import java.time.LocalDate
import java.util.Locale
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * Deterministic bounded evaluation of declarative WFF expressions and scene branches. This is not a
 * Wear renderer; glyph/raster compositing, animation interpolation and device-supplied
 * complication/provider behavior are outside its proof boundary.
 */
object SceneVerifier {
    private const val MAX_XML_BYTES = 16 * 1024 * 1024
    private const val MAX_NODES = 80_000
    private const val MAX_DEPTH = 96
    private const val MAX_SCENARIOS = 4096
    private val numericTargets =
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
    private val nonnegative =
        setOf(
            "width",
            "height",
            "thickness",
            "size",
            "radius",
            "cornerRadius",
            "cornerRadiusX",
            "cornerRadiusY",
        )
    private val geometry =
        setOf(
            "x",
            "y",
            "width",
            "height",
            "centerX",
            "centerY",
            "startX",
            "startY",
            "endX",
            "endY",
            "radius",
            "thickness",
        )
    // SourceType and Condition/Reference semantics: Android Developers WFF reference.
    private val baseSources =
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
            "IS_24_HOUR_MODE",
            "TIMEZONE_ID",
            "TIMEZONE_OFFSET_MINUTES_DST",
            "BATTERY_PERCENT",
            "BATTERY_CHARGING_STATUS",
            "BATTERY_IS_LOW",
            "HEART_RATE",
            "STEP_COUNT",
            "STEP_GOAL",
            "STEP_PERCENT",
            "WEATHER.TEMPERATURE",
            "WEATHER.DAY_TEMPERATURE_LOW",
            "WEATHER.DAY_TEMPERATURE_HIGH",
            "WEATHER.TEMPERATURE_UNIT",
            "WEATHER.IS_ERROR",
            "WEATHER.IS_AVAILABLE",
            "WEATHER.CONDITION",
            "WEATHER.CONDITION_NAME",
            "WEATHER.IS_DAY",
            "COMPLICATION.MONOCHROMATIC_IMAGE",
            "COMPLICATION.MONOCHROMATIC_IMAGE_AMBIENT",
            "COMPLICATION.TEXT",
            "COMPLICATION.TITLE",
            "COMPLICATION.RANGED_VALUE_VALUE",
            "COMPLICATION.RANGED_VALUE_MIN",
            "COMPLICATION.RANGED_VALUE_MAX",
            "COMPLICATION.GOAL_PROGRESS_VALUE",
            "COMPLICATION.GOAL_PROGRESS_TARGET_VALUE",
        )
    private val hourForecast =
        Regex(
            "WEATHER\\.HOURS\\.([0-9]+)\\.(TEMPERATURE|CONDITION|CONDITION_NAME|IS_DAY|IS_AVAILABLE)"
        )
    private val knownTags =
        setOf(
            "Scene",
            "Group",
            "Localization",
            "PartDraw",
            "PartText",
            "PartImage",
            "PartAnimatedImage",
            "Arc",
            "Line",
            "Stroke",
            "Ellipse",
            "Fill",
            "RoundRectangle",
            "ComplicationSlot",
            "DefaultProviderPolicy",
            "BoundingRoundBox",
            "BoundingBox",
            "Complication",
            "Rectangle",
            "Text",
            "Font",
            "Template",
            "Parameter",
            "LinearGradient",
            "RadialGradient",
            "Image",
            "SequenceImages",
            "AnimationController",
            "ScreenReader",
            "Animation",
            "ImageFilters",
            "HsbFilter",
            "Upper",
            "Lower",
            "Reference",
            "Transform",
            "Variant",
            "Condition",
            "Expressions",
            "Expression",
            "Compare",
            "Default",
            "AnalogClock",
            "DigitalClock",
            "HourHand",
            "MinuteHand",
            "SecondHand",
            "Sweep",
            "Tick",
            "TimeText",
            "TextCircular",
            "Shadow",
            "Outline",
            "Polygon",
            "Path",
            "BitmapFonts",
            "BitmapFont",
            "Character",
            "Word",
            "BitmapText",
        )
    private val excluded =
        setOf(
            "Metadata",
            "BitmapFonts",
            "Character",
            "Word",
            "UserConfigurations",
            "Expressions",
            "Expression",
            "Compare",
            "Default",
            "Transform",
            "Variant",
            "Reference",
            "Animation",
            "Sweep",
            "Tick",
            "Parameter",
        )
    private val percent = Regex("%(?:[0-9]+\\$)?[-#+ 0,(<]*[0-9]*(?:\\.[0-9]+)?[a-zA-Z%]")

    private data class Config(
        val id: String,
        val default: String,
        val options: List<String>,
        val colors: Map<String, List<String>>,
    )

    private data class Fixture(
        val label: String,
        val mode: String,
        val seconds: Int,
        val milli: Int,
        val day: LocalDate,
        val profile: Int,
        val cfg: Map<String, String>,
    ) {
        val witness
            get() =
                "$label mode=$mode time=%02d:%02d:%02d.%03d"
                    .format(Locale.ROOT, seconds / 3600, seconds / 60 % 60, seconds % 60, milli) +
                    " date=$day profile=$profile cfg=" +
                    cfg.entries.joinToString(",") { "${it.key}=${it.value}" }
    }

    private data class SceneNode(
        val tag: String,
        val id: String,
        val attrs: Map<String, String>,
        val expressions: Map<String, CompiledExpression>,
        val text: String,
        val expression: CompiledExpression?,
        val children: List<SceneNode>,
    )

    private class Unavailable(message: String) : RuntimeException(message)

    private class Invalid(message: String) : RuntimeException(message)

    fun verify(xml: ByteArray, scenarioBudget: Int = 1024): List<Finding> {
        val findings = linkedMapOf<String, Finding>()
        fun add(
            severity: Severity,
            code: String,
            location: String,
            message: String,
            witness: String? = null,
        ) {
            val key = "$severity|$code|$location|$message"
            if (findings.size < 2000 || key in findings)
                findings.putIfAbsent(key, Finding(severity, code, location, message, witness))
            else
                findings.putIfAbsent(
                    "limit",
                    Finding(
                        Severity.BLOCKED,
                        "SCENE_FINDING_LIMIT",
                        "/",
                        "Finding limit exceeded; diagnostics truncated",
                    ),
                )
        }
        if (xml.size > MAX_XML_BYTES || scenarioBudget !in 1..MAX_SCENARIOS) {
            return listOf(
                Finding(
                    Severity.BLOCKED,
                    "SCENE_BUDGET",
                    "/",
                    "XML or requested scenario budget exceeds supported bounds",
                )
            )
        }
        val doc =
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
                f.newDocumentBuilder().parse(ByteArrayInputStream(xml))
            } catch (e: Exception) {
                return listOf(
                    Finding(
                        Severity.ERROR,
                        "SCENE_XML",
                        "/",
                        "Secure XML parse rejected: ${e.message}",
                    )
                )
            }
        val root = doc.documentElement
        if (root.tagName != "WatchFace")
            return listOf(Finding(Severity.ERROR, "SCENE_ROOT", "/", "Expected WatchFace root"))
        val width = root.getAttribute("width").toDoubleOrNull()
        val height = root.getAttribute("height").toDoubleOrNull()
        if (
            width == null ||
                height == null ||
                !width.isFinite() ||
                !height.isFinite() ||
                width <= 0 ||
                height <= 0
        )
            add(
                Severity.ERROR,
                "SCENE_CANVAS",
                "/WatchFace",
                "Canvas dimensions must be finite and positive",
            )
        fun elements(e: Element): List<Element> =
            (0 until e.childNodes.length).mapNotNull { e.childNodes.item(it) as? Element }
        val configs =
            FlavorSupport.definitions(root).map { c ->
                val id = c.getAttribute("id")
                val opts = elements(c)
                val def = c.getAttribute("defaultValue")
                val ids =
                    opts
                        .map { it.getAttribute("id") }
                        .ifEmpty {
                            listOf("TRUE", "FALSE").takeIf {
                                c.tagName == "BooleanConfiguration"
                            } ?: listOf(def)
                        }
                if (id.isEmpty() || def !in ids || ids.distinct().size != ids.size)
                    add(
                        Severity.ERROR,
                        "SCENE_CONFIG",
                        "/WatchFace/UserConfigurations/$id",
                        "Invalid configuration id, option or default",
                    )
                Config(
                    id,
                    def,
                    ids,
                    opts
                        .filter { it.hasAttribute("colors") }
                        .associate {
                            it.getAttribute("id") to
                                it.getAttribute("colors").trim().split(Regex("\\s+"))
                        },
                )
            }
        if (configs.size > 128 || configs.sumOf { it.options.size } > 512) {
            add(
                Severity.BLOCKED,
                "SCENE_CONFIG_BUDGET",
                "/WatchFace/UserConfigurations",
                "Configuration fixture space exceeds supported limits",
            )
            return findings.values.toList()
        }
        val confById = configs.associateBy { it.id }
        if (confById.size != configs.size)
            add(
                Severity.ERROR,
                "SCENE_CONFIG_DUPLICATE",
                "/WatchFace/UserConfigurations",
                "Duplicate configuration identifier",
            )
        val namedPresets =
            try {
                FlavorSupport.read(root)
            } catch (e: IllegalArgumentException) {
                add(
                    Severity.ERROR,
                    "SCENE_FLAVORS",
                    "/WatchFace/UserConfigurations/Flavors",
                    e.message.orEmpty(),
                )
                return findings.values.toList()
            }
        val baseDefaults = configs.associate { it.id to it.default }
        val def = baseDefaults + namedPresets?.default?.options.orEmpty()
        val preview =
            elements(root)
                .firstOrNull {
                    it.tagName == "Metadata" && it.getAttribute("key") == "PREVIEW_TIME"
                }
                ?.getAttribute("value")
                ?.let {
                    val p = it.split(':').mapNotNull(String::toIntOrNull)
                    if (
                        p.size in 2..3 &&
                            p[0] in 0..23 &&
                            p[1] in 0..59 &&
                            (p.getOrNull(2) ?: 0) in 0..59
                    )
                        p[0] * 3600 + p[1] * 60 + (p.getOrNull(2) ?: 0)
                    else null
                } ?: 10 * 3600 + 8 * 60 + 32
        val compiled = mutableMapOf<String, CompiledExpression?>()
        fun compile(s: String, loc: String): CompiledExpression? {
            if (s !in compiled)
                compiled[s] =
                    try {
                        WffExpression.compile(s)
                    } catch (e: Exception) {
                        null
                    }
            return compiled[s].also {
                if (it == null)
                    add(
                        Severity.BLOCKED,
                        "SCENE_EXPRESSION_PARSE",
                        loc,
                        "Unsupported/invalid expression: ${s.take(200)}",
                    )
            }
        }
        var count = 0
        val refLocations = mutableMapOf<String, String>()
        fun build(e: Element, path: String, depth: Int): SceneNode {
            if (++count > MAX_NODES || depth > MAX_DEPTH)
                throw Unavailable("Scene node or depth limit exceeded")
            val attrs =
                (0 until e.attributes.length).associate {
                    val a = e.attributes.item(it)
                    a.nodeName to a.nodeValue
                }
            val name = attrs["name"] ?: attrs["slotId"]
            val loc = if (name == null) path else "$path[$name]"
            val txt =
                (0 until e.childNodes.length)
                    .map { e.childNodes.item(it) }
                    .filter {
                        it.nodeType == Node.TEXT_NODE || it.nodeType == Node.CDATA_SECTION_NODE
                    }
                    .joinToString("") { it.nodeValue }
                    .trim()
            if (e.tagName == "Reference") {
                val ref = attrs["name"].orEmpty()
                if (ref.isEmpty() || refLocations.putIfAbsent(ref, loc) != null)
                    add(
                        Severity.ERROR,
                        "SCENE_REFERENCE_DUPLICATE",
                        loc,
                        "Missing or duplicated reference $ref",
                    )
            }
            val ax =
                attrs
                    .mapNotNull { (k, v) ->
                        if (
                            (k == "expression" && e.tagName == "Parameter") ||
                                (k == "value" && e.tagName == "Transform") ||
                                (k == "value" && e.tagName == "Variant" && v.contains('[')) ||
                                v.contains('[') &&
                                    k in
                                        (numericTargets +
                                            setOf(
                                                "color",
                                                "tintColor",
                                                "resource",
                                                "backgroundColor",
                                            ))
                        )
                            compile(v, "$loc/@$k")?.let { k to it }
                        else null
                    }
                    .toMap()
            val expr = if (e.tagName == "Expression") compile(txt, loc) else null
            return SceneNode(
                e.tagName,
                loc,
                attrs,
                ax,
                txt,
                expr,
                elements(e).mapIndexed { i, ch ->
                    build(ch, "$loc/${ch.tagName}[${i+1}]", depth + 1)
                },
            )
        }
        val scene =
            try {
                elements(root)
                    .filter { it.tagName == "Scene" }
                    .mapIndexed { i, e -> build(e, "/WatchFace/Scene[${i+1}]", 0) }
            } catch (e: Unavailable) {
                add(Severity.BLOCKED, "SCENE_STRUCTURE_BUDGET", "/", e.message.orEmpty())
                return findings.values.toList()
            }
        if (scene.size != 1)
            add(Severity.ERROR, "SCENE_COUNT", "/WatchFace", "Expected exactly one Scene")
        val compareSeen = linkedMapOf<String, Int>()
        val branchParentSeen = linkedMapOf<String, Int>()
        fun inspect(n: SceneNode, parent: String? = null) {
            // Official Ellipse / Rectangle / RoundRectangle references require one
            // Fill OR one Stroke, including in inactive branches. Google's XSD
            // accepting both does not establish documented rendering behavior.
            if (n.tag in setOf("Ellipse", "Rectangle", "RoundRectangle")) {
                val styles = n.children.filter { it.tag in setOf("Fill", "Stroke") }
                if (styles.size != 1)
                    add(
                        Severity.ERROR,
                        "SCENE_DRAW_STYLE_CARDINALITY",
                        n.id,
                        "Expected exactly one Fill or Stroke for ${n.tag}, found ${styles.map{it.tag}}",
                    )
            }
            if (
                n.tag in setOf("Compare", "Default", "Expressions") && parent != "Condition" ||
                    n.tag == "Expression" && parent != "Expressions"
            )
                add(
                    Severity.ERROR,
                    "SCENE_CONDITION_ORPHAN",
                    n.id,
                    "Conditional element has invalid parent $parent",
                )
            if (n.tag !in knownTags)
                add(
                    Severity.BLOCKED,
                    "SCENE_TAG_UNMODELLED",
                    n.id,
                    "Scene tag ${n.tag} has no scene-state model",
                )
            if (n.tag == "SecondHand" && n.children.count { it.tag in setOf("Sweep", "Tick") } > 1)
                add(
                    Severity.ERROR,
                    "SCENE_HAND_TIMING",
                    n.id,
                    "SecondHand accepts at most one Sweep or Tick",
                )
            if (n.tag in setOf("Sweep", "Tick")) {
                val validParameters =
                    if (n.tag == "Sweep") {
                        n.attrs["frequency"] in setOf("2", "5", "10", "15", "SYNC_TO_DEVICE")
                    } else {
                        listOf("duration", "strength").all { key ->
                            n.attrs[key]?.toDoubleOrNull()?.let {
                                it.isFinite() && it > 0 && it <= 1
                            } == true
                        }
                    }
                if (parent != "SecondHand" || !validParameters || n.children.isNotEmpty()) {
                    add(
                        Severity.ERROR,
                        "SCENE_HAND_TIMING",
                        n.id,
                        "Invalid ${n.tag} placement or parameters",
                    )
                } else {
                    add(
                        Severity.BLOCKED,
                        "SCENE_NATIVE_HAND_TIMING",
                        n.id,
                        "Native Sweep/Tick pacing requires device evidence",
                    )
                }
            }
            if (n.tag == "Localization" && n.attrs["timeZone"]?.isNotBlank() == true)
                add(
                    Severity.BLOCKED,
                    "SCENE_LOCALIZED_CLOCK_UNPROVEN",
                    n.id,
                    "Generic fixture clock is local; scoped time-zone conversion requires a dated semantic contract",
                )
            if (n.tag == "Variant" && n.attrs["mode"] !in setOf("AMBIENT", "ACTIVE"))
                add(
                    Severity.BLOCKED,
                    "SCENE_VARIANT_MODE",
                    n.id,
                    "Unsupported variant mode ${n.attrs["mode"]}",
                )
            if (
                n.tag in setOf("Transform", "Variant") &&
                    n.attrs["target"] !in (numericTargets + setOf("color", "tintColor"))
            )
                add(
                    Severity.BLOCKED,
                    "SCENE_TRANSFORM_TARGET",
                    n.id,
                    "Unmodelled transform target ${n.attrs["target"]}",
                )
            for (expr in n.expressions.values + listOfNotNull(n.expression)) for (v in
                expr.variables) {
                if (v.startsWith("REFERENCE.") && v.substringAfter("REFERENCE.") !in refLocations)
                    add(Severity.ERROR, "SCENE_REFERENCE_MISSING", n.id, "Unknown reference [$v]")
                if (
                    v.startsWith("CONFIGURATION.") &&
                        v.substringAfter("CONFIGURATION.").substringBefore('.') !in confById
                )
                    add(Severity.ERROR, "SCENE_CONFIG_MISSING", n.id, "Unknown configuration [$v]")
                if (
                    !v.startsWith("REFERENCE.") &&
                        !v.startsWith("CONFIGURATION.") &&
                        v !in baseSources &&
                        !hourForecast.matches(v)
                )
                    add(
                        Severity.BLOCKED,
                        "SCENE_SOURCE_UNMODELLED",
                        n.id,
                        "No documented fixture implementation for [$v]",
                    )
            }
            if (n.tag == "Condition") {
                val blocks = n.children.filter { it.tag == "Expressions" }
                val expressions = blocks.flatMap { it.children }
                val branches = n.children.filter { it.tag == "Compare" || it.tag == "Default" }
                if (
                    blocks.size != 1 ||
                        n.children.firstOrNull()?.tag != "Expressions" ||
                        expressions.isEmpty() ||
                        expressions.any {
                            it.tag != "Expression" || it.attrs["name"].isNullOrBlank()
                        } ||
                        branches.none { it.tag == "Compare" } ||
                        n.children.any { it.tag !in setOf("Expressions", "Compare", "Default") }
                )
                    add(
                        Severity.ERROR,
                        "SCENE_CONDITION_STRUCTURE",
                        n.id,
                        "Condition requires one leading nonempty Expressions block and at least one Compare",
                    )
                if (
                    branches.count { it.tag == "Default" } > 1 ||
                        branches.dropLast(1).any { it.tag == "Default" }
                )
                    add(
                        Severity.ERROR,
                        "SCENE_CONDITION_DEFAULT_ORDER",
                        n.id,
                        "At most one Default, after all Compare branches",
                    )
                val names = expressions.mapNotNull { it.attrs["name"] }
                if (names.distinct().size != names.size)
                    add(
                        Severity.ERROR,
                        "SCENE_CONDITION_DUPLICATE",
                        n.id,
                        "Duplicate expression name",
                    )
                n.children
                    .filter { it.tag == "Compare" || it.tag == "Default" }
                    .forEach {
                        if (it.tag == "Compare" && it.attrs["expression"] !in names)
                            add(
                                Severity.ERROR,
                                "SCENE_CONDITION_REFERENCE",
                                it.id,
                                "Compare refers to undefined local expression",
                            )
                        if (it.children.size != 1)
                            add(
                                Severity.ERROR,
                                "SCENE_BRANCH_CHILD_COUNT",
                                it.id,
                                "Compare/Default must contain exactly one scene element tree; found ${it.children.size}",
                            )
                        compareSeen[it.id] = 0
                        branchParentSeen[it.id] = 0
                    }
            }
            n.children.forEach { inspect(it, n.tag) }
        }
        scene.forEach { inspect(it) }
        val graph = linkedMapOf<String, Set<String>>()
        fun collectRefDeps(n: SceneNode, ancestors: Set<String>) {
            val own =
                (n.expressions.values +
                        listOfNotNull(n.expression) +
                        n.children
                            .filter { it.tag == "Transform" || it.tag == "Variant" }
                            .flatMap { it.expressions.values })
                    .flatMap { it.variables }
                    .filter { it.startsWith("REFERENCE.") }
                    .map { it.substringAfter("REFERENCE.") }
                    .toSet()
            val deps = ancestors + own
            for (ref in n.children.filter { it.tag == "Reference" }) graph[
                ref.attrs["name"].orEmpty()] = deps
            // Branch visibility expressions can gate references below.
            val cond =
                n.children
                    .filter { it.tag == "Expressions" }
                    .flatMap { it.children }
                    .flatMap { it.expression?.variables.orEmpty() }
                    .filter { it.startsWith("REFERENCE.") }
                    .map { it.substringAfter("REFERENCE.") }
            n.children.filter { it.tag != "Reference" }.forEach { collectRefDeps(it, deps + cond) }
        }
        scene.forEach { collectRefDeps(it, emptySet()) }
        // Only dependency cycles introduced by ancestor visibility/transform gates are flagged;
        // forward references outside the model are separately BLOCKED at evaluation time.
        val visiting = mutableSetOf<String>()
        val visited = mutableSetOf<String>()
        fun visitRef(name: String, depth: Int) {
            if (name in visiting) {
                add(
                    Severity.BLOCKED,
                    "SCENE_REFERENCE_CYCLE",
                    refLocations[name] ?: "/WatchFace/Scene",
                    "Reference dependency cycle includes $name",
                )
                return
            }
            if (name in visited || depth > MAX_DEPTH) return
            visiting += name
            graph[name].orEmpty().filter { it in graph }.forEach { visitRef(it, depth + 1) }
            visiting -= name
            visited += name
        }
        graph.keys.forEach { visitRef(it, 0) }
        val fixtures = linkedMapOf<String, Fixture>()
        var fixturePlanTruncated = false
        val normalDay = LocalDate.of(2026, 12, 28)
        val days =
            listOf(
                normalDay,
                LocalDate.of(2024, 2, 29),
                LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 12, 31),
            )
        fun sample(
            mode: String,
            sec: Int,
            milli: Int,
            profile: Int,
            cfg: Map<String, String>,
            label: String,
            day: LocalDate = normalDay,
        ) {
            if (fixtures.size >= MAX_SCENARIOS) {
                fixturePlanTruncated = true
                return
            }
            val f = Fixture(label, mode, Math.floorMod(sec, 86400), milli, day, profile, cfg)
            fixtures.putIfAbsent("$mode|${f.seconds}|$milli|$day|$profile|$cfg", f)
        }
        sample("PREVIEW", preview, 0, 1, def, "metadata-preview")
        for (mode in listOf("ACTIVE", "AMBIENT")) {
            for (profile in 0..5) sample(
                mode,
                preview,
                0,
                profile,
                def,
                "provider-profile",
                days[profile % days.size],
            )
            for (sec in listOf(0, 1, 21599, 21600, 43199, 43200, 64799, 64800, 86399)) sample(
                mode,
                sec,
                999,
                1,
                def,
                "clock-boundary",
            )
            for (m in listOf(0, 1, 80, 250, 479, 480, 500, 999)) sample(
                mode,
                preview,
                m,
                2,
                def,
                "subsecond",
            )
        }
        // Named presets may include combinations not reached by single-option sampling.
        for (preset in namedPresets?.all.orEmpty()) for (mode in
            listOf("ACTIVE", "AMBIENT")) sample(
            mode,
            preview,
            0,
            1,
            baseDefaults + preset.options,
            "flavor:${preset.id}",
        )
        // Prioritize editor and provider coverage over dense clock samples. A small
        // audit budget must never silently skip every non-default palette or provider.
        for (c in configs) for (opt in c.options) if (opt != def[c.id])
            for (mode in listOf("ACTIVE", "AMBIENT")) sample(
                mode,
                preview,
                0,
                1,
                def + (c.id to opt),
                "option:${c.id}=$opt",
            )
        for (mode in listOf("ACTIVE", "AMBIENT")) for (profile in 0..15) sample(
            mode,
            preview,
            0,
            profile,
            def,
            "weather-enum",
            days[profile % days.size],
        )
        // Exercise every integer second, minute-unit digit, day-of-month and weekday
        // across real calendar dates, with explicit month/year/leap rollovers.
        for (i in 0..59) for (mode in listOf("ACTIVE", "AMBIENT")) {
            val date = LocalDate.of(2026, 1, 1 + i % 31)
            sample(mode, (i % 24) * 3600 + i * 60 + i, 0, i % 6, def, "digit-calendar-grid", date)
        }
        for (month in 1..12) for (mode in listOf("ACTIVE", "AMBIENT")) {
            val last = LocalDate.of(2024, month, 1).plusMonths(1).minusDays(1)
            sample(mode, 86399, 999, month % 6, def, "month-end", last)
            sample(mode, 0, 0, month % 6, def, "month-start", last.plusDays(1))
        }
        for (mode in listOf("ACTIVE", "AMBIENT")) {
            sample(mode, 86399, 999, 1, def, "nonleap-february-end", LocalDate.of(2026, 2, 28))
            sample(mode, 0, 0, 1, def, "nonleap-march-start", LocalDate.of(2026, 3, 1))
        }
        // Pair palette selection with other options and provider profiles: palettes often duplicate
        // entire active/AOD trees, so one-at-a-time option testing alone masks errors.
        val paletteOptions = configs.filter {
            it.colors.isNotEmpty() ||
                it.id in setOf("palette", "phosphor", "field_color", "paper", "pigment")
        }
        for (palette in paletteOptions) for (opt in palette.options) if (opt != def[palette.id]) {
            val pCfg = def + (palette.id to opt)
            for (mode in listOf("ACTIVE", "AMBIENT")) {
                for (profile in 0..15) sample(mode, preview, 0, profile, pCfg, "palette+weather")
                for (c in configs) if (c.id != palette.id)
                    for (v in c.options) if (v != def[c.id])
                        sample(mode, preview, 0, 1, pCfg + (c.id to v), "palette+option")
            }
        }
        for (minute in 0 until 1440 step 10) for (mode in listOf("ACTIVE", "AMBIENT")) sample(
            mode,
            minute * 60,
            0,
            (minute / 10) % 6,
            def,
            "clock-grid",
        )
        val requested = fixtures.size
        val boundedBudget =
            minOf(scenarioBudget, (25_000_000 / count.coerceAtLeast(1)).coerceAtLeast(1))
        val used = fixtures.values.take(boundedBudget)
        if (fixturePlanTruncated)
            add(
                Severity.BLOCKED,
                "SCENE_FIXTURE_PLAN_LIMIT",
                "/WatchFace/Scene",
                "Fixture construction reached the bounded plan limit",
            )
        if (used.size < requested)
            add(
                Severity.BLOCKED,
                "SCENE_COVERAGE_BUDGET",
                "/WatchFace/Scene",
                "Only ${used.size}/$requested deterministic fixtures fit scenario budget; coverage incomplete",
            )
        val modeOptions =
            configs
                .flatMap { c ->
                    c.options.flatMap { o ->
                        listOf("ACTIVE", "AMBIENT").map { m -> Triple(m, c.id, o) }
                    }
                }
                .toSet()
        val observedOptions =
            used
                .filter { it.mode != "PREVIEW" }
                .flatMap { f -> f.cfg.map { (id, o) -> Triple(f.mode, id, o) } }
                .toSet()
        val missedOptions = modeOptions - observedOptions
        if (missedOptions.isNotEmpty())
            add(
                Severity.BLOCKED,
                "SCENE_EDITOR_COVERAGE",
                "/WatchFace/UserConfigurations",
                "${observedOptions.size}/${modeOptions.size} mode/option pairs; missing ${missedOptions.take(12).joinToString{(m,id,o)->"$m:$id=$o"}}",
            )
        for (preset in namedPresets?.all.orEmpty()) {
            val cfg = baseDefaults + preset.options
            for (mode in listOf("ACTIVE", "AMBIENT")) if (
                used.none { it.mode == mode && it.cfg == cfg }
            ) {
                add(
                    Severity.BLOCKED,
                    "SCENE_FLAVOR_COVERAGE",
                    "/WatchFace/UserConfigurations/Flavors",
                    "Flavor ${preset.id} combination not sampled in $mode",
                )
            }
        }
        val sampledModes = used.map { it.mode }.toSet()
        if (!sampledModes.containsAll(setOf("ACTIVE", "AMBIENT", "PREVIEW")))
            add(
                Severity.BLOCKED,
                "SCENE_MODE_COVERAGE",
                "/WatchFace/Scene",
                "Missing mode fixtures: ${setOf("ACTIVE","AMBIENT","PREVIEW")-sampledModes}",
            )
        var activeVisible = 0
        var ambientVisible = 0
        var previewVisible = 0
        var evaluated = 0L
        for (f in used) {
            val refs = mutableMapOf<String, Value>()
            var uncertainVisibility = false
            fun resolve(v: String): Value {
                val profile = f.profile % 6
                val weatherCode = f.profile % 16
                val weatherName =
                    listOf(
                        "Unknown",
                        "Clear",
                        "Cloudy",
                        "Fog",
                        "Heavy rain",
                        "Heavy snow",
                        "Rain",
                        "Snow",
                        "Sunny",
                        "Thunderstorm",
                        "Sleet",
                        "Light snow",
                        "Light rain",
                        "Mist",
                        "Partly cloudy",
                        "Windy",
                    )[weatherCode]
                val seconds = f.seconds
                val h = seconds / 3600
                val m = seconds / 60 % 60
                val s = seconds % 60
                fun n(x: Number) = Value.Num(x.toDouble())
                fun st(x: String) = Value.Str(x)
                fun bool(x: Boolean) = Value.Bool(x)
                if (v.startsWith("REFERENCE."))
                    return refs[v.substringAfter("REFERENCE.")]
                        ?: throw Unavailable(
                            "Reference [$v] unavailable in current evaluation order/scope"
                        )
                if (v.startsWith("CONFIGURATION.")) {
                    val p = v.substringAfter("CONFIGURATION.").split('.')
                    val opt = f.cfg[p[0]] ?: throw Unavailable("No configuration [$v]")
                    if (p.size == 1) return st(opt)
                    val col = confById[p[0]]?.colors?.get(opt)?.getOrNull(p[1].toIntOrNull() ?: -1)
                    return col?.let(::st) ?: throw Unavailable("No palette entry [$v] for $opt")
                }
                val forecast = hourForecast.matchEntire(v)
                if (forecast != null)
                    return when (forecast.groupValues[2]) {
                        "TEMPERATURE" -> n(listOf(-25, 0, 18, 37, 45, -1)[profile])
                        "CONDITION" -> n(weatherCode)
                        "CONDITION_NAME" -> st(weatherName)
                        "IS_DAY" -> bool(h in 6..17)
                        "IS_AVAILABLE" -> bool(profile != 0)
                        else -> throw Unavailable("Unsupported forecast [$v]")
                    }
                return when (v) {
                    "HOUR_0_23" -> n(h)
                    "HOUR_0_11" -> n(h % 12)
                    "HOUR_1_12" -> n(if (h % 12 == 0) 12 else h % 12)
                    "HOUR_1_24" -> n(if (h == 0) 24 else h)
                    "HOUR_0_23_Z" -> st("%02d".format(Locale.ROOT, h))
                    "HOUR_1_12_Z" -> st("%02d".format(Locale.ROOT, if (h % 12 == 0) 12 else h % 12))
                    "MINUTE_TENS_DIGIT" -> n(m / 10)
                    "MINUTE_UNITS_DIGIT" -> n(m % 10)
                    "MINUTE_SECOND" -> n(m + s / 60.0)
                    "AMPM_STATE" -> n(if (h < 12) 0 else 1)
                    "AMPM_STRING" -> st(if (h < 12) "AM" else "PM")
                    "MINUTE" -> n(m)
                    "MINUTE_Z" -> st("%02d".format(Locale.ROOT, m))
                    "SECOND_TENS_DIGIT" -> n(s / 10)
                    "SECOND_UNITS_DIGIT" -> n(s % 10)
                    "SECOND" -> n(s)
                    "SECOND_Z" -> st("%02d".format(Locale.ROOT, s))
                    "MILLISECOND" -> n(f.milli)
                    "SECOND_MILLISECOND" -> n(s + f.milli / 1000.0)
                    "SECONDS_IN_DAY" -> n(seconds)
                    "DAY_Z" -> st("%02d".format(Locale.ROOT, f.day.dayOfMonth))
                    "MONTH_Z" -> st("%02d".format(Locale.ROOT, f.day.monthValue))
                    "DAY" -> n(f.day.dayOfMonth)
                    "DAY_OF_YEAR" -> n(f.day.dayOfYear)
                    "YEAR" -> n(f.day.year)
                    "MONTH" -> n(f.day.monthValue)
                    "MONTH_S" ->
                        st(f.day.month.getDisplayName(java.time.format.TextStyle.SHORT, Locale.US))
                    "DAY_OF_WEEK" -> n(f.day.dayOfWeek.value % 7 + 1)
                    "DAY_OF_WEEK_S" ->
                        st(
                            f.day.dayOfWeek.getDisplayName(
                                java.time.format.TextStyle.SHORT,
                                Locale.US,
                            )
                        )
                    "DAYS_IN_MONTH" -> n(f.day.lengthOfMonth())
                    "IS_24_HOUR_MODE" -> bool(profile % 2 == 0)
                    "TIMEZONE_ID" ->
                        st(
                            listOf(
                                "UTC",
                                "Asia/Almaty",
                                "America/New_York",
                                "Europe/London",
                                "Pacific/Auckland",
                                "Asia/Tokyo",
                            )[profile]
                        )
                    "TIMEZONE_OFFSET_MINUTES_DST" -> n(listOf(0, 300, -300, 0, 780, 540)[profile])
                    "BATTERY_PERCENT" -> n(listOf(0, 1, 50, 99, 100, 25)[profile])
                    "HEART_RATE" -> n(listOf(0, 48, 72, 120, 190, 62)[profile])
                    "STEP_COUNT" -> n(listOf(0, 1, 5000, 9999, 10000, 30000)[profile])
                    "STEP_GOAL" -> n(10000)
                    "STEP_PERCENT" -> n(listOf(0, 0, 50, 100, 100, 100)[profile])
                    "BATTERY_CHARGING_STATUS" -> bool(profile == 4)
                    "BATTERY_IS_LOW" -> bool(profile < 2)
                    "WEATHER.TEMPERATURE",
                    "WEATHER.HOURS.3.TEMPERATURE" -> n(listOf(-25, 0, 18, 37, 45, -1)[profile])
                    "WEATHER.DAY_TEMPERATURE_LOW" -> n(listOf(-32, -4, 10, 30, 39, -6)[profile])
                    "WEATHER.DAY_TEMPERATURE_HIGH" -> n(listOf(-15, 3, 23, 42, 50, 5)[profile])
                    "WEATHER.TEMPERATURE_UNIT" -> n(if (profile % 2 == 0) 1 else 2)
                    "WEATHER.IS_ERROR" -> bool(profile == 0 || profile == 5)
                    "WEATHER.IS_AVAILABLE" -> bool(profile != 0)
                    "WEATHER.CONDITION" -> n(weatherCode)
                    "WEATHER.IS_DAY" -> bool(h in 6..17)
                    "WEATHER.CONDITION_NAME" -> st(weatherName)
                    "COMPLICATION.TEXT" -> st(if (profile == 0) "" else "72")
                    "COMPLICATION.TITLE" -> st(if (profile == 0) "" else "HEALTH")
                    "COMPLICATION.MONOCHROMATIC_IMAGE",
                    "COMPLICATION.MONOCHROMATIC_IMAGE_AMBIENT" ->
                        if (profile == 0) Value.Null else st("fixture_image")
                    "COMPLICATION.RANGED_VALUE_VALUE",
                    "COMPLICATION.GOAL_PROGRESS_VALUE" -> n(listOf(0, 1, 50, 99, 100, 25)[profile])
                    "COMPLICATION.RANGED_VALUE_MIN" -> n(0)
                    "COMPLICATION.RANGED_VALUE_MAX",
                    "COMPLICATION.GOAL_PROGRESS_TARGET_VALUE" -> n(100)
                    else -> throw Unavailable("Unknown or unmodelled data source [$v]")
                }
            }
            fun eval(expr: CompiledExpression?, loc: String): Value? {
                if (expr == null) return null
                return try {
                    evaluated++
                    expr.evaluate(::resolve).also {
                        if (it is Value.Num && !it.value.isFinite())
                            throw Invalid("Non-finite numeric result")
                    }
                } catch (e: Unavailable) {
                    add(
                        Severity.BLOCKED,
                        "SCENE_SOURCE_UNAVAILABLE",
                        loc,
                        e.message.orEmpty(),
                        f.witness,
                    )
                    null
                } catch (e: Exception) {
                    add(
                        Severity.ERROR,
                        "SCENE_EVALUATION",
                        loc,
                        e.message ?: e.javaClass.simpleName,
                        f.witness,
                    )
                    null
                }
            }
            fun literal(s: String): Value =
                s.toDoubleOrNull()?.let { Value.Num(it) } ?: Value.Str(s)
            fun numeric(v: Value?): Double? = (v as? Value.Num)?.value
            fun truth(v: Value?): Boolean? =
                when (v) {
                    is Value.Bool -> v.value
                    is Value.Num -> v.value != 0.0
                    else -> null
                }
            fun property(name: String, value: Value?, n: SceneNode, carrier: Boolean) {
                if (name !in numericTargets || value == null) return
                val x = numeric(value)
                if (x == null || !x.isFinite()) {
                    add(
                        Severity.ERROR,
                        "SCENE_GEOMETRY_TYPE",
                        n.id,
                        "$name must evaluate to a finite number",
                        f.witness,
                    )
                    return
                }
                if (name in nonnegative && x < 0 || name == "alpha" && x !in 0.0..255.0)
                    add(
                        Severity.ERROR,
                        "SCENE_GEOMETRY_RANGE",
                        n.id,
                        "$name=$x outside supported range",
                        f.witness,
                    )
                if (!carrier && name in geometry && abs(x) > 1_000_000)
                    add(
                        Severity.ERROR,
                        "SCENE_GEOMETRY_EXTREME",
                        n.id,
                        "$name=$x exceeds conservative geometry bound",
                        f.witness,
                    )
            }
            var visible = 0
            fun defaults(n: SceneNode) {
                if (n.tag == "Reference") {
                    val key = n.attrs["name"].orEmpty()
                    val value = n.attrs["defaultValue"]?.let(::literal)
                    if (value == null)
                        add(
                            Severity.ERROR,
                            "SCENE_REFERENCE_DEFAULT",
                            n.id,
                            "Reference must declare a defaultValue",
                        )
                    else refs[key] = value
                } else n.children.forEach(::defaults)
            }
            fun walk(n: SceneNode, shown: Boolean, complication: Boolean) {
                if (n.tag == "Condition") {
                    val ex =
                        n.children
                            .filter { it.tag == "Expressions" }
                            .flatMap { it.children }
                            .associateBy { it.attrs["name"] }
                    var selected = false
                    var unresolved = false
                    for (ch in n.children.filter { it.tag == "Compare" || it.tag == "Default" }) {
                        if (shown) branchParentSeen[ch.id] = branchParentSeen.getValue(ch.id) + 1
                        if (selected || !shown) {
                            defaults(ch)
                            continue
                        }
                        if (unresolved) {
                            uncertainVisibility = true
                            continue
                        }
                        val value =
                            if (ch.tag == "Default") Value.Bool(true)
                            else eval(ex[ch.attrs["expression"]]?.expression, ch.id)
                        val b = truth(value)
                        if (value != null && b == null)
                            add(
                                Severity.ERROR,
                                "SCENE_CONDITION_TYPE",
                                ch.id,
                                "Condition result must be boolean or numeric, got ${value::class.simpleName}",
                                f.witness,
                            )
                        if (b == null) {
                            unresolved = true
                            uncertainVisibility = true
                            add(
                                Severity.BLOCKED,
                                "SCENE_BRANCH_UNKNOWN",
                                ch.id,
                                "Condition branch could not be resolved",
                                f.witness,
                            )
                        } else if (b) {
                            selected = true
                            compareSeen[ch.id] = compareSeen.getValue(ch.id) + 1
                            ch.children.forEach { walk(it, true, complication) }
                        } else defaults(ch)
                    }
                    return
                }
                if (n.tag in excluded) return
                if (!shown) {
                    defaults(n)
                    return
                }
                if (n.tag == "Complication" && complication) {
                    val chosen =
                        when (f.profile % 6) {
                            0 -> "EMPTY"
                            1 -> "SHORT_TEXT"
                            2 -> "RANGED_VALUE"
                            3 -> "MONOCHROMATIC_IMAGE"
                            4 -> "GOAL_PROGRESS"
                            else -> "LONG_TEXT"
                        }
                    if (n.attrs["type"] != chosen) {
                        defaults(n)
                        return
                    }
                }
                val p =
                    n.attrs
                        .mapValues { (k, v) ->
                            if (k in n.expressions) eval(n.expressions[k], "${n.id}/@$k")
                            else literal(v)
                        }
                        .toMutableMap()
                val carrier = n.children.any { it.tag == "Reference" }
                for (ch in n.children.filter { it.tag == "Transform" || it.tag == "Variant" }) {
                    if (
                        ch.tag == "Variant" &&
                            (ch.attrs["mode"] == "AMBIENT") != (f.mode == "AMBIENT")
                    )
                        continue
                    if (ch.tag == "Variant" && ch.attrs["mode"] !in setOf("AMBIENT", "ACTIVE")) {
                        add(
                            Severity.BLOCKED,
                            "SCENE_VARIANT_MODE",
                            ch.id,
                            "Unsupported variant mode ${ch.attrs["mode"]}",
                            f.witness,
                        )
                        continue
                    }
                    val target = ch.attrs["target"].orEmpty()
                    val v =
                        ch.expressions["value"]?.let { eval(it, ch.id) }
                            ?: ch.attrs["value"]
                                ?.takeUnless { it.contains('[') || ch.tag == "Transform" }
                                ?.let(::literal)
                    if (v == null) {
                        add(
                            Severity.BLOCKED,
                            "SCENE_PROPERTY_UNKNOWN",
                            ch.id,
                            "Cannot establish $target",
                            f.witness,
                        )
                        p[target] = null
                    } else p[target] = v
                }
                p.forEach { (k, v) -> if (shown || carrier) property(k, v, n, carrier) }
                val visibilityKnown =
                    listOf("alpha", "scaleX", "scaleY").all {
                        !p.containsKey(it) || numeric(p[it]) != null
                    }
                if (!visibilityKnown) uncertainVisibility = true
                val show =
                    shown &&
                        visibilityKnown &&
                        (numeric(p["alpha"]) ?: 255.0) > 0 &&
                        (numeric(p["scaleX"]) ?: 1.0) != 0.0 &&
                        (numeric(p["scaleY"]) ?: 1.0) != 0.0
                for (ch in n.children.filter { it.tag == "Reference" }) {
                    if (!show) {
                        if (visibilityKnown) defaults(ch)
                        continue
                    }
                    val key = ch.attrs["name"].orEmpty()
                    val src = ch.attrs["source"].orEmpty()
                    val value = p[src]
                    if (value == null)
                        add(
                            Severity.BLOCKED,
                            "SCENE_REFERENCE_VALUE",
                            ch.id,
                            "Cannot establish reference $key from source $src",
                            f.witness,
                        )
                    else refs[key] = value
                }
                if (
                    show &&
                        n.tag in
                            setOf(
                                "PartDraw",
                                "PartImage",
                                "PartText",
                                "PartAnimatedImage",
                                "AnalogClock",
                                "DigitalClock",
                            ) &&
                        !carrier &&
                        numeric(p["width"]) != 0.0 &&
                        numeric(p["height"]) != 0.0
                )
                    visible++
                if (show && n.tag == "Template") {
                    val para = n.children.filter { it.tag == "Parameter" }
                    val matched =
                        percent
                            .findAll(n.text)
                            .map { it.value }
                            .filter { it != "%%" && it != "%n" }
                            .toList()
                    if (
                        n.text.matches(Regex("[a-z][a-z0-9_]*")) &&
                            matched.isEmpty() &&
                            para.isNotEmpty()
                    ) {
                        add(
                            Severity.BLOCKED,
                            "SCENE_TEMPLATE_RESOURCE",
                            n.id,
                            "Template resource requires string-table verification",
                            f.witness,
                        )
                        return
                    }
                    if (
                        n.text.length > 8192 ||
                            matched.any {
                                Regex("[0-9]+").findAll(it).any { d ->
                                    (d.value.toIntOrNull() ?: Int.MAX_VALUE) > 4096
                                }
                            }
                    ) {
                        add(
                            Severity.BLOCKED,
                            "SCENE_TEMPLATE_BUDGET",
                            n.id,
                            "Template format width/precision or length exceeds safe bounds",
                            f.witness,
                        )
                        return
                    }
                    if (matched.size != para.size)
                        add(
                            Severity.ERROR,
                            "SCENE_TEMPLATE_ARITY",
                            n.id,
                            "Template expects ${matched.size} values, supplied ${para.size}",
                            f.witness,
                        )
                    if (matched.size == para.size) {
                        val args = para.mapIndexed { i, ch ->
                            val v = eval(ch.expressions["expression"], ch.id)
                            when (matched[i].last().lowercaseChar()) {
                                'd',
                                'o',
                                'x' ->
                                    if (v is Value.Num) v.value.toLong()
                                    else
                                        v?.let {
                                            throwTemplateType(n.id, matched[i], f.witness, ::add)
                                        }
                                'f',
                                'e',
                                'g',
                                'a' ->
                                    if (v is Value.Num) v.value
                                    else
                                        v?.let {
                                            throwTemplateType(n.id, matched[i], f.witness, ::add)
                                        }
                                else ->
                                    when (v) {
                                        is Value.Num -> v.value
                                        is Value.Str -> v.value
                                        is Value.Bool -> v.value
                                        Value.Null -> null
                                        null -> null
                                    }
                            }
                        }
                        if (args.none { it == null })
                            try {
                                val output =
                                    String.format(Locale.ROOT, n.text, *args.toTypedArray())
                                if (output.length > 16_384)
                                    add(
                                        Severity.BLOCKED,
                                        "SCENE_TEMPLATE_OUTPUT_LIMIT",
                                        n.id,
                                        "Formatted text exceeds bounded output size",
                                        f.witness,
                                    )
                            } catch (e: Exception) {
                                add(
                                    Severity.ERROR,
                                    "SCENE_TEMPLATE_FORMAT",
                                    n.id,
                                    "Invalid template formatting: ${e.message}",
                                    f.witness,
                                )
                            }
                    }
                }
                n.children
                    .filter { it.tag !in setOf("Transform", "Variant", "Reference", "Parameter") }
                    .forEach {
                        // Walk hidden nodes for references only; their branches need not be
                        // visible.
                        if (show) walk(it, true, complication || n.tag == "ComplicationSlot")
                        else if (visibilityKnown) defaults(it)
                    }
            }
            scene.forEach { walk(it, true, false) }
            when (f.mode) {
                "ACTIVE" -> activeVisible += visible
                "AMBIENT" -> ambientVisible += visible
                else -> previewVisible += visible
            }
            if (visible == 0)
                add(
                    if (uncertainVisibility) Severity.BLOCKED else Severity.ERROR,
                    "SCENE_EMPTY",
                    "/WatchFace/Scene",
                    "No visible draw/image/text parts in ${f.mode}",
                    f.witness,
                )
        }
        for ((loc, seen) in compareSeen) if (seen == 0 && (branchParentSeen[loc] ?: 0) > 0)
            add(
                Severity.BLOCKED,
                "SCENE_BRANCH_UNCOVERED",
                loc,
                "No sampled reachable fixture selected this branch; not proven dead or safe",
            )
        add(
            Severity.INFO,
            "SCENE_COVERAGE",
            "/WatchFace/Scene",
            "Deterministic fixture evaluation: ${used.size}/$requested fixtures, $evaluated expressions, ${compareSeen.count{it.value>0}}/${compareSeen.size} branches selected. Visible parts totals active=$activeVisible ambient=$ambientVisible preview=$previewVisible. Not pixel/device certification.",
        )
        return findings.values.toList()
    }

    private fun throwTemplateType(
        loc: String,
        fmt: String,
        witness: String,
        add: (Severity, String, String, String, String?) -> Unit,
    ): Any? {
        add(
            Severity.ERROR,
            "SCENE_TEMPLATE_TYPE",
            loc,
            "Numeric placeholder $fmt received a non-numeric value",
            witness,
        )
        return null
    }
}
