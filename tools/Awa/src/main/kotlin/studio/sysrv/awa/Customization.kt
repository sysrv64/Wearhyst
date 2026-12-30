// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.awa

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.StringReader
import java.io.Writer
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

/** A genuinely bound native WFF ColorConfiguration, not inferred artwork colors. */
data class PalettePreset(
    val id: String,
    val displayName: String,
    val colors: List<String>,
    val removable: Boolean,
)

data class PaletteSpec(
    val id: String,
    val defaultId: String,
    val presets: List<PalettePreset>,
) {
    val defaultColors: List<String>
        get() = presets.single { it.id == defaultId }.colors

    fun capacity(removed: Set<String> = emptySet()): Int =
        (100 - presets.count { it.id !in removed }).coerceIn(0, 4)

    // Version marker for saved local options: do not reuse edits if authors
    // changed the preset identifiers, color roles, or original colors.
    val signature: String
        get() =
            id +
                ":" +
                defaultId +
                ":" +
                presets.joinToString(";") {
                    it.id + "=" + it.colors.joinToString(",") + ":" + it.removable
                }
}

data class ListPreset(val id: String, val displayName: String, val removable: Boolean)

data class ListPaletteSpec(
    val id: String,
    val displayName: String,
    val defaultId: String,
    val presets: List<ListPreset>,
) {
    val isPalette: Boolean
        get() = id in listPaletteIds
}

data class SlotSpec(
    val id: Int,
    val types: Set<String>,
    val defaultProvider: String? = null,
    val displayName: String? = null,
)

internal data class CustomizationSpec(
    val palette: PaletteSpec?,
    val slots: List<SlotSpec>,
    val listPalettes: List<ListPaletteSpec>,
)

const val AS_DESIGNED = "AS_DESIGNED"
const val WEARHYST_COUNTDOWN = "WEARHYST_COUNTDOWN"
const val COUNTDOWN_CAPABILITY = "local-countdown-v1"
private const val COUNTDOWN_COMPONENT =
    "studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.CountdownDataSource"
const val PHONE_LIVE_CAPABILITY = "phone-live-v1"
const val WEARHYST_JOURNEY = "WEARHYST_JOURNEY"
const val WEARHYST_DEADLINE = "WEARHYST_DEADLINE"
const val CALENDAR_WINDOW_CAPABILITY = "calendar-window-v2"
const val WEARHYST_CALENDAR_WINDOW = "WEARHYST_CALENDAR_WINDOW"
const val WAYMARK_ROUTE_CAPABILITY = "waymark-route-v2"
const val WEARHYST_WAYMARK_ROUTE = "WEARHYST_WAYMARK_ROUTE"
private const val WAYMARK_ROUTE_COMPONENT =
    "studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.WaymarkRouteDataSource"
private const val CALENDAR_WINDOW_COMPONENT =
    "studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.CalendarWindowDataSource"
private const val JOURNEY_COMPONENT =
    "studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.JourneyDataSource"
private const val DEADLINE_COMPONENT =
    "studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.DeadlineDataSource"

/** Authored semantic slots must not be replaced with unrelated numeric data. */
val SlotSpec.liveProvider: String?
    get() =
        if (types != setOf("RANGED_VALUE", "EMPTY") || defaultProvider != "EMPTY") null
        else
            when (displayName?.removePrefix("@string/")) {
                "live_journey" -> WEARHYST_JOURNEY
                "live_deadline" -> WEARHYST_DEADLINE
                "live_calendar_window" -> WEARHYST_CALENDAR_WINDOW
                "live_waymark_route" -> WEARHYST_WAYMARK_ROUTE
                else -> null
            }

private fun runtimeComponent(provider: String): String? =
    when (provider) {
        WEARHYST_COUNTDOWN -> COUNTDOWN_COMPONENT
        WEARHYST_JOURNEY -> JOURNEY_COMPONENT
        WEARHYST_DEADLINE -> DEADLINE_COMPONENT
        WEARHYST_CALENDAR_WINDOW -> CALENDAR_WINDOW_COMPONENT
        WEARHYST_WAYMARK_ROUTE -> WAYMARK_ROUTE_COMPONENT
        else -> null
    }

private val colorPattern = Regex("#[0-9A-Fa-f]{6}")
private val opaqueArgb = Regex("#[fF]{2}[0-9A-Fa-f]{6}")
private val identifier = Regex("[A-Za-z0-9_.-]{1,80}")
private val typeName = Regex("[A-Z_]{1,40}")
private val listPaletteIds =
    setOf("palette", "phosphor", "field_color", "paper", "pigment", "theme", "color")
