// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package studio.sysrv.wearhyst

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.util.Locale
import kotlin.math.roundToInt
import studio.sysrv.awa.*

private val providerItems =
    mapOf(
        AS_DESIGNED to (R.string.as_designed to R.drawable.i_watch),
        WEARHYST_COUNTDOWN to (R.string.runtime_countdown to R.drawable.i_timer),
        WEARHYST_JOURNEY to (R.string.editor_phone_journey to R.drawable.i_directions_walk),
        WEARHYST_DEADLINE to (R.string.editor_phone_deadline to R.drawable.i_event),
        WEARHYST_CALENDAR_WINDOW to (R.string.editor_calendar_window to R.drawable.i_event),
        WEARHYST_WAYMARK_ROUTE to (R.string.editor_waymark_route to R.drawable.i_directions_walk),
        "EMPTY" to (R.string.off to R.drawable.i_radio_button_unchecked),
        "WATCH_BATTERY" to (R.string.battery to R.drawable.i_battery_full),
        "STEP_COUNT" to (R.string.steps to R.drawable.i_directions_walk),
        "HEART_RATE" to (R.string.heart to R.drawable.i_favorite),
        "DATE" to (R.string.date to R.drawable.i_today),
        "NEXT_EVENT" to (R.string.event to R.drawable.i_event),
        "DAY_AND_DATE" to (R.string.day_date to R.drawable.i_calendar_month),
    )

private fun hexColor(value: String) = Color(android.graphics.Color.parseColor(value))

@Composable
private fun ColorDots(palette: List<String>) {
    // Swatches are actual native colors, not a tinted image pretending to render WFF.
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        palette.forEach { hex ->
            Box(
                Modifier.size(18.dp)
                    .background(hexColor(hex), CircleShape)
                    .border(1.dp, colors.outlineVariant, CircleShape)
            )
        }
    }
}

/**
 * Geometry of a Material expressive segmented group. Keep selection independent of geometry: moving
 * the radio selection must never separate neighboring rows.
 */
internal data class PaletteSegmentCorners(val top: Dp, val bottom: Dp)

internal fun paletteSegmentCorners(index: Int, count: Int): PaletteSegmentCorners {
    require(index in 0 until count)
    return PaletteSegmentCorners(
        if (index == 0) 22.dp else 4.dp,
        if (index == count - 1) 22.dp else 4.dp,
    )
}

@Composable
private fun PresetRow(
    tag: String,
    name: String,
    value: List<String>?,
    selected: Boolean,
    index: Int,
    count: Int,
    select: () -> Unit,
    edit: (() -> Unit)? = null,
    remove: (() -> Unit)? = null,
    reset: (() -> Unit)? = null,
) {
    var menu by remember { mutableStateOf(false) }
    val target = paletteSegmentCorners(index, count)
    // A revealed/removed preset can turn a middle row into an end row.
    // The stable row key preserves state and animates only the affected corners.
    val top by animateDpAsState(target.top, label = "palette-top-corner")
    val bottom by animateDpAsState(target.bottom, label = "palette-bottom-corner")
    val shape =
        RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
    val container by
        animateColorAsState(if (selected) colors.secondaryContainer else colors.surfaceContainer)
    val ink by
        animateColorAsState(
            if (selected) colors.onSecondaryContainer else colors.onSurface,
            label = "palette-content",
        )
    Row(
        Modifier.fillMaxWidth().clip(shape).background(container).padding(end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Only the choice owns the radio semantics. The whole text/swatch area
        // selects; the pencil and overflow actions are independent touch targets.
        Row(
            Modifier.weight(1f)
                .heightIn(min = 64.dp)
                .selectable(selected, onClick = select, role = Role.RadioButton)
                .testTag(tag)
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RadioButton(selected, onClick = null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    name,
                    color = ink,
                    style = type.bodyLarge,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 2,
                )
                if (value != null) ColorDots(value)
            }
        }
        if (edit != null)
            IconButton(edit, modifier = Modifier.testTag("$tag-edit")) {
                Glyph(R.drawable.i_tune, R.string.editor_edit_colors, tint = ink)
            }
        if (remove != null || reset != null)
            Box {
                IconButton({ menu = true }) {
                    Glyph(R.drawable.i_more_vert, R.string.editor_more_actions, tint = ink)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (reset != null)
                        DropdownMenuItem(
                            text = { Text(s(R.string.palette_reset)) },
                            leadingIcon = { Glyph(R.drawable.i_refresh) },
                            onClick = {
                                menu = false
                                reset()
                            },
                        )
                    if (remove != null)
                        DropdownMenuItem(
                            text = { Text(s(R.string.delete)) },
                            leadingIcon = { Glyph(R.drawable.i_delete) },
                            onClick = {
                                menu = false
                                remove()
                            },
                        )
                }
            }
    }
}

