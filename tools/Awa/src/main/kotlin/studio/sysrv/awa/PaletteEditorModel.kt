// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.awa

/** Stable palette identity. A custom ID is never a list position. */
sealed interface PaletteTarget {
    data class BuiltIn(val id: String) : PaletteTarget

    data class Custom(val id: Int) : PaletteTarget
}

data class PaletteRow(
    val target: PaletteTarget,
    val id: String,
    val name: String?,
    val colors: List<String>,
    val selected: Boolean,
    val removable: Boolean,
    val modified: Boolean,
)

enum class PaletteEditIssue {
    INVALID,
    DUPLICATE,
    FULL,
}

data class PaletteMutation(val options: Options, val issue: PaletteEditIssue? = null)

/**
 * Independent of Android UI. Every committed edit validates against the actual authored schema and
 * cannot accidentally drop another custom palette through normalization. Authored list choices are
 * selections, not recolorable artwork.
 */
class PaletteEditorModel(private val design: Design, initial: Options, private val wff: Int = 5) {
    val options = design.normalizedOptions(initial, wff)
    private val spec = design.palette

    private fun Options.ids(): List<Int> = paletteIds.ifEmpty { palettes.indices.map { it + 1 } }

    private fun Options.customs() = ids().zip(palettes).toMap()

    private fun Options.withCustoms(entries: Map<Int, List<String>>): Options {
        val ids = entries.keys.sorted()
        return copy(
            palettes = ids.map { entries.getValue(it) },
            paletteIds = ids.takeUnless { it == (1..it.size).toList() }.orEmpty(),
        )
    }

    private fun normalize(candidate: Options) = design.normalizedOptions(candidate, wff)

    private fun accept(candidate: Options) = PaletteMutation(normalize(candidate))

    val selectedId: String?
        get() = options.selectedPreset ?: spec?.defaultId

    val rows: List<PaletteRow>
        get() =
            spec
                ?.let { palette ->
                    palette.presets
                        .filterNot { it.id in options.removedPresets }
                        .map {
                            PaletteRow(
                                PaletteTarget.BuiltIn(it.id),
                                it.id,
                                it.displayName,
                                options.presetColors[it.id] ?: it.colors,
                                selectedId == it.id,
                                it.removable,
                                it.id in options.presetColors,
                            )
                        } +
                        options.customs().map { (id, colors) ->
                            PaletteRow(
                                PaletteTarget.Custom(id),
                                "awa_$id",
                                null,
                                colors,
                                selectedId == "awa_$id",
                                true,
                                false,
                            )
                        }
                }
                .orEmpty()

    val nextCustom: PaletteTarget.Custom?
        get() = spec?.let { palette ->
            if (options.palettes.size >= palette.capacity(options.removedPresets)) null
            else (1..4).firstOrNull { it !in options.ids() }?.let { PaletteTarget.Custom(it) }
        }

    val changed
        get() =
            options.presetColors.isNotEmpty() ||
                options.removedPresets.isNotEmpty() ||
                options.selectedPreset != null ||
                options.palettes.isNotEmpty() ||
                options.listSelections.isNotEmpty() ||
                options.listRemovals.isNotEmpty()

    /** Draft seeded from the selected palette, with no change until Apply. */
    fun startingColors(target: PaletteTarget): List<String> =
        rows.singleOrNull { it.target == target }?.colors
            ?: rows.singleOrNull { it.selected }?.colors
            ?: spec?.defaultColors.orEmpty()

    fun select(id: String): PaletteMutation =
        if (rows.none { it.id == id }) PaletteMutation(options, PaletteEditIssue.INVALID)
        else accept(options.copy(selectedPreset = id))