private val colorAttrs = setOf("color", "tintColor", "backgroundColor", "colors")
private val configToken = Regex("\\[CONFIGURATION\\.[A-Za-z0-9_.-]+]")

private fun rgb(value: String): String? =
    when {
        colorPattern.matches(value) -> value.uppercase(Locale.ROOT)
        opaqueArgb.matches(value) -> ("#" + value.substring(3)).uppercase(Locale.ROOT)
        else -> null
    }

internal fun parseRgbList(text: String): List<String>? {
    val chunks = text.trim().split(Regex("\\s+"))
    if (chunks.size !in 1..5) return null
    return chunks.map { rgb(it) ?: return null }
}

/**
 * A guaranteed provider type from the native system contract, intersected with the types this
 * specific slot actually renders. Some data sources additionally depend on OEM support, permissions
 * and installed apps; these are defaults for new instances, not commands that change an already
 * user-edited complication.
 */
internal fun providerType(
    provider: String,
    types: Set<String>,
    wff: Int,
    runtimeCapabilities: Set<String>? = null,
): String? {
    if (wff !in 2..5) return null
    val supported =
        when (provider) {
            "EMPTY" -> listOf("EMPTY")
            "WATCH_BATTERY" ->
                listOf("SHORT_TEXT", "RANGED_VALUE", "MONOCHROMATIC_IMAGE", "LONG_TEXT")
            "STEP_COUNT",
            "HEART_RATE",
            "DATE",
            "DAY_AND_DATE" -> listOf("SHORT_TEXT")
            "NEXT_EVENT" -> listOf("SHORT_TEXT", "LONG_TEXT")
            WEARHYST_COUNTDOWN ->
                if (runtimeCapabilities == null || COUNTDOWN_CAPABILITY in runtimeCapabilities)
                    listOf("SHORT_TEXT", "RANGED_VALUE")
                else emptyList()
            WEARHYST_JOURNEY,
            WEARHYST_DEADLINE ->
                if (runtimeCapabilities == null || PHONE_LIVE_CAPABILITY in runtimeCapabilities)
                    listOf("SHORT_TEXT", "RANGED_VALUE")
                else emptyList()
            WEARHYST_CALENDAR_WINDOW ->
                if (
                    runtimeCapabilities == null ||
                        (CALENDAR_WINDOW_CAPABILITY in runtimeCapabilities &&
                            PHONE_LIVE_CAPABILITY in runtimeCapabilities)
                )
                    listOf("RANGED_VALUE")
                else emptyList()
            WEARHYST_WAYMARK_ROUTE ->
                if (
                    runtimeCapabilities == null ||
                        runtimeCapabilities.containsAll(
                            setOf(
                                PHONE_LIVE_CAPABILITY,
                                CALENDAR_WINDOW_CAPABILITY,
                                WAYMARK_ROUTE_CAPABILITY,
                            )
                        )
                )
                    listOf("RANGED_VALUE")
                else emptyList()
            else -> emptyList()
        }
    return supported.firstOrNull { it in types }
}

fun providers(wff: Int): List<String> =
    if (wff in 2..5)
        listOf(
            "EMPTY",
            "WATCH_BATTERY",
            "STEP_COUNT",
            "HEART_RATE",
            "DATE",
            "NEXT_EVENT",
            "DAY_AND_DATE",
        )
    else emptyList()

internal fun providers(slot: SlotSpec, wff: Int, runtimeCapabilities: Set<String>?): List<String> {
    val dedicated = slot.liveProvider
    val candidates =
        if (dedicated != null) {
            // AS_DESIGNED is added separately and preserves the authored primary + EMPTY fallback.
            listOf("EMPTY", dedicated)
        } else {
            providers(wff) + listOf(WEARHYST_COUNTDOWN, WEARHYST_JOURNEY, WEARHYST_DEADLINE)
        }
    return candidates.filter { provider ->
        providerType(provider, slot.types, wff, runtimeCapabilities) != null &&
            (runtimeComponent(provider) == null ||
                "EMPTY" in slot.types ||
                slot.defaultProvider != null)
    }
}