@Composable
private fun selectedPaletteLabel(f: Design, model: PaletteEditorModel): String {
    val nativeActive = f.nativeColorsActive(model.options)
    val nativeLabel =
        model.rows
            .singleOrNull { it.selected && nativeActive }
            ?.let { row ->
                when (val target = row.target) {
                    is PaletteTarget.BuiltIn -> row.name?.let(f::label).orEmpty()
                    is PaletteTarget.Custom ->
                        stringResource(R.string.custom_palette_number, target.id)
                }
            }
    val authored =
        f.listPalettes
            .filter { it.isPalette }
            .mapNotNull { group ->
                val id = model.options.listSelections[group.id] ?: group.defaultId
                if (group == f.accentModeGroup() && nativeActive) null
                else group.presets.singleOrNull { it.id == id }?.displayName?.let(f::label)
            }
    return (authored + listOfNotNull(nativeLabel)).filter(String::isNotBlank).joinToString(" · ")
}

/** Show the locally chosen palette next to the unchanged catalogue image. */
@Composable
fun FacePaletteSelectionSummary(h: Home, f: Design, w: Watch) {
    val model = PaletteEditorModel(f, h.options(f), f.target(w.profile)?.wff ?: 5)
    val label = selectedPaletteLabel(f, model)
    if (label.isNotBlank() && model.changed) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.editor_selected_palette, label),
                style = type.titleSmall,
                color = colors.primary,
            )
            model.rows
                .singleOrNull { it.selected && f.nativeColorsActive(model.options) }
                ?.let { ColorDots(it.colors) }
        }
    }
}

private enum class FaceEditorPage {
    PALETTES,
    DATA,
    OPTIONS,
}

private sealed interface RemoveChoice {
    val name: String

    data class Native(override val name: String, val target: PaletteTarget) : RemoveChoice

    data class Authored(override val name: String, val group: String, val id: String) : RemoveChoice
}

