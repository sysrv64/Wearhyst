// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import studio.sysrv.awa.Design
import studio.sysrv.awa.ListPaletteSpec
import studio.sysrv.awa.Options

/**
 * A baked artwork palette can opt into separately authored native accent roles. The two signed
 * option IDs are part of the catalogue contract, not guessed from display labels. Independent
 * accent controls never change a list choice.
 */
internal fun Design.accentModeGroup(): ListPaletteSpec? =
    if (palette?.id == "accent_palette")
        listPalettes.singleOrNull { group ->
            group.id == "palette" && group.presets.any { it.id == "custom_accents" }
        }
    else null

internal fun Design.nativeColorsActive(options: Options): Boolean =
    accentModeGroup()?.let { group ->
        (options.listSelections[group.id] ?: group.defaultId) == "custom_accents"
    } ?: true

internal fun Design.enableNativeAccentMode(options: Options): Options =
    accentModeGroup()?.let { group ->
        // Explicit activation only when the user selects/saves a native preset.
        // Do not alter any unrelated artwork or regional options.
        val removed = options.listRemovals[group.id].orEmpty() - "custom_accents"
        val remainingRemovals =
            if (removed.isEmpty()) options.listRemovals - group.id
            else options.listRemovals + (group.id to removed)
        options.copy(
            listSelections = options.listSelections + (group.id to "custom_accents"),
            listRemovals = remainingRemovals,
        )
    } ?: options