/** Filter obsolete saved preferences, without introducing overrides for untouched slots. */
fun Design.normalizedOptions(
    options: Options,
    wff: Int = 5,
    runtimeCapabilities: Set<String>? = null,
): Options {
    val paletteSpec = palette
    fun normalizedColors(colors: List<String>): List<String>? =
        if (paletteSpec == null || colors.size != paletteSpec.defaultColors.size) null
        else colors.map { rgb(it) ?: return null }
    val removed =
        if (paletteSpec == null) emptySet()
        else
            options.removedPresets
                .filter { id ->
                    paletteSpec.presets.any { it.id == id && it.removable }
                }
                .toSet()
    val overrides =
        if (paletteSpec == null) emptyMap()
        else
            options.presetColors
                .mapNotNull { (id, colors) ->
                    val original =
                        paletteSpec.presets.singleOrNull { it.id == id && it.id !in removed }
                            ?: return@mapNotNull null
                    val normalized = normalizedColors(colors) ?: return@mapNotNull null
                    if (normalized == original.colors) null else id to normalized
                }
                .toMap()
    val reserved = paletteSpec?.presets.orEmpty().map { it.colors }.toSet() + overrides.values
    val usedIds = mutableSetOf<Int>()
    val usedColors = reserved.toMutableSet()
    val inputIds = options.paletteIds.ifEmpty { options.palettes.indices.map { it + 1 } }
    val custom =
        if (paletteSpec == null || inputIds.size != options.palettes.size) emptyList()
        else
            inputIds
                .zip(options.palettes)
                .mapNotNull { (id, colors) ->
                    val normalized = normalizedColors(colors) ?: return@mapNotNull null
                    if (id !in 1..4 || !usedIds.add(id) || !usedColors.add(normalized)) null
                    else id to normalized
                }
                .take(paletteSpec.capacity(removed))
    val ids = custom.map { it.first }.let { if (it == (1..it.size).toList()) emptyList() else it }
    val available =
        paletteSpec?.presets.orEmpty().filterNot { it.id in removed }.map { it.id } +
            custom.map { "awa_" + it.first }
    val selected =
        options.selectedPreset?.takeIf { it in available && it != paletteSpec?.defaultId }
    val listRemoved =
        options.listRemovals
            .mapNotNull { (group, options) ->
                val g = listPalettes.singleOrNull { it.id == group } ?: return@mapNotNull null
                val valid =
                    options.filter { id -> g.presets.any { it.id == id && it.removable } }.toSet()
                if (valid.isEmpty()) null else group to valid
            }
            .toMap()
    val listSelected =
        options.listSelections
            .mapNotNull { (group, id) ->
                val g = listPalettes.singleOrNull { it.id == group } ?: return@mapNotNull null
                if (
                    id != g.defaultId &&
                        id !in listRemoved[group].orEmpty() &&
                        g.presets.any { it.id == id }
                )
                    group to id
                else null
            }
            .toMap()
    val icons =
        options.icons.filter { (id, value) ->
            slotSpecs
                .singleOrNull { it.id == id }
                ?.let { value in providers(it, wff, runtimeCapabilities) } == true
        }
    return Options(
        custom.map { it.second },
        icons,
        overrides,
        removed,
        selected,
        listSelected,
        listRemoved,
        ids,
    )
}

fun Design.providerChoices(
    id: Int,
    wff: Int,
    runtimeCapabilities: Set<String> = emptySet(),
): List<String> =
    listOf(AS_DESIGNED) +
        (slotSpecs.singleOrNull { it.id == id }?.let { providers(it, wff, runtimeCapabilities) }
            ?: emptyList())

/**
 * SAX inspection + targeted streaming rewrite avoids allocating a second DOM for potentially tens
 * of MiB of lowered WFF XML. No regex mutates XML. We only append options to a verified native
 * color configuration and edit an explicit matching real complication's provider policy.
 */