@Composable
fun Editor(h: Home, f: Design, w: Watch, close: () -> Unit) {
    val version = f.target(w.profile)?.wff
    if (version == null) {
        Column(Modifier.fillMaxSize().navigationBarsPadding().padding(16.dp)) {
            IconButton(close) { Glyph(R.drawable.i_arrow_back, R.string.back) }
            Text(f.entry.name, style = type.headlineSmall)
            Text(
                s(R.string.editor_incompatible),
                Modifier.padding(top = 12.dp),
                style = type.bodyLarge,
                color = colors.onSurfaceVariant,
            )
            TextButton(close) { Text(s(R.string.back)) }
        }
        return
    }
    val sourceHash = f.entry.watchfaceSha256
    var opts by
        remember(f.id, sourceHash, version) {
            mutableStateOf(f.normalizedOptions(h.options(f), version))
        }
    val model = PaletteEditorModel(f, opts, version)
    // Draft exists only within the color editing panel. Every confirmed palette/slot
    // operation is persisted immediately, including while the watch is offline.
    // Back, rotation and reconnect therefore cannot silently discard a choice.
    var slot by rememberSaveable(f.id, sourceHash, version) { mutableStateOf<Int?>(null) }
    var editing by remember(f.id, sourceHash, version) { mutableStateOf<PaletteTarget?>(null) }
    var editSerial by remember(f.id, sourceHash, version) { mutableIntStateOf(0) }
    fun openEdit(target: PaletteTarget) {
        editSerial++
        editing = target
    }
    var removal by remember(f.id, sourceHash, version) { mutableStateOf<RemoveChoice?>(null) }
    var resetAll by rememberSaveable(f.id, sourceHash, version) { mutableStateOf(false) }
    // Capture the exact watch/slot visible when the user requests a reset.
    var freshRequest by remember(f.id, sourceHash, version) { mutableStateOf<Watch?>(null) }
    fun update(value: Options) {
        val normalized = f.normalizedOptions(value, version)
        opts = normalized
        h.save(f, normalized)
    }
    fun commit(change: PaletteMutation) {
        if (change.issue == null) update(change.options)
    }
    fun commitNative(change: PaletteMutation) {
        if (change.issue == null) update(f.enableNativeAccentMode(change.options))
    }
    val paletteScroll = rememberScrollState()
    val dataScroll = rememberScrollState()
    val optionsScroll = rememberScrollState()
    val authoredPalettes = f.listPalettes.filter { it.isPalette }
    val faceOptions = f.listPalettes.filterNot { it.isPalette }
    val hasPalettes = f.palette != null || authoredPalettes.isNotEmpty()
    val hasSlots = f.slotSpecs.isNotEmpty()
    val pages = buildList {
        if (hasPalettes) add(FaceEditorPage.PALETTES)
        if (hasSlots) add(FaceEditorPage.DATA)
        if (faceOptions.isNotEmpty()) add(FaceEditorPage.OPTIONS)
        if (isEmpty()) add(FaceEditorPage.PALETTES)
    }
    var storedPage by rememberSaveable(f.id) { mutableStateOf(FaceEditorPage.PALETTES.name) }
    val page = pages.firstOrNull { it.name == storedPage } ?: pages.first()
    val showSlots = page == FaceEditorPage.DATA
    val showOptions = page == FaceEditorPage.OPTIONS
    val nativeActive = f.nativeColorsActive(opts)
    val scroll =
        when (page) {
            FaceEditorPage.PALETTES -> paletteScroll
            FaceEditorPage.DATA -> dataScroll
            FaceEditorPage.OPTIONS -> optionsScroll
        }
    val selectedLabel = selectedPaletteLabel(f, model)
    // Editing a full palette is a screen, not a narrow platform dialog. The
    // catalogue editor scroll state survives while this panel owns the IME,
    // and system Back discards only the uncommitted color draft.
    AnimatedContent(
        targetState = editing,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = { fadeIn(tween(180)).togetherWith(fadeOut(tween(120))) },
        label = "color-editor-panel",
    ) { target ->
        if (target != null) {
            val title =
                when (target) {
                    is PaletteTarget.BuiltIn ->
                        model.rows
                            .singleOrNull { it.target == target }
                            ?.name
                            ?.let(f::label)
                            .orEmpty()
                    is PaletteTarget.Custom ->
                        stringResource(R.string.custom_palette_number, target.id)
                }
            BackHandler(enabled = editing != null) { editing = null }
            // A second open is a fresh draft even when a rapid tap happens
            // before the previous fade-out finishes.
            key(sourceHash, version, editSerial) {
                PaletteColorPanel(
                    title,
                    model,
                    target,
                    (0 until f.colors).map { f.labels["awa_role_$it"] },
                    { editing = null },
                ) { mutation ->
                    commitNative(mutation)
                    editing = null
                }
            }
        } else {
            Column(Modifier.fillMaxSize().imePadding().navigationBarsPadding()) {
                Row(
                    Modifier.fillMaxWidth()
                        .padding(start = 4.dp, end = 12.dp, top = 2.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(close) { Glyph(R.drawable.i_arrow_back, R.string.back) }
                    Column(Modifier.weight(1f)) {
                        Text(
                            f.entry.name,
                            style = type.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            s(R.string.editor_saved_local),
                            style = type.labelMedium,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    TextButton(close) { Text(s(R.string.editor_done)) }
                }
                if (pages.size > 1) {
                    SingleChoiceSegmentedButtonRow(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp)
                    ) {
                        pages.forEachIndexed { index, destination ->
                            val (label, tag) =
                                when (destination) {
                                    FaceEditorPage.PALETTES ->
                                        R.string.palette to "editor-palette-page"
                                    FaceEditorPage.DATA ->
                                        (if (pages.size == 3) R.string.editor_data_short
                                        else R.string.editor_data_page) to "editor-slots-page"
                                    FaceEditorPage.OPTIONS ->
                                        R.string.editor_face_options to "editor-options-page"
                                }
                            SegmentedButton(
                                selected = page == destination,
                                onClick = { storedPage = destination.name },
                                shape = SegmentedButtonDefaults.itemShape(index, pages.size),
                                modifier = Modifier.testTag(tag),
                            ) {
                                Text(s(label), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                Column(
                    Modifier.weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(scroll)
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(26.dp))
                            .background(colors.surfaceContainerHigh)
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        FaceImage(h, f, Modifier.size(98.dp))
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text("WFF $version", style = type.labelLarge, color = colors.primary)
                            Text(
                                s(R.string.editor_original_preview),
                                style = type.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                            if (selectedLabel.isNotBlank()) {
                                Text(
                                    stringResource(R.string.editor_selected_palette, selectedLabel),
                                    style = type.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            model.rows
                                .singleOrNull { it.selected && nativeActive }
                                ?.let { ColorDots(it.colors) }
                        }
                    }
                    if (page == FaceEditorPage.PALETTES) {
                        Group(s(R.string.palette))
                        Text(
                            s(R.string.palette_defaults_hint),
                            Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            style = type.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                        if (
                            (f.palette != null || f.listPalettes.isNotEmpty()) &&
                                f.packageFor(w.profile) in w.installed
                        )
                            Text(
                                s(R.string.editor_installed_style_hint),
                                Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                style = type.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        if (f.palette != null) {
                            if (f.palette?.id == "accent_palette") {
                                Group(s(R.string.editor_accent_title))
                                Text(
                                    s(R.string.editor_accent_hint),
                                    Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    style = type.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            Column(
                                Modifier.selectableGroup(),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                model.rows.forEachIndexed { index, row ->
                                    key(row.target) {
                                        val name =
                                            when (val target = row.target) {
                                                is PaletteTarget.BuiltIn ->
                                                    f.label(requireNotNull(row.name))
                                                is PaletteTarget.Custom ->
                                                    stringResource(
                                                        R.string.custom_palette_number,
                                                        target.id,
                                                    )
                                            }
                                        PresetRow(
                                            "palette-native-" + row.id,
                                            name,
                                            row.colors,
                                            row.selected && nativeActive,
                                            index,
                                            model.rows.size,
                                            select = { commitNative(model.select(row.id)) },
                                            edit = { openEdit(row.target) },
                                            remove =
                                                if (row.removable) {
                                                    {
                                                        removal =
                                                            RemoveChoice.Native(name, row.target)
                                                    }
                                                } else null,
                                            reset =
                                                if (
                                                    row.modified &&
                                                        row.target is PaletteTarget.BuiltIn
                                                ) {
                                                    val builtIn =
                                                        row.target as PaletteTarget.BuiltIn
                                                    ({ commit(model.reset(builtIn)) })
                                                } else null,
                                        )
                                    }
                                }
                            }
                            model.nextCustom?.let { target ->
                                FilledTonalButton(
                                    { openEdit(target) },
                                    Modifier.fillMaxWidth().heightIn(min = 52.dp),
                                ) {
                                    Glyph(R.drawable.i_add)
                                    Spacer(Modifier.width(8.dp))
                                    Text(s(R.string.new_palette))
                                }
                            }
                        }
                        if (authoredPalettes.isNotEmpty()) {
                            Text(
                                s(R.string.authored_palette_hint),
                                Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                style = type.bodyMedium,
                                color = colors.onSurfaceVariant,
                            )
                            authoredPalettes.forEach { group ->
                                key(group.id) {
                                    Group(f.label(group.displayName))
                                    val removed = opts.listRemovals[group.id].orEmpty()
                                    val selected = opts.listSelections[group.id] ?: group.defaultId
                                    val visiblePresets =
                                        group.presets.filterNot { it.id in removed }
                                    Column(
                                        Modifier.selectableGroup(),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        visiblePresets.forEachIndexed { index, preset ->
                                            key(preset.id) {
                                                val name = f.label(preset.displayName)
                                                PresetRow(
                                                    "palette-authored-" +
                                                        group.id +
                                                        "-" +
                                                        preset.id,
                                                    name,
                                                    null,
                                                    selected == preset.id,
                                                    index,
                                                    visiblePresets.size,
                                                    select = {
                                                        commit(
                                                            model.selectAuthored(
                                                                group.id,
                                                                preset.id,
                                                            )
                                                        )
                                                    },
                                                    remove =
                                                        if (
                                                            preset.removable &&
                                                                preset.id != "custom_accents"
                                                        ) {
                                                            {
                                                                removal =
                                                                    RemoveChoice.Authored(
                                                                        name,
                                                                        group.id,
                                                                        preset.id,
                                                                    )
                                                            }
                                                        } else null,
                                                )
                                            }
                                        }
                                    }
                                    if (removed.isNotEmpty() || group.id in opts.listSelections)
                                        TextButton({ commit(model.resetAuthored(group.id)) }) {
                                            Glyph(R.drawable.i_refresh)
                                            Spacer(Modifier.width(8.dp))
                                            Text(s(R.string.restore_presets))
                                        }
                                }
                            }
                        }
                        if (!hasPalettes)
                            Text(
                                s(R.string.palette_no),
                                Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                style = type.bodyMedium,
                                color = colors.onSurfaceVariant,
                            )
                        if (
                            model.options.selectedPreset != null ||
                                model.options.presetColors.isNotEmpty() ||
                                model.options.removedPresets.isNotEmpty() ||
                                model.options.palettes.isNotEmpty() ||
                                authoredPalettes.any {
                                    it.id in model.options.listSelections ||
                                        it.id in model.options.listRemovals
                                }
                        )
                            TextButton({ resetAll = true }, Modifier.align(Alignment.End)) {
                                Glyph(R.drawable.i_refresh)
                                Spacer(Modifier.width(8.dp))
                                Text(s(R.string.editor_restore_all))
                            }
                    }
                    if (showSlots) {
                        Group(s(R.string.complication_defaults))
                        Text(
                            s(R.string.complication_hint),
                            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            style = type.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            f.slotSpecs.forEachIndexed { i, spec ->
                                val choice =
                                    providerItems[opts.icons[spec.id] ?: AS_DESIGNED]
                                        ?: providerItems.getValue(AS_DESIGNED)
                                val fallback = stringResource(R.string.slot, i + 1)
                                val label =
                                    spec.displayName?.let(f::label)?.takeIf(String::isNotBlank)
                                        ?: fallback
                                val designed =
                                    if (spec.id !in opts.icons)
                                        (spec.liveProvider ?: spec.defaultProvider)
                                            ?.let { providerItems[it]?.first }
                                            ?.let { " · " + s(it) }
                                            .orEmpty()
                                    else ""
                                val unavailable =
                                    if (
                                        opts.icons[spec.id]?.let { selected ->
                                            selected !in
                                                f.providerChoices(
                                                    spec.id,
                                                    version,
                                                    w.profile.runtimeCapabilities,
                                                )
                                        } == true ||
                                            (spec.liveProvider != null &&
                                                spec.id !in opts.icons &&
                                                spec.liveProvider !in
                                                    f.providerChoices(
                                                        spec.id,
                                                        version,
                                                        w.profile.runtimeCapabilities,
                                                    ))
                                    )
                                        " · " + s(R.string.runtime_countdown_unavailable)
                                    else ""
                                ListItem(
                                    onClick = { slot = spec.id },
                                    modifier = Modifier.testTag("editor-slot-${spec.id}"),
                                    leadingContent = {
                                        Surface(
                                            shape = CircleShape,
                                            color = colors.secondaryContainer,
                                        ) {
                                            Glyph(
                                                choice.second,
                                                null,
                                                Modifier.padding(10.dp).size(22.dp),
                                                colors.onSecondaryContainer,
                                            )
                                        }
                                    },
                                    supportingContent = {
                                        Text(s(choice.first) + designed + unavailable)
                                    },
                                    trailingContent = { Glyph(R.drawable.i_expand_more) },
                                    colors =
                                        ListItemDefaults.colors(
                                            containerColor = colors.surfaceContainer
                                        ),
                                    shapes = ListItemDefaults.segmentedShapes(i, f.slotSpecs.size),
                                ) {
                                    Text(label)
                                }
                            }
                        }
                    }
                    if (showOptions) {
                        Group(s(R.string.editor_face_options))
                        Text(
                            s(R.string.editor_face_options_hint),
                            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            style = type.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                        faceOptions.forEach { group ->
                            key(group.id) {
                                Group(f.label(group.displayName))
                                val selected = opts.listSelections[group.id] ?: group.defaultId
                                Column(
                                    Modifier.selectableGroup(),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    group.presets.forEachIndexed { index, preset ->
                                        key(preset.id) {
                                            PresetRow(
                                                "face-option-${group.id}-${preset.id}",
                                                f.label(preset.displayName),
                                                null,
                                                selected == preset.id,
                                                index,
                                                group.presets.size,
                                                select = {
                                                    commit(
                                                        model.selectAuthored(group.id, preset.id)
                                                    )
                                                },
                                            )
                                        }
                                    }
                                }
                                if (group.id in opts.listSelections)
                                    TextButton(
                                        {
                                            update(
                                                opts.copy(
                                                    listSelections = opts.listSelections - group.id
                                                )
                                            )
                                        },
                                        Modifier.align(Alignment.End),
                                    ) {
                                        Glyph(R.drawable.i_refresh)
                                        Spacer(Modifier.width(6.dp))
                                        Text(s(R.string.as_designed))
                                    }
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
                // Sending to the watch is explicit, separate from local persistence.
                // Never silently reset a current watch-editor style or install while offline.
                Surface(
                    color = colors.surfaceContainer,
                    shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Button(
                            {
                                h.selected = setOf(f.id)
                                close()
                                h.prepare()
                            },
                            Modifier.fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .testTag("palette-install"),
                            enabled = h.connected && h.work == null,
                        ) {
                            Glyph(R.drawable.i_watch_check)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                s(
                                    if (f.packageFor(w.profile) in w.installed)
                                        R.string.reinstall_title
                                    else R.string.next
                                )
                            )
                        }
                        val alreadyInstalled = f.packageFor(w.profile) in w.installed
                        if (
                            alreadyInstalled && (f.palette != null || f.listPalettes.isNotEmpty())
                        ) {
                            val supported =
                                w.wireless ||
                                    (w.protocol >= 3 &&
                                        w.ownedSlots.count {
                                            it.packageName == f.packageFor(w.profile)
                                        } == 1)
                            if (supported)
                                OutlinedButton(
                                    { freshRequest = w },
                                    Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    enabled = h.connected && h.work == null,
                                ) {
                                    Glyph(R.drawable.i_refresh)
                                    Spacer(Modifier.width(8.dp))
                                    Text(s(R.string.editor_fresh_install))
                                }
                            else if (h.connected)
                                Text(
                                    s(R.string.editor_reset_requires_companion),
                                    style = type.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                        }
                        if (!h.connected)
                            Text(
                                s(R.string.editor_reconnect_hint),
                                style = type.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                    }
                }
            }

            slot?.let { id ->
                val spec = f.slotSpecs.singleOrNull { it.id == id }
                if (spec != null) {
                    val title =
                        spec.displayName?.let(f::label)?.takeIf(String::isNotBlank)
                            ?: s(R.string.complication_defaults)
                    val choices = f.providerChoices(id, version, w.profile.runtimeCapabilities)
                    val selected = opts.icons[id] ?: AS_DESIGNED
                    Mini(title, { slot = null }) {
                        Text(
                            s(R.string.editor_slot_pick_hint),
                            Modifier.padding(start = 10.dp, end = 10.dp, bottom = 6.dp),
                            style = type.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                        if (selected !in choices) {
                            Text(
                                s(R.string.runtime_countdown_unavailable),
                                Modifier.padding(10.dp),
                                style = type.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        Column(
                            Modifier.selectableGroup(),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            choices.forEachIndexed { index, value ->
                                val pair = providerItems[value] ?: return@forEachIndexed
                                val checked = selected == value
                                val corner = paletteSegmentCorners(index, choices.size)
                                val shape =
                                    RoundedCornerShape(
                                        topStart = corner.top,
                                        topEnd = corner.top,
                                        bottomStart = corner.bottom,
                                        bottomEnd = corner.bottom,
                                    )
                                Surface(
                                    color =
                                        if (checked) colors.primaryContainer
                                        else colors.surfaceContainer,
                                    contentColor =
                                        if (checked) colors.onPrimaryContainer
                                        else colors.onSurface,
                                    shape = shape,
                                    modifier =
                                        Modifier.fillMaxWidth()
                                            .clip(shape)
                                            .selectable(
                                                checked,
                                                role = Role.RadioButton,
                                                onClick = {
                                                    update(
                                                        opts.copy(
                                                            icons =
                                                                if (value == AS_DESIGNED)
                                                                    opts.icons - id
                                                                else opts.icons + (id to value)
                                                        )
                                                    )
                                                    slot = null
                                                },
                                            )
                                            .testTag("editor-slot-provider-$value"),
                                ) {
                                    Row(
                                        Modifier.heightIn(min = 56.dp)
                                            .padding(horizontal = 16.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Glyph(pair.second)
                                        Text(
                                            s(pair.first),
                                            Modifier.weight(1f),
                                            style = type.bodyLarge,
                                        )
                                        RadioButton(checked, onClick = null)
                                    }
                                }
                            }
                        }
                        if (
                            WEARHYST_JOURNEY in choices ||
                                WEARHYST_DEADLINE in choices ||
                                WEARHYST_CALENDAR_WINDOW in choices ||
                                WEARHYST_WAYMARK_ROUTE in choices ||
                                spec.liveProvider != null
                        )
                            Text(
                                s(R.string.editor_phone_live_hint),
                                Modifier.padding(12.dp),
                                style = type.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        if (WEARHYST_COUNTDOWN in choices)
                            Text(
                                s(R.string.runtime_countdown_configuration),
                                Modifier.padding(12.dp),
                                style = type.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        TextButton({ slot = null }, Modifier.align(Alignment.End)) {
                            Text(s(R.string.cancel))
                        }
                    }
                }
            }

            removal?.let { choice ->
                AlertDialog(
                    onDismissRequest = { removal = null },
                    title = { Text(s(R.string.delete)) },
                    text = { Text(stringResource(R.string.editor_confirm_remove, choice.name)) },
                    confirmButton = {
                        TextButton({
                            commit(
                                when (choice) {
                                    is RemoveChoice.Native -> model.remove(choice.target)
                                    is RemoveChoice.Authored ->
                                        model.removeAuthored(choice.group, choice.id)
                                }
                            )
                            removal = null
                        }) {
                            Text(s(R.string.delete))
                        }
                    },
                    dismissButton = { TextButton({ removal = null }) { Text(s(R.string.cancel)) } },
                )
            }
            freshRequest?.let { expected ->
                AlertDialog(
                    onDismissRequest = { freshRequest = null },
                    title = { Text(s(R.string.editor_fresh_install)) },
                    text = {
                        Text(
                            stringResource(
                                if (expected.wireless) R.string.editor_fresh_warning_adb
                                else R.string.editor_fresh_warning_push,
                                f.entry.name,
                            )
                        )
                    },
                    confirmButton = {
                        Button(
                            {
                                freshRequest = null
                                if (h.connected && h.work == null) {
                                    close()
                                    h.resetPalette(f, expected)
                                }
                            },
                            enabled = h.connected && h.work == null,
                            colors =
                                ButtonDefaults.buttonColors(
                                    containerColor = colors.error,
                                    contentColor = colors.onError,
                                ),
                        ) {
                            Text(s(R.string.reinstall_confirm))
                        }
                    },
                    dismissButton = {
                        TextButton({ freshRequest = null }) { Text(s(R.string.cancel)) }
                    },
                )
            }
            if (resetAll)
                AlertDialog(
                    onDismissRequest = { resetAll = false },
                    title = { Text(s(R.string.editor_restore_all)) },
                    text = { Text(s(R.string.editor_confirm_restore)) },
                    confirmButton = {
                        TextButton({
                            commit(model.resetPalettes())
                            resetAll = false
                        }) {
                            Text(s(R.string.restore_presets))
                        }
                    },
                    dismissButton = {
                        TextButton({ resetAll = false }) { Text(s(R.string.cancel)) }
                    },
                )
        }
    }
}

private fun validHex(value: String) = value.matches(Regex("#[0-9A-F]{6}"))

private fun channels(value: String) = value.removePrefix("#").chunked(2).map { it.toInt(16) }

private fun encode(values: List<Int>) =
    "#" +
        values.joinToString("") {
            it.coerceIn(0, 255).toString(16).padStart(2, '0').uppercase(Locale.ROOT)
        }

@Composable
private fun PaletteColorPanel(
    title: String,
    model: PaletteEditorModel,
    target: PaletteTarget,
    roleNames: List<String?>,
    dismiss: () -> Unit,
    apply: (PaletteMutation) -> Unit,
) {
    val initial = model.startingColors(target)
    if (initial.isEmpty()) return
    var draft by
        rememberSaveable(target.toString()) { mutableStateOf<List<String>>(ArrayList(initial)) }
    var role by rememberSaveable(target.toString()) { mutableIntStateOf(0) }
    val roleName =
        roleNames.getOrNull(role)?.takeIf(String::isNotBlank)
            ?: stringResource(R.string.color, role + 1)
    // Invalid partial HEX stays textual input only; sliders still refer to the
    // last complete role color and never crash when a user clears its field.
    var hex by rememberSaveable(target.toString(), role) { mutableStateOf(draft[role].drop(1)) }
    val value = draft[role]
    fun change(next: String) {
        draft = ArrayList(draft).apply { set(role, next) }
        hex = next.drop(1)
    }
    val complete = validHex("#" + hex)
    val candidate =
        if (complete) model.applyColors(target, draft)
        else PaletteMutation(model.options, PaletteEditIssue.INVALID)
    Column(Modifier.fillMaxSize().imePadding().navigationBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 2.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(dismiss) { Glyph(R.drawable.i_arrow_back, R.string.back) }
            Column(Modifier.weight(1f)) {
                Text(title, style = type.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    s(R.string.editor_edit_colors),
                    style = type.labelMedium,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        Column(
            Modifier.weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                draft.forEachIndexed { i, color ->
                    val label =
                        roleNames.getOrNull(i)?.takeIf(String::isNotBlank)
                            ?: stringResource(R.string.color, i + 1)
                    Column(
                        Modifier.weight(1f)
                            .clip(RoundedCornerShape(18.dp))
                            .selectable(
                                i == role,
                                enabled = complete || i == role,
                                role = Role.RadioButton,
                                onClick = { role = i },
                            )
                            .background(
                                if (i == role) colors.secondaryContainer
                                else colors.surfaceContainer
                            )
                            .padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            Modifier.size(28.dp)
                                .background(hexColor(color), CircleShape)
                                .border(1.dp, colors.outline, CircleShape)
                        )
                        Text(
                            "${i+1}",
                            style = type.labelLarge,
                            modifier = Modifier.semantics { contentDescription = label },
                        )
                    }
                }
            }
            Text(roleName, style = type.titleMedium, color = colors.onSurface)
            // Original vs draft is an honest, local comparison. No fake face
            // recoloring preview for artwork that isn't rendered by WFF here.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                        initial[role] to R.string.editor_previous_color,
                        value to R.string.editor_current_color,
                    )
                    .forEach { (hexValue, label) ->
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(
                                Modifier.fillMaxWidth()
                                    .height(88.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(hexColor(hexValue))
                                    .border(1.dp, colors.outlineVariant, RoundedCornerShape(20.dp))
                                    .semantics { contentDescription = hexValue }
                            )
                            Text(
                                s(label),
                                style = type.labelMedium,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
            }
            if (value != initial[role])
                TextButton({ change(initial[role]) }, Modifier.align(Alignment.End)) {
                    Glyph(R.drawable.i_refresh)
                    Spacer(Modifier.width(6.dp))
                    Text(s(R.string.editor_reset_color))
                }
            OutlinedTextField(
                hex,
                { input ->
                    val filtered =
                        input
                            .trim()
                            .removePrefix("#")
                            .uppercase(Locale.ROOT)
                            .filter { it in "0123456789ABCDEF" }
                            .take(6)
                    hex = filtered
                    if (validHex("#" + filtered))
                        draft = ArrayList(draft).apply { set(role, "#" + filtered) }
                },
                Modifier.fillMaxWidth().testTag("palette-hex"),
                singleLine = true,
                label = { Text(roleName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                prefix = { Text("#") },
                keyboardOptions =
                    KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                isError = hex.isNotEmpty() && !complete,
            )
            val rgb = channels(value)
            listOf("R", "G", "B").forEachIndexed { index, label ->
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(label, Modifier.width(18.dp), style = type.labelLarge)
                    Slider(
                        value = rgb[index].toFloat(),
                        onValueChange = { v ->
                            change(encode(rgb.toMutableList().apply { set(index, v.roundToInt()) }))
                        },
                        valueRange = 0f..255f,
                        modifier = Modifier.weight(1f).semantics { contentDescription = label },
                    )
                    Text(rgb[index].toString(), Modifier.width(32.dp), style = type.labelMedium)
                }
            }
            when (candidate.issue) {
                PaletteEditIssue.DUPLICATE ->
                    Text(
                        s(R.string.palette_duplicate),
                        color = colors.error,
                        style = type.bodySmall,
                    )
                PaletteEditIssue.FULL ->
                    Text(
                        s(R.string.editor_palette_full),
                        color = colors.error,
                        style = type.bodySmall,
                    )
                PaletteEditIssue.INVALID ->
                    Text(
                        s(R.string.editor_invalid_color),
                        color = colors.error,
                        style = type.bodySmall,
                    )
                null -> Unit
            }
            Spacer(Modifier.height(12.dp))
        }
        Surface(
            color = colors.surfaceContainer,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(dismiss, Modifier.weight(1f).heightIn(min = 52.dp)) {
                    Text(s(R.string.cancel))
                }
                Button(
                    { apply(candidate) },
                    Modifier.weight(1f).heightIn(min = 52.dp).testTag("palette-apply-color"),
                    enabled = candidate.issue == null,
                ) {
                    Text(s(R.string.save))
                }
            }
        }
    }
}
