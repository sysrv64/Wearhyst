// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.IdentityHashMap
import java.util.Locale
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.xpath.XPathConstants
import javax.xml.xpath.XPathFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.w3c.dom.NodeList

/**
 * Per-face semantic scenario assertions over actual WFF XML, NOT a device renderer. Conditions,
 * ancestor alpha, transformations, and resource selection are evaluated. Pixels, typography,
 * device-picker screenshot and OEM rendering are not proven.
 */
object ContractVerifier {
    private const val MAX_XML = 16 * 1024 * 1024
    private const val MAX_CONTRACT = 512 * 1024
    private const val MAX_NODES = 80000
    private const val MAX_SCENARIOS = 128
    private const val MAX_ASSERTIONS = 512

    private class Invalid(message: String) : RuntimeException(message)

    private class Unsupported(message: String) : RuntimeException(message)

    fun verify(xml: ByteArray, contract: Path): List<Finding> =
        try {
            if (Files.size(contract) > MAX_CONTRACT)
                throw Unsupported("Contract size exceeds budget")
            verify(xml, Files.readAllBytes(contract), contract.toString())
        } catch (e: Exception) {
            listOf(
                Finding(
                    Severity.BLOCKED,
                    "CONTRACT_INPUT",
                    contract.toString(),
                    e.message ?: "Contract unreadable",
                )
            )
        }