internal object FaceCustomization {
    private const val MAX_XML = 32 * 1024 * 1024
    private const val MAX_ELEMENTS = 300_000
    private const val MAX_DEPTH = 128
    private val unsafeDeclaration = Regex("<!\\s*(DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE)

    private fun source(bytes: ByteArray): String {
        require(bytes.isNotEmpty() && bytes.size <= MAX_XML) {
            "WFF XML exceeds customization limits"
        }
        val text =
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
                .removePrefix("\uFEFF")
        require('\u0000' !in text && !unsafeDeclaration.containsMatchIn(text)) { "Unsafe WFF XML" }
        return text
    }

    private abstract class Handler : DefaultHandler() {
        protected val stack = ArrayList<String>()
        private var count = 0

        final override fun startElement(
            uri: String?,
            localName: String?,
            qName: String,
            attributes: Attributes,
        ) {
            require(
                uri.isNullOrEmpty() &&
                    ':' !in qName &&
                    stack.size < MAX_DEPTH &&
                    ++count <= MAX_ELEMENTS
            ) {
                "Invalid or excessive WFF structure"
            }
            if (stack.isEmpty()) require(qName == "WatchFace") { "Expected WatchFace root" }
            element(qName, attributes)
            stack.add(qName)
        }

        final override fun endElement(uri: String?, localName: String?, qName: String) {
            require(stack.lastOrNull() == qName)
            finish(qName)
            stack.removeAt(stack.lastIndex)
        }

        protected abstract fun element(name: String, a: Attributes)

        protected abstract fun finish(name: String)

        override fun processingInstruction(target: String?, data: String?) {
            throw SAXException("Processing instructions are not allowed")
        }

        override fun error(e: SAXParseException) {
            throw e
        }

        override fun fatalError(e: SAXParseException) {
            throw e
        }
    }

    private fun parse(text: String, handler: DefaultHandler) {
        val factory =
            SAXParserFactory.newInstance().apply {
                isNamespaceAware = true
                try {
                    isXIncludeAware = false
                } catch (_: Exception) {}
            }
        for ((key, value) in
            mapOf(
                "http://apache.org/xml/features/disallow-doctype-decl" to true,
                "http://xml.org/sax/features/external-general-entities" to false,
                "http://xml.org/sax/features/external-parameter-entities" to false,
                "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false,
                "http://javax.xml.XMLConstants/feature/secure-processing" to true,
            )) try {
            factory.setFeature(key, value)
        } catch (_: Exception) {}
        val reader = factory.newSAXParser().xmlReader
        reader.entityResolver =
            org.xml.sax.EntityResolver { _, _ ->
                throw SAXException("External entities prohibited")
            }
        reader.contentHandler = handler
        reader.errorHandler = handler
        reader.parse(InputSource(StringReader(text)))
    }

    private class Config(
        val id: String,
        val displayName: String,
        val defaultId: String,
        val color: Boolean,
    ) {
        val choices = LinkedHashMap<String, Pair<String, List<String>?>>()
        var valid = true
    }

    private class Slot(val id: Int, val declared: Set<String>, val displayName: String?) {
        val rendered = mutableSetOf<String>()
        var policy: String? = null
        var policySeen = false
    }

    private class Inspector(private val motion: SmoothMotion.Tracker? = null) : Handler() {
        val configs = mutableListOf<Config>()
        val slots = mutableListOf<Slot>()
        val bindings = mutableMapOf<String, Int>()
        val referencedOptions = mutableSetOf<Pair<String, String>>()
        private var currentConfig: Config? = null
        private var currentSlot: Slot? = null
        private var slotDepth = -1

        override fun element(name: String, a: Attributes) {
            motion?.enter(name, a, stack)
            if (
                (name == "ColorConfiguration" || name == "ListConfiguration") &&
                    stack == listOf("WatchFace", "UserConfigurations")
            ) {
                val id = a.getValue("id") ?: ""
                val default = a.getValue("defaultValue") ?: ""
                currentConfig =
                    Config(
                            id,
                            a.getValue("displayName") ?: id,
                            default,
                            name == "ColorConfiguration",
                        )
                        .also { configs += it }
            } else if (
                currentConfig != null &&
                    ((name == "ColorOption" && stack.lastOrNull() == "ColorConfiguration") ||
                        (name == "ListOption" && stack.lastOrNull() == "ListConfiguration"))
            ) {
                val cfg = currentConfig!!
                val id = a.getValue("id") ?: ""
                if (!identifier.matches(id) || cfg.choices.containsKey(id)) cfg.valid = false
                cfg.choices[id] =
                    (a.getValue("displayName") ?: id) to parseRgbList(a.getValue("colors") ?: "")
            }
            if (
                name == "ComplicationSlot" &&
                    "Scene" in stack &&
                    a.getValue("supportedTypes") != null
            ) {
                check(currentSlot == null)
                val id = a.getValue("slotId")?.toIntOrNull()
                require(id != null && id >= 0 && slots.none { it.id == id }) {
                    "Invalid duplicate slot"
                }
                val types = a.getValue("supportedTypes").trim().split(Regex("\\s+")).toSet()
                require(types.all { typeName.matches(it) })
                currentSlot = Slot(id, types, a.getValue("displayName")).also { slots += it }
                slotDepth = stack.size
            } else if (currentSlot != null && stack.size == slotDepth + 1) {
                val s = currentSlot!!
                if (name == "Complication") a.getValue("type")?.let(s.rendered::add)
                if (name == "DefaultProviderPolicy") {
                    require(!s.policySeen)
                    s.policySeen = true
                    s.policy = a.getValue("defaultSystemProvider")
                }
            }
            // A named palette option may be used by an authored Flavor.
            // It must not become dangling if the phone deletes another preset.
            if (
                name == "Configuration" &&
                    a.getValue("id") != null &&
                    a.getValue("optionId") != null
            )
                referencedOptions += a.getValue("id") to a.getValue("optionId")
            val config = currentConfig
            if (config != null && stack.lastOrNull() in setOf("ColorOption", "ListOption"))
                // Never delete an option carrying nested native declarations.
                config.choices.keys.lastOrNull()?.let { referencedOptions += config.id to it }
            for (i in 0 until a.length) {
                val attr = a.getQName(i)
                val value = a.getValue(i)
                if (
                    attr in colorAttrs ||
                        (name in setOf("Transform", "Variant") &&
                            attr == "value" &&
                            a.getValue("target") in colorAttrs)
                ) {
                    val parts = value.trim().split(Regex("\\s+"))
                    if (parts.all { configToken.matches(it) }) {
                        parts.forEach { bindings[it] = (bindings[it] ?: 0) + 1 }
                    } else if (attr == "value" && name in setOf("Transform", "Variant")) {
                        // Native conditional color expressions can select a true role by
                        // geometry or mode. Only explicit result leaves are bindings; role
                        // references in predicates, string values or arithmetic are not.
                        ColorResultBindings.leaves(value).forEach { token ->
                            bindings[token] = (bindings[token] ?: 0) + 1
                        }
                    }
                }
            }
        }

        override fun finish(name: String) {
            motion?.leave(name, stack)
            if (name in setOf("ColorConfiguration", "ListConfiguration") && stack.size == 3)
                currentConfig = null
            if (currentSlot != null && name == "ComplicationSlot" && stack.size == slotDepth + 1) {
                currentSlot = null
                slotDepth = -1
            }
        }

        fun spec(text: String): CustomizationSpec {
            val eligible =
                configs
                    .filter { it.color }
                    .mapNotNull { c ->
                        if (
                            !c.valid ||
                                !identifier.matches(c.id) ||
                                c.choices.size !in 1..100 ||
                                c.choices.keys.any { it.matches(Regex("awa_[1-4]")) }
                        )
                            return@mapNotNull null
                        val base = c.choices[c.defaultId]?.second ?: return@mapNotNull null
                        val all = c.choices.values.map { it.second ?: return@mapNotNull null }
                        if (all.any { it.size != base.size }) return@mapNotNull null
                        val refs =
                            Regex("\\[CONFIGURATION\\." + Regex.escape(c.id) + "(?:\\.([0-9]+))?]")
                        val counts = mutableMapOf<String, Int>()
                        val roles = mutableSetOf<Int>()
                        for (m in refs.findAll(text)) {
                            counts[m.value] = (counts[m.value] ?: 0) + 1
                            val role =
                                m.groupValues[1].takeIf(String::isNotEmpty)?.toIntOrNull()
                                    ?: if (base.size == 1) 0 else return@mapNotNull null
                            if (role !in base.indices) return@mapNotNull null
                            roles += role
                        }
                        // Reject missing roles, ambiguous conditional/identity uses, or a
                        // partially connected color config even if it schema-validates.
                        if (
                            roles != base.indices.toSet() ||
                                counts.any { (token, n) -> bindings[token] != n }
                        )
                            return@mapNotNull null
                        PaletteSpec(
                            c.id,
                            c.defaultId,
                            c.choices.map { (id, choice) ->
                                PalettePreset(
                                    id,
                                    choice.first,
                                    requireNotNull(choice.second),
                                    id != c.defaultId && (c.id to id) !in referencedOptions,
                                )
                            },
                        )
                    }
            val listGroups =
                configs
                    .filterNot { it.color }
                    .mapNotNull { c ->
                        if (
                            !c.valid ||
                                !identifier.matches(c.id) ||
                                c.defaultId !in c.choices ||
                                c.choices.size !in 1..100 ||
                                !text.contains("[CONFIGURATION." + c.id + "]")
                        )
                            return@mapNotNull null
                        ListPaletteSpec(
                            c.id,
                            c.displayName,
                            c.defaultId,
                            c.choices.map { (id, choice) ->
                                ListPreset(
                                    id,
                                    choice.first,
                                    c.id in listPaletteIds &&
                                        id != "custom_accents" &&
                                        id != c.defaultId &&
                                        (c.id to id) !in referencedOptions,
                                )
                            },
                        )
                    }
            return CustomizationSpec(
                eligible.singleOrNull(),
                slots.map {
                    SlotSpec(
                        it.id,
                        it.declared.intersect(it.rendered) +
                            if ("EMPTY" in it.declared) setOf("EMPTY") else emptySet(),
                        it.policy,
                        it.displayName,
                    )
                },
                listGroups,
            )
        }
    }

    internal fun labels(bytes: ByteArray): Map<String, String> {
        require(bytes.size <= 512 * 1024)
        val text = source(bytes)
        val labels = mutableMapOf<String, String>()
        var name: String? = null
        val value = StringBuilder()
        var depth = 0
        parse(
            text,
            object : DefaultHandler() {
                override fun startElement(
                    uri: String?,
                    localName: String?,
                    qName: String,
                    a: Attributes,
                ) {
                    depth++
                    require(depth <= 16 && uri.isNullOrEmpty())
                    if (depth == 1) require(qName == "resources")
                    if (depth == 2 && qName == "string") {
                        name = a.getValue("name")
                        value.setLength(0)
                    }
                }

                override fun characters(ch: CharArray, start: Int, length: Int) {
                    if (name != null && value.length < 256)
                        value.append(ch, start, minOf(length, 256 - value.length))
                }

                override fun endElement(uri: String?, localName: String?, qName: String) {
                    if (depth == 2 && qName == "string" && name != null) {
                        labels[name!!] = value.toString().trim().take(120)
                        name = null
                    }
                    depth--
                }

                override fun error(e: SAXParseException) {
                    throw e
                }

                override fun fatalError(e: SAXParseException) {
                    throw e
                }
            },
        )
        return labels
    }

    internal fun inspect(bytes: ByteArray): CustomizationSpec {
        val text = source(bytes)
        val handler = Inspector()
        parse(text, handler)
        return handler.spec(text)
    }

    fun edit(
        xml: ByteArray,
        face: Design,
        options: Options,
        wff: Int,
        runtimeCapabilities: Set<String> = emptySet(),
        smoothMotion: Boolean = false,
    ): ByteArray {
        val paletteChanged =
            options.palettes.isNotEmpty() ||
                options.presetColors.isNotEmpty() ||
                options.removedPresets.isNotEmpty() ||
                options.selectedPreset != null
        val listChanged = options.listSelections.isNotEmpty() || options.listRemovals.isNotEmpty()
        val motion = if (smoothMotion) SmoothMotion.tracker(face.id, wff) else null
        val customizationChanged = paletteChanged || listChanged || options.icons.isNotEmpty()
        if (!customizationChanged && motion == null) return xml
        require(wff in 2..5)
        val normalized = face.normalizedOptions(options, wff, runtimeCapabilities)
        require(normalized == options) { "Invalid or obsolete customization options" }
        val text = source(xml)
        val inspector = Inspector(motion)
        parse(text, inspector)
        val verifiedMotion = motion?.verified() == true
        if (!customizationChanged && !verifiedMotion) return xml
        val actual = inspector.spec(text)
        val palette =
            if (paletteChanged) {
                requireNotNull(actual.palette).also {
                    require(it == face.palette) { "Native palette metadata no longer matches WFF" }
                }
            } else null
        val listIds = options.listSelections.keys + options.listRemovals.keys
        for (id in listIds) require(
            actual.listPalettes.singleOrNull { it.id == id } ==
                face.listPalettes.singleOrNull { it.id == id }
        ) {
            "Native list palette metadata no longer matches WFF"
        }
        val chosen =
            options.icons.mapValues { (id, provider) ->
                val slot =
                    actual.slots.singleOrNull { it.id == id } ?: error("Unknown WFF slot " + id)
                require(provider in providers(slot, wff, runtimeCapabilities)) {
                    "Unsupported data source for slot " + id
                }
                provider to
                    requireNotNull(providerType(provider, slot.types, wff, runtimeCapabilities)) {
                        "Unsupported data source for slot " + id
                    }
            }
        val buffer = ByteArrayOutputStream(minOf(MAX_XML, xml.size + 4096))
        val bounded =
            object : OutputStream() {
                override fun write(b: Int) {
                    check(buffer.size() < MAX_XML) { "Edited XML exceeds output limit" }
                    buffer.write(b)
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    check(buffer.size().toLong() + len <= MAX_XML) {
                        "Edited XML exceeds output limit"
                    }
                    buffer.write(b, off, len)
                }
            }
        val handler =
            OutputStreamWriter(bounded, StandardCharsets.UTF_8).use { writer ->
                Rewriter(
                        writer,
                        palette,
                        options,
                        chosen,
                        if (verifiedMotion) SmoothMotion.tracker(face.id, wff) else null,
                    )
                    .also { parse(text, it) }
            }
        require(handler.motionVerified()) { "Audited motion rewrite did not match inspection" }
        require(
            handler.editedPalette == (palette != null) &&
                handler.seenSlots == chosen.keys &&
                handler.seenPresets == options.presetColors.keys + options.removedPresets &&
                handler.seenLists == listIds &&
                handler.seenListRemovals ==
                    options.listRemovals.flatMap { (group, ids) -> ids.map { group to it } }.toSet()
        ) {
            "Customization not applied to the declared settings"
        }
        // If explicit choices equal the unchanged native slot policies, retain
        // the exact signed source bytes instead of reserializing a no-op.
        return if (handler.changed) buffer.toByteArray() else xml
    }

    private class Rewriter(
        private val out: Writer,
        private val palette: PaletteSpec?,
        private val options: Options,
        private val chosen: Map<Int, Pair<String, String>>,
        private val motion: SmoothMotion.Tracker?,
    ) : Handler() {
        fun motionVerified(): Boolean = motion == null || motion.verified()

        var changed = false
            private set

        var editedPalette = false
            private set

        val seenSlots = mutableSetOf<Int>()
        val seenPresets = mutableSetOf<String>()
        val seenLists = mutableSetOf<String>()
        val seenListRemovals = mutableSetOf<Pair<String, String>>()
        private var listDepth = -1
        private var activeList: String? = null
        private var paletteDepth = -1
        private var slotDepth = -1
        private var currentSlot: Int? = null
        private var policySeen = false
        private var suppressDepth = -1

        private fun escape(s: String, attr: Boolean) {
            var offset = 0
            for (i in s.indices) {
                val replacement =
                    when (s[i]) {
                        '&' -> "&amp;"
                        '<' -> "&lt;"
                        '>' -> "&gt;"
                        '"' -> if (attr) "&quot;" else null
                        '\r' -> "&#13;"
                        '\n' -> if (attr) "&#10;" else null
                        '\t' -> if (attr) "&#9;" else null
                        else -> null
                    }
                if (replacement != null) {
                    if (offset < i) out.write(s, offset, i - offset)
                    out.write(replacement)
                    offset = i + 1
                }
            }
            if (offset < s.length) out.write(s, offset, s.length - offset)
        }

        private fun attributed(name: String, value: String) {
            out.write(" ")
            out.write(name)
            out.write("=\"")
            escape(value, true)
            out.write("\"")
        }

        private fun policy(id: Int, existing: Attributes? = null) {
            val (provider, type) = chosen.getValue(id)
            out.write("<DefaultProviderPolicy")
            val component = runtimeComponent(provider)
            if (component != null) {
                // The optional trusted bridge contributes a real precompiled
                // complication provider, not executable code in the WFF APK.
                attributed("primaryProvider", component)
                attributed("primaryProviderType", type)
                // Preserve the author's native fallback if the watch companion
                // is unavailable, removed, or the runtime cannot supply data.
                attributed(
                    "defaultSystemProvider",
                    existing?.getValue("defaultSystemProvider") ?: "EMPTY",
                )
                attributed(
                    "defaultSystemProviderType",
                    existing?.getValue("defaultSystemProviderType") ?: "EMPTY",
                )
            } else {
                attributed("defaultSystemProvider", provider)
                attributed("defaultSystemProviderType", type)
            }
            out.write("/>")
            seenSlots += id
            changed = true
        }

        override fun element(name: String, a: Attributes) {
            val motionValue = motion?.enter(name, a, stack)
            if (motionValue != null) changed = true
            if (suppressDepth >= 0) throw SAXException("A skipped leaf must not contain elements")
            if (
                name == "ColorConfiguration" &&
                    stack == listOf("WatchFace", "UserConfigurations") &&
                    a.getValue("id") == palette?.id &&
                    palette != null
            ) {
                check(paletteDepth < 0 && !editedPalette)
                paletteDepth = stack.size
            }
            var replacementColors: List<String>? = null
            var replacementDefault: String? = null
            if (name == "ColorConfiguration" && paletteDepth >= 0 && stack.size == paletteDepth)
                replacementDefault = options.selectedPreset
            if (name == "ListConfiguration" && stack == listOf("WatchFace", "UserConfigurations")) {
                val id = a.getValue("id")
                if (id in options.listSelections || id in options.listRemovals) {
                    require(listDepth < 0 && id !in seenLists)
                    activeList = id
                    listDepth = stack.size
                    replacementDefault = options.listSelections[id]
                    seenLists += id
                }
            }
            if (name == "ListOption" && activeList != null && stack.size == listDepth + 1) {
                val id = a.getValue("id")
                if (id in options.listRemovals[activeList!!].orEmpty()) {
                    seenListRemovals += activeList!! to id
                    changed = true
                    suppressDepth = stack.size
                    return
                }
            }
            if (name == "ColorOption" && paletteDepth >= 0 && stack.size == paletteDepth + 1) {
                val id = a.getValue("id")
                if (id in options.removedPresets) {
                    seenPresets += id
                    changed = true
                    suppressDepth = stack.size
                    return
                }
                replacementColors = options.presetColors[id]
                if (replacementColors != null) {
                    seenPresets += id
                    changed = true
                }
            }
            if (
                name == "ComplicationSlot" &&
                    "Scene" in stack &&
                    a.getValue("supportedTypes") != null
            ) {
                val id = a.getValue("slotId").toInt()
                if (id in chosen) {
                    require(currentSlot == null)
                    currentSlot = id
                    slotDepth = stack.size
                    policySeen = false
                }
            } else if (
                currentSlot != null &&
                    stack.size == slotDepth + 1 &&
                    name == "DefaultProviderPolicy"
            ) {
                require(!policySeen)
                policySeen = true
                val id = currentSlot!!
                val (provider, type) = chosen.getValue(id)
                if (
                    a.length == 2 &&
                        a.getValue("defaultSystemProvider") == provider &&
                        a.getValue("defaultSystemProviderType") == type
                ) {
                    seenSlots += id
                } else {
                    policy(id, a)
                    suppressDepth = stack.size
                    return
                }
            }
            out.write("<")
            out.write(name)
            for (i in 0 until a.length) {
                val key = a.getQName(i)
                attributed(
                    key,
                    when {
                        key == "value" && motionValue != null -> motionValue
                        key == "colors" && replacementColors != null ->
                            replacementColors.joinToString(" ")
                        key == "defaultValue" && replacementDefault != null ->
                            replacementDefault.also { changed = true }
                        else -> a.getValue(i)
                    },
                )
            }
            out.write(">")
        }

        override fun finish(name: String) {
            motion?.leave(name, stack)
            if (suppressDepth >= 0) {
                require(
                    stack.size == suppressDepth + 1 &&
                        name in setOf("DefaultProviderPolicy", "ColorOption", "ListOption")
                )
                suppressDepth = -1
                return
            }
            if (
                name == "ColorConfiguration" && paletteDepth >= 0 && stack.size == paletteDepth + 1
            ) {
                val ids = options.paletteIds.ifEmpty { options.palettes.indices.map { it + 1 } }
                options.palettes.zip(ids).forEach { (p, id) ->
                    out.write("<ColorOption")
                    attributed("id", "awa_" + id)
                    attributed("displayName", "awa_" + id)
                    attributed("colors", p.joinToString(" "))
                    out.write("/>")
                }
                editedPalette = true
                changed = true
                paletteDepth = -1
            }
            if (name == "ListConfiguration" && activeList != null && stack.size == listDepth + 1) {
                activeList = null
                listDepth = -1
            }
            if (currentSlot != null && stack.size == slotDepth + 1 && name == "ComplicationSlot") {
                if (!policySeen) policy(currentSlot!!)
                currentSlot = null
                slotDepth = -1
            }
            out.write("</")
            out.write(name)
            out.write(">")
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (suppressDepth >= 0) {
                require(String(ch, start, length).isBlank())
            } else escape(String(ch, start, length), false)
        }

        override fun ignorableWhitespace(ch: CharArray, start: Int, length: Int) =
            characters(ch, start, length)
    }
}