    fun applyColors(target: PaletteTarget, input: List<String>): PaletteMutation {
        val palette = spec ?: return PaletteMutation(options, PaletteEditIssue.INVALID)
        if (
            input.size != palette.defaultColors.size ||
                input.any { !it.matches(Regex("#[0-9A-Fa-f]{6}")) }
        )
            return PaletteMutation(options, PaletteEditIssue.INVALID)
        val normalizedColors =
            parseRgbList(input.joinToString(" "))?.takeIf { it.size == palette.defaultColors.size }
                ?: return PaletteMutation(options, PaletteEditIssue.INVALID)
        val row = rows.singleOrNull { it.target == target }
        val candidate =
            when (target) {
                is PaletteTarget.BuiltIn -> {
                    if (row == null) return PaletteMutation(options, PaletteEditIssue.INVALID)
                    val original = palette.presets.single { it.id == target.id }.colors
                    // Reject clashes with a different visible or saved palette rather
                    // than silently deleting a custom palette at normalization.
                    if (
                        normalizedColors != row.colors &&
                            normalizedColors != original &&
                            rows.any { it.target != target && it.colors == normalizedColors }
                    )
                        return PaletteMutation(options, PaletteEditIssue.DUPLICATE)
                    options.copy(
                        presetColors =
                            if (normalizedColors == original) options.presetColors - target.id
                            else options.presetColors + (target.id to normalizedColors),
                        selectedPreset = target.id,
                    )
                }
                is PaletteTarget.Custom -> {
                    if (row == null && nextCustom != target)
                        return PaletteMutation(options, PaletteEditIssue.FULL)
                    options
                        .withCustoms(options.customs() + (target.id to normalizedColors))
                        .copy(selectedPreset = "awa_${target.id}")
                }
            }
        val result = normalize(candidate)
        val actual = PaletteEditorModel(design, result, wff)
        val applied = actual.rows.singleOrNull { it.target == target }
        val untouched =
            options.customs().filterKeys { target !is PaletteTarget.Custom || it != target.id }
        if (
            applied?.colors != normalizedColors ||
                applied?.selected != true ||
                actual.options.customs().filterKeys {
                    target !is PaletteTarget.Custom || it != target.id
                } != untouched
        )
            return PaletteMutation(options, PaletteEditIssue.DUPLICATE)
        return PaletteMutation(result)
    }

    fun remove(target: PaletteTarget): PaletteMutation {
        val row =
            rows.singleOrNull { it.target == target }
                ?: return PaletteMutation(options, PaletteEditIssue.INVALID)
        if (!row.removable) return PaletteMutation(options, PaletteEditIssue.INVALID)
        return accept(
            when (target) {
                is PaletteTarget.BuiltIn ->
                    options.copy(
                        removedPresets = options.removedPresets + target.id,
                        presetColors = options.presetColors - target.id,
                    )
                is PaletteTarget.Custom -> options.withCustoms(options.customs() - target.id)
            }
        )
    }

    fun reset(target: PaletteTarget.BuiltIn): PaletteMutation =
        if (rows.none { it.target == target }) PaletteMutation(options, PaletteEditIssue.INVALID)
        else accept(options.copy(presetColors = options.presetColors - target.id))

    fun selectAuthored(group: String, id: String): PaletteMutation {
        val g =
            design.listPalettes.singleOrNull { it.id == group }
                ?: return PaletteMutation(options, PaletteEditIssue.INVALID)
        if (g.presets.none { it.id == id } || id in options.listRemovals[group].orEmpty())
            return PaletteMutation(options, PaletteEditIssue.INVALID)
        return accept(options.copy(listSelections = options.listSelections + (group to id)))
    }

    fun removeAuthored(group: String, id: String): PaletteMutation {
        val g =
            design.listPalettes.singleOrNull { it.id == group }
                ?: return PaletteMutation(options, PaletteEditIssue.INVALID)
        if (g.presets.none { it.id == id && it.removable })
            return PaletteMutation(options, PaletteEditIssue.INVALID)
        return accept(
            options.copy(
                listRemovals =
                    options.listRemovals + (group to (options.listRemovals[group].orEmpty() + id))
            )
        )
    }

    fun resetAuthored(group: String): PaletteMutation =
        accept(
            options.copy(
                listSelections = options.listSelections - group,
                listRemovals = options.listRemovals - group,
            )
        )

    /** Restore native options and selection; leave complications intact. */
    fun resetPalettes(): PaletteMutation =
        accept(
            options.copy(
                palettes = emptyList(),
                paletteIds = emptyList(),
                presetColors = emptyMap(),
                removedPresets = emptySet(),
                selectedPreset = null,
                listSelections =
                    options.listSelections.filterKeys { id ->
                        design.listPalettes.any { it.id == id && !it.isPalette }
                    },
                listRemovals = emptyMap(),
            )
        )
}