    fun verify(xml: ByteArray, contract: ByteArray, location: String = "contract"): List<Finding> {
        val out = mutableListOf<Finding>()
        try {
            if (xml.size > MAX_XML || contract.size > MAX_CONTRACT)
                throw Unsupported("XML size exceeds budget")
            val face = parse(xml)
            val spec = parse(contract)
            if (
                face.tagName != "WatchFace" ||
                    spec.tagName != "WffContract" ||
                    spec.attr("version") != "1"
            )
                throw Invalid("Expected WatchFace and WffContract version=1")
            val all = descendants(face)
            val definitions = all.filter { it.tagName == "Reference" }.groupBy { it.attr("name") }
            val scenarios = spec.children()
            if (
                scenarios.isEmpty() ||
                    scenarios.size > MAX_SCENARIOS ||
                    scenarios.any { it.tagName != "Scenario" }
            )
                throw Invalid("Expected 1..$MAX_SCENARIOS Scenario children")
            if (scenarios.map { it.required("id") }.distinct().size != scenarios.size)
                throw Invalid("Duplicate scenario id")
            if (scenarios.sumOf { it.children().size } > 2048)
                throw Unsupported("Total fixture/assertion budget exceeded")
            val xpath =
                XPathFactory.newInstance()
                    .apply { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
                    .newXPath()
            val selectors = mutableMapOf<String, List<Element>>()
            fun select(query: String): List<Element> =
                selectors.getOrPut(query) {
                    if (
                        query.length > 1024 ||
                            !query.startsWith("/WatchFace") && !query.startsWith("//")
                    )
                        throw Invalid("Selector must be an absolute, bounded XPath")
                    val list =
                        xpath.evaluate(query, face.ownerDocument, XPathConstants.NODESET)
                            as NodeList
                    if (list.length > MAX_NODES) throw Unsupported("Selector result exceeds budget")
                    (0 until list.length).map {
                        list.item(it) as? Element
                            ?: throw Invalid("Selectors must return only elements")
                    }
                }
            var asserted = 0
            var total = 0
            for (scenario in scenarios) {
                val id = scenario.required("id")
                val mode = scenario.required("mode")
                val time = scenario.required("time")
                val context = "$location#$id"
                val witness =
                    "mode=$mode time=$time" +
                        scenario
                            .attr("date")
                            .takeIf { it.isNotEmpty() }
                            ?.let { " date=$it" }
                            .orEmpty()
                try {
                    val state = State(face, all, definitions, scenario)
                    val checks = scenario.children().filterNot { it.tagName == "Set" }
                    if (checks.isEmpty() || checks.size > MAX_ASSERTIONS)
                        throw Invalid("Expected nonempty bounded assertions")
                    for (check in checks) {
                        total++
                        val checkName =
                            check.attr("id").ifEmpty {
                                check.tagName +
                                    ": " +
                                    check.attr("select").ifEmpty { check.attr("name") }
                            }
                        try {
                            when (check.tagName) {
                                "Visible" -> {
                                    val selected = select(check.required("select"))
                                    if (selected.isEmpty())
                                        throw Invalid(
                                            "Selector found no element, even hidden; check stale selector"
                                        )
                                    val actual = selected.count { state.visible(it) }
                                    val expected =
                                        check.required("count").toIntOrNull()
                                            ?: throw Invalid("Invalid count")
                                    if (expected < 0) throw Invalid("Negative count")
                                    if (actual != expected)
                                        throw Invalid(
                                            "Expected $expected visible elements, got $actual of ${selected.size}"
                                        )
                                }
                                "Reference" -> {
                                    val value = state.resolve("REFERENCE." + check.required("name"))
                                    compare(value, check)
                                }
                                "Value" -> {
                                    val value = state.eval(check.required("expression"))
                                    compare(value, check)
                                }
                                "Attribute" -> {
                                    val visible =
                                        select(check.required("select")).filter {
                                            state.visible(it)
                                        }
                                    if (visible.size != 1)
                                        throw Invalid(
                                            "Expected one visible element, got ${visible.size}"
                                        )
                                    compare(
                                        state.property(visible.single(), check.required("target")),
                                        check,
                                    )
                                }
                                "Resources" -> {
                                    val selected = select(check.required("select"))
                                    if (selected.isEmpty())
                                        throw Invalid("Selector matched no elements")
                                    val actual =
                                        selected
                                            .filter { state.visible(it) }
                                            .map {
                                                if (it.tagName != "Image")
                                                    throw Invalid(
                                                        "Resource assertions must select Image leaves"
                                                    )
                                                it.required("resource").also { r ->
                                                    if (r.startsWith("["))
                                                        throw Unsupported(
                                                            "Dynamic resource expression is not a static Image selection"
                                                        )
                                                }
                                            }
                                    val expected =
                                        check.required("equals").split(" ").filter {
                                            it.isNotEmpty()
                                        }
                                    if (actual != expected)
                                        throw Invalid(
                                            "Expected resources ${expected.joinToString(" ")}, got ${actual.joinToString(" ")}"
                                        )
                                }
                                "TextValue" -> {
                                    val selected =
                                        select(check.required("select")).filter {
                                            state.visible(it)
                                        }
                                    if (selected.size != 1)
                                        throw Invalid(
                                            "Expected one visible text leaf, got ${selected.size}"
                                        )
                                    val e = selected.single()
                                    val value =
                                        if (e.tagName == "Template") {
                                            val format =
                                                (0 until e.childNodes.length)
                                                    .map { e.childNodes.item(it) }
                                                    .filter {
                                                        it.nodeType in
                                                            setOf(
                                                                Node.TEXT_NODE,
                                                                Node.CDATA_SECTION_NODE,
                                                            )
                                                    }
                                                    .joinToString("") { it.nodeValue }
                                                    .trim()
                                            if (format != "%s")
                                                throw Unsupported(
                                                    "Only single string template assertions are supported"
                                                )
                                            val parameter =
                                                e.children().singleOrNull()?.takeIf {
                                                    it.tagName == "Parameter"
                                                }
                                                    ?: throw Invalid(
                                                        "Expected one template parameter"
                                                    )
                                            state.eval(parameter.required("expression"), parameter)
                                                as? Value.Str
                                                ?: throw Invalid(
                                                    "String template must have string data"
                                                )
                                        } else {
                                            if (
                                                e.tagName !in setOf("Text", "Font") ||
                                                    e.children().isNotEmpty()
                                            )
                                                throw Unsupported("Not a literal text leaf")
                                            Value.Str(e.textContent.trim())
                                        }
                                    compare(value, check)
                                }
                                "StaticText" -> {
                                    val selected =
                                        select(check.required("select")).filter {
                                            state.visible(it)
                                        }
                                    if (selected.size != 1)
                                        throw Invalid(
                                            "Expected one visible literal text leaf, got ${selected.size}"
                                        )
                                    val e = selected.single()
                                    if (
                                        e.tagName !in setOf("Text", "CDATA", "Font") ||
                                            e.children().isNotEmpty()
                                    )
                                        throw Unsupported(
                                            "Only literal leaf text is proven; template/device typography requires renderer verification"
                                        )
                                    if (e.textContent.trim() != check.required("equals"))
                                        throw Invalid("Literal text mismatch")
                                }
                                "DeviceRender" ->
                                    throw Unsupported(
                                        "Device rendering evidence required: " +
                                            check.required("reason")
                                    )
                                else -> throw Invalid("Unknown assertion ${check.tagName}")
                            }
                            asserted++
                        } catch (e: Unsupported) {
                            out +=
                                Finding(
                                    Severity.BLOCKED,
                                    "CONTRACT_UNPROVEN",
                                    "$context/$checkName",
                                    e.message.orEmpty(),
                                    witness,
                                )
                        } catch (e: Exception) {
                            out +=
                                Finding(
                                    Severity.ERROR,
                                    "CONTRACT_ASSERTION",
                                    "$context/$checkName",
                                    e.message.orEmpty(),
                                    witness,
                                )
                        }
                    }
                } catch (e: Unsupported) {
                    out +=
                        Finding(
                            Severity.BLOCKED,
                            "CONTRACT_SCENARIO",
                            context,
                            e.message.orEmpty(),
                            witness,
                        )
                } catch (e: Exception) {
                    out +=
                        Finding(
                            Severity.ERROR,
                            "CONTRACT_SCENARIO",
                            context,
                            e.message.orEmpty(),
                            witness,
                        )
                }
            }
            out +=
                Finding(
                    Severity.INFO,
                    "CONTRACT_COVERAGE",
                    location,
                    "$asserted/$total declarative assertions passed; not a pixel/device-render proof",
                )
        } catch (e: Unsupported) {
            out += Finding(Severity.BLOCKED, "CONTRACT_BUDGET", location, e.message.orEmpty())
        } catch (e: Exception) {
            out += Finding(Severity.ERROR, "CONTRACT_INVALID", location, e.message.orEmpty())
        }
        return out
    }

    private fun compare(value: Value, check: Element) {
        val expected = check.required("equals")
        val yes =
            when (value) {
                is Value.Num -> {
                    val n =
                        expected.toDoubleOrNull()?.takeIf { it.isFinite() }
                            ?: throw Invalid("Expected finite numeric literal")
                    val epsilon =
                        check
                            .attr("epsilon")
                            .ifEmpty { "0.000001" }
                            .toDoubleOrNull()
                            ?.takeIf { it.isFinite() && it >= 0 }
                            ?: throw Invalid("Invalid epsilon")
                    value.value.isFinite() && kotlin.math.abs(value.value - n) <= epsilon
                }
                is Value.Str -> value.value == expected
                Value.Null -> throw Unsupported("Null value cannot prove assertion")
                is Value.Bool ->
                    expected in setOf("true", "false") && value.value == expected.toBooleanStrict()
            }
        if (!yes) throw Invalid("Expected $expected, got $value")
    }

    private fun parse(bytes: ByteArray): Element {
        val f = DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = true
        f.isXIncludeAware = false
        f.isExpandEntityReferences = false
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        f.setFeature("http://xml.org/sax/features/external-general-entities", false)
        f.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        return f.newDocumentBuilder().parse(ByteArrayInputStream(bytes)).documentElement.also {
            descendants(it)
        }
    }

    private fun descendants(root: Element): List<Element> {
        val result = ArrayList<Element>()
        fun visit(e: Element, depth: Int) {
            if (depth > 96 || result.size >= MAX_NODES)
                throw Unsupported("XML structure exceeds budget")
            result += e
            e.children().forEach { visit(it, depth + 1) }
        }
        visit(root, 0)
        return result
    }

    private fun Element.children(): List<Element> =
        (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

    private fun Element.attr(name: String): String = getAttribute(name)

    private fun Element.required(name: String): String =
        attr(name).takeIf { it.isNotEmpty() } ?: throw Invalid("$tagName requires $name")

    private class State(
        face: Element,
        all: List<Element>,
        private val defs: Map<String, List<Element>>,
        scenario: Element,
    ) {
        private val mode = scenario.required("mode")
        private val values = mutableMapOf<String, Value>()
        private val refCache = mutableMapOf<String, Value>()
        private val resolving = mutableSetOf<String>()
        private val vis = IdentityHashMap<Element, Boolean>()
        private val expressions = HashMap<String, CompiledExpression>()
        private val localizedCache = mutableMapOf<String, Map<String, Value>>()
        private var fixtureInstant: Instant? = null

        private fun clockValues(clock: LocalTime): Map<String, Value> {
            fun n(i: Number) = Value.Num(i.toDouble())
            fun st(x: String) = Value.Str(x)
            fun z(x: Int) = st("%02d".format(Locale.ROOT, x))
            val h = clock.hour
            val h12 = if (h % 12 == 0) 12 else h % 12
            val m = clock.minute
            val s = clock.second
            val milli = clock.nano / 1000000
            return mapOf(
                "HOUR_0_23" to n(h),
                "HOUR_1_24" to n(if (h == 0) 24 else h),
                "HOUR_0_11" to n(h % 12),
                "HOUR_1_12" to n(h12),
                "HOUR_0_23_Z" to z(h),
                "HOUR_1_12_Z" to z(h12),
                "MINUTE" to n(m),
                "MINUTE_Z" to z(m),
                "MINUTE_TENS_DIGIT" to n(m / 10),
                "MINUTE_UNITS_DIGIT" to n(m % 10),
                "SECOND" to n(s),
                "SECOND_Z" to z(s),
                "SECOND_TENS_DIGIT" to n(s / 10),
                "SECOND_UNITS_DIGIT" to n(s % 10),
                "MILLISECOND" to n(milli),
                "SECOND_MILLISECOND" to n(s + milli / 1000.0),
                "MINUTE_SECOND" to n(m + s / 60.0),
                "SECONDS_IN_DAY" to n(clock.toSecondOfDay()),
                "AMPM_STATE" to n(if (h < 12) 0 else 1),
                "AMPM_STRING" to st(if (h < 12) "AM" else "PM"),
            )
        }

        private fun calendarValues(date: LocalDate): Map<String, Value> {
            fun n(i: Number) = Value.Num(i.toDouble())
            fun st(x: String) = Value.Str(x)
            fun z(x: Int) = st("%02d".format(Locale.ROOT, x))
            return mapOf(
                "DAY" to n(date.dayOfMonth),
                "DAY_Z" to z(date.dayOfMonth),
                "MONTH" to n(date.monthValue),
                "MONTH_Z" to z(date.monthValue),
                "MONTH_S" to st(date.month.getDisplayName(TextStyle.SHORT, Locale.US)),
                "DAY_OF_YEAR" to n(date.dayOfYear),
                "DAY_OF_WEEK" to n(date.dayOfWeek.value % 7 + 1),
                "DAY_OF_WEEK_S" to st(date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)),
                "DAYS_IN_MONTH" to n(date.lengthOfMonth()),
                "YEAR" to n(date.year),
            )
        }

        private val configs =
            face
                .children()
                .filter { it.tagName == "UserConfigurations" }
                .flatMap { it.children() }
                .filter { it.hasAttribute("id") }
                .associateBy { it.required("id") }

        init {
            if (mode !in setOf("ACTIVE", "AMBIENT", "PREVIEW")) throw Invalid("Unknown mode $mode")
            val declaredTime = scenario.required("time")
            val preview = all.filter {
                it.tagName == "Metadata" && it.attr("key") == "PREVIEW_TIME"
            }
            val time =
                if (declaredTime == "metadata") {
                    if (mode != "PREVIEW" || preview.size != 1)
                        throw Invalid(
                            "Metadata time requires PREVIEW mode and exactly one PREVIEW_TIME"
                        )
                    preview.single().required("value")
                } else declaredTime
            val clock =
                try {
                    LocalTime.parse(time)
                } catch (e: Exception) {
                    throw Invalid("Invalid time: $time")
                }
            values.putAll(clockValues(clock))
            val date =
                scenario
                    .attr("date")
                    .takeIf { it.isNotEmpty() }
                    ?.let { raw ->
                        try {
                            LocalDate.parse(raw)
                        } catch (e: Exception) {
                            throw Invalid("Invalid date: $raw")
                        }
                    }
            if (date != null) values.putAll(calendarValues(date))
            // Explicit zone plus coherent date defines an unambiguous physical instant.
            scenario
                .attr("zone")
                .takeIf { it.isNotEmpty() }
                ?.let { raw ->
                    if (date == null) throw Invalid("Scenario zone requires date")
                    val zone =
                        try {
                            ZoneId.of(raw)
                        } catch (e: Exception) {
                            throw Invalid("Invalid scenario zone: $raw")
                        }
                    val local = date.atTime(clock)
                    val offsets = zone.rules.getValidOffsets(local)
                    if (offsets.size != 1)
                        throw Invalid(
                            "Ambiguous or nonexistent local time; use an unambiguous scenario zone such as UTC"
                        )
                    fixtureInstant = local.toInstant(offsets.single())
                    values["TIMEZONE_ID"] = Value.Str(zone.id)
                    values["TIMEZONE_OFFSET_MINUTES_DST"] =
                        Value.Num(offsets.single().totalSeconds / 60.0)
                }
            val derived = values.toMap()
            for ((id, cfg) in configs) if (cfg.hasAttribute("defaultValue"))
                values["CONFIGURATION.$id"] = Value.Str(cfg.attr("defaultValue"))
            val assigned = mutableSetOf<String>()
            for (set in scenario.children().filter { it.tagName == "Set" }) {
                val key = set.required("name")
                if (!assigned.add(key) || key.startsWith("REFERENCE."))
                    throw Invalid("Duplicate or protected fixture source $key")
                // Empty strings explicitly model missing complication text; they
                // are not identical to an absent or unknown fixture source.
                if (!set.hasAttribute("value")) throw Invalid("Set requires value")
                val value = set.attr("value")
                val typed =
                    when (set.required("type")) {
                        "string" -> Value.Str(value)
                        "number" ->
                            Value.Num(
                                value.toDoubleOrNull()?.takeIf { it.isFinite() }
                                    ?: throw Invalid("Invalid numeric fixture")
                            )
                        "boolean" -> Value.Bool(value.toBooleanStrict())
                        else -> throw Invalid("Unknown fixture value type")
                    }
                if (key.startsWith("CONFIGURATION.")) {
                    val cfg =
                        configs[key.substringAfter(".")]
                            ?: throw Invalid("Unknown configuration $key")
                    val options =
                        cfg.children()
                            .map { it.attr("id") }
                            .filter { it.isNotEmpty() }
                            .ifEmpty {
                                if (cfg.tagName == "BooleanConfiguration") listOf("TRUE", "FALSE")
                                else emptyList()
                            }
                    if (typed !is Value.Str || value !in options)
                        throw Invalid("Invalid option $value of $key")
                }
                // Legacy explicit derived values are permitted only if identical.
                // A contract cannot manufacture a different time/date by overriding
                // a derived source independently.
                if (key in derived) {
                    val expected = derived.getValue(key)
                    val match =
                        if (expected is Value.Num && typed is Value.Num)
                            kotlin.math.abs(expected.value - typed.value) < 1e-9
                        else expected == typed
                    if (!match) throw Invalid("Fixture source $key contradicts scenario time/date")
                } else values[key] = typed
            }
        }

        private val localizedKeys by lazy {
            clockValues(LocalTime.MIDNIGHT).keys +
                calendarValues(LocalDate.of(2000, 1, 1)).keys +
                setOf("TIMEZONE_ID", "TIMEZONE_OFFSET_MINUTES_DST")
        }

        private fun resolveAt(key: String, context: Element?): Value {
            if (key !in localizedKeys) return resolve(key)
            var current: Node? = context
            while (current is Element) {
                val tz =
                    current.children().filter {
                        it.tagName == "Localization" && it.attr("timeZone").isNotBlank()
                    }
                if (tz.size > 1) throw Invalid("Ambiguous localized time scope")
                val zone = tz.singleOrNull()?.attr("timeZone")
                if (zone != null) {
                    val instant =
                        fixtureInstant
                            ?: throw Unsupported(
                                "Localized time needs explicit scenario date and zone"
                            )
                    val scoped =
                        localizedCache.getOrPut(zone) {
                            val id =
                                try {
                                    ZoneId.of(zone)
                                } catch (e: Exception) {
                                    throw Unsupported("Unsupported Localization timeZone $zone")
                                }
                            val at = instant.atZone(id)
                            clockValues(at.toLocalTime()) +
                                calendarValues(at.toLocalDate()) +
                                mapOf(
                                    "TIMEZONE_ID" to Value.Str(zone),
                                    "TIMEZONE_OFFSET_MINUTES_DST" to
                                        Value.Num(at.offset.totalSeconds / 60.0),
                                )
                        }
                    return scoped[key] ?: throw Unsupported("Unmodelled localized source $key")
                }
                current = current.parentNode
            }
            return resolve(key)
        }

        fun eval(expression: String, context: Element? = null): Value {
            try {
                return expressions
                    .getOrPut(expression) { WffExpression.compile(expression) }
                    .evaluate { resolveAt(it, context) }
            } catch (e: Unsupported) {
                throw e
            } catch (e: Invalid) {
                throw e
            } catch (e: Exception) {
                throw Unsupported("Expression cannot be proven: ${e.message}")
            }
        }

        fun resolve(key: String): Value {
            values[key]?.let {
                return it
            }
            if (key.startsWith("CONFIGURATION.")) {
                val parts = key.substringAfter('.').split('.')
                if (parts.size == 2) {
                    val cfg =
                        configs[parts[0]] ?: throw Invalid("Missing configuration ${parts[0]}")
                    val chosen =
                        values["CONFIGURATION.${parts[0]}"] as? Value.Str
                            ?: throw Unsupported("Configuration selection missing")
                    val option =
                        cfg.children().singleOrNull { it.attr("id") == chosen.value }
                            ?: throw Invalid("Invalid palette option")
                    val col =
                        option
                            .attr("colors")
                            .split(Regex("\\s+"))
                            .getOrNull(parts[1].toIntOrNull() ?: -1)
                    if (col.isNullOrBlank()) throw Invalid("Missing palette color $key")
                    return Value.Str(col)
                }
            }
            if (!key.startsWith("REFERENCE.")) throw Unsupported("Unspecified source [$key]")
            return refCache[key]
                ?: run {
                    if (!resolving.add(key)) throw Invalid("Reference cycle at $key")
                    try {
                        val candidates =
                            defs[key.substringAfter(".")] ?: throw Invalid("Missing reference $key")
                        if (candidates.size != 1)
                            throw Unsupported("Reference $key has ambiguous definitions")
                        val r = candidates.single()
                        val owner = r.parentNode as Element
                        var ancestor: Node? = owner
                        while (ancestor is Element) {
                            if (
                                ancestor.tagName in
                                    setOf(
                                        "Condition",
                                        "Compare",
                                        "Default",
                                        "Complication",
                                        "ComplicationSlot",
                                    )
                            )
                                throw Unsupported(
                                    "Conditional/provider reference $key is not proven"
                                )
                            ancestor = ancestor.parentNode
                        }
                        property(owner, r.required("source")).also { refCache[key] = it }
                    } finally {
                        resolving.remove(key)
                    }
                }
        }

        fun property(e: Element, target: String): Value {
            val transformations =
                e.children().filter { it.tagName == "Transform" && it.attr("target") == target }
            if (transformations.size > 1) throw Unsupported("Multiple transformations of $target")
            val variants =
                e.children().filter {
                    it.tagName == "Variant" &&
                        it.attr("target") == target &&
                        it.attr("mode") == mode
                }
            if (variants.size > 1) throw Unsupported("Multiple mode variants of $target")
            val applicable = variants.singleOrNull() ?: transformations.singleOrNull()
            if (applicable != null) {
                if (applicable.children().any { it.tagName == "Animation" })
                    throw Unsupported("Animation value of $target is time-dependent")
                val raw = applicable.required("value")
                return if (applicable.tagName == "Variant" && raw.startsWith("#")) Value.Str(raw)
                else eval(raw, e)
            }
            val explicit = e.attr(target)
            if (explicit.isNotEmpty())
                return if (explicit.contains('[')) eval(explicit, e)
                else explicit.toDoubleOrNull()?.let { Value.Num(it) } ?: Value.Str(explicit)
            return when (target) {
                "alpha" -> Value.Num(255.0)
                "scaleX",
                "scaleY" -> Value.Num(1.0)
                else -> throw Unsupported("Missing property $target")
            }
        }

        fun visible(e: Element): Boolean {
            vis[e]?.let {
                return it
            }
            val parent = e.parentNode as? Element
            val result =
                (parent == null || visible(parent)) &&
                    when (e.tagName) {
                        "Compare",
                        "Default" -> branch(e)
                        "Complication",
                        "ComplicationSlot" ->
                            throw Unsupported(
                                "Provider visibility cannot be proven by semantic scenario"
                            )
                        "Transform",
                        "Variant",
                        "Reference",
                        "Expression",
                        "Expressions",
                        "Animation" -> false
                        else ->
                            listOf("alpha", "scaleX", "scaleY").all { key ->
                                val v =
                                    property(e, key) as? Value.Num
                                        ?: throw Unsupported("Non-numeric visibility property $key")
                                v.value.isFinite() && v.value != 0.0
                            }
                    }
            vis[e] = result
            return result
        }

        private fun branch(e: Element): Boolean {
            val p = e.parentNode as? Element ?: throw Invalid("Detached condition branch")
            if (p.tagName != "Condition") throw Invalid("Branch must belong to Condition")
            val names =
                p.children()
                    .filter { it.tagName == "Expressions" }
                    .flatMap { it.children() }
                    .groupBy { it.attr("name") }
            val matches = p.children().filter { it.tagName in setOf("Compare", "Default") }
            for (b in matches) {
                val active =
                    if (b.tagName == "Default") true
                    else {
                        val expression =
                            names[b.required("expression")]?.singleOrNull()
                                ?: throw Invalid("Missing or duplicate local predicate")
                        when (val result = eval(expression.textContent, b)) {
                            is Value.Bool -> result.value
                            is Value.Num -> result.value != 0.0
                            Value.Null -> throw Unsupported("Null condition result")
                            else -> throw Unsupported("Non-boolean condition result")
                        }
                    }
                if (active) return b === e
            }
            return false
        }
    }
}
