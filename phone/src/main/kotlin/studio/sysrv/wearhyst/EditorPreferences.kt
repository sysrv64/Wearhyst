// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import studio.sysrv.awa.*

/** Pure encoding of persisted options, shared by Android Home and JVM tests. */
internal object EditorPreferences {
    private fun paletteKeys(id: String) =
        listOf(
                "palette-spec.",
                "colors.",
                "palette-ids.",
                "preset-colors.",
                "preset-hidden.",
                "preset-selected.",
                "list-selected.",
                "list-hidden.",
            )
            .map { it + id }

    /**
     * A previous schema may be an exact subset of the current authored schema. Adding choices must
     * not erase selected palettes, overrides or hidden presets. Existing identifiers, colors, role
     * counts, defaults and removal policy must remain identical. If any original choice changed,
     * fall back to normalization without importing old palette state.
     */
    private data class Migration(val native: Boolean, val lists: Boolean)

    private fun migration(previous: String?, design: Design): Migration {
        if (previous == null || previous == design.paletteSignature) return Migration(true, true)
        if (previous.length > 100_000) return Migration(false, false)
        val sections = previous.split('|')
        if (sections.size != 2) return Migration(false, false)
        val native = sections[0]
        val lists = sections[1]
        if (native.isNotEmpty()) {
            val palette = design.palette ?: return Migration(false, false)
            val fields = native.split(':', limit = 3)
            if (fields.size != 3 || fields[0] != palette.id || fields[1] != palette.defaultId) {
                return Migration(false, false)
            }
            val previousRows = fields[2].split(';')
            val currentRows =
                palette.presets.associate { row ->
                    row.id to "${row.id}=${row.colors.joinToString(",")}:${row.removable}"
                }
            val previousIds = previousRows.map { it.substringBefore('=') }
            if (
                previousRows.size !in 1..100 ||
                    previousIds.distinct().size != previousRows.size ||
                    palette.defaultId !in previousIds ||
                    previousRows.any { currentRows[it.substringBefore('=')] != it }
            )
                return Migration(false, false)
        }
        if (lists.isNotEmpty()) {
            val oldGroups = lists.split('/')
            if (oldGroups.size !in 1..12) return Migration(false, false)
            val seen = mutableSetOf<String>()
            for (oldGroup in oldGroups) {
                val fields = oldGroup.split(':', limit = 3)
                if (fields.size != 3 || !seen.add(fields[0])) return Migration(false, false)
                val group =
                    design.listPalettes.singleOrNull { it.id == fields[0] }
                        ?: return Migration(false, false)
                if (group.defaultId != fields[1]) return Migration(false, false)
                val previousRows = fields[2].split(';')
                val currentRows = group.presets.associate { it.id to "${it.id}:${it.removable}" }
                val oldIds = previousRows.map { it.substringBefore(':') }
                if (
                    previousRows.size !in 1..100 ||
                        oldIds.distinct().size != previousRows.size ||
                        group.defaultId !in oldIds ||
                        previousRows.any { currentRows[it.substringBefore(':')] != it }
                )
                    return Migration(false, false)
            }
        }
        // A newly introduced native/list group has no prior owned state. Never
        // resurrect values left in old preference keys for an absent group.
        return Migration(native.isNotEmpty(), lists.isNotEmpty())
    }

    fun load(f: Design, get: (String) -> String?): Options {
        val id = f.id
        val migration = migration(get("palette-spec." + id), f)
        fun value(key: String): String? {
            val allowed = if (key.startsWith("list-")) migration.lists else migration.native
            return if (allowed) get(key + id) else null
        }
        fun decodeEntries(text: String?) =
            text
                .orEmpty()
                .split(';')
                .mapNotNull { row ->
                    row.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] }
                }
                .toMap()
        fun entries(key: String) = decodeEntries(value(key))
        val generalGroups = f.listPalettes.filterNot { it.isPalette }.map { it.id }.toSet()
        val savedListSelections =
            decodeEntries(get("list-selected." + id)).filterKeys {
                migration.lists || it in generalGroups
            }
        return f.normalizedOptions(
            Options(
                palettes =
                    value("colors.").orEmpty().split(';').filter(String::isNotBlank).map {
                        it.split(',')
                    },
                icons =
                    f.slots
                        .mapNotNull { slot -> get("icon.$id.$slot")?.let { slot to it } }
                        .toMap(),
                presetColors = entries("preset-colors.").mapValues { it.value.split(',') },
                removedPresets =
                    value("preset-hidden.").orEmpty().split(',').filter(String::isNotBlank).toSet(),
                selectedPreset = value("preset-selected."),
                listSelections = savedListSelections,
                listRemovals = entries("list-hidden.").mapValues { it.value.split(',').toSet() },
                paletteIds =
                    value("palette-ids.")
                        .orEmpty()
                        .split(',')
                        .filter(String::isNotBlank)
                        .mapNotNull(String::toIntOrNull),
            )
        )
    }

    /** Clear previous keys atomically before writing: null means remove. */
    fun changes(f: Design, opt: Options, existingKeys: Set<String>): Map<String, String?> {
        val normalized = f.normalizedOptions(opt)
        val id = f.id
        return buildMap {
            (paletteKeys(id) + existingKeys.filter { it.startsWith("icon.$id.") }).forEach {
                put(it, null)
            }
            put("palette-spec." + id, f.paletteSignature)
            put("colors." + id, normalized.palettes.joinToString(";") { it.joinToString(",") })
            put("palette-ids." + id, normalized.paletteIds.joinToString(","))
            put(
                "preset-colors." + id,
                normalized.presetColors.entries.joinToString(";") {
                    it.key + "=" + it.value.joinToString(",")
                },
            )
            put("preset-hidden." + id, normalized.removedPresets.joinToString(","))
            put("preset-selected." + id, normalized.selectedPreset)
            put(
                "list-selected." + id,
                normalized.listSelections.entries.joinToString(";") { it.key + "=" + it.value },
            )
            put(
                "list-hidden." + id,
                normalized.listRemovals.entries.joinToString(";") {
                    it.key + "=" + it.value.joinToString(",")
                },
            )
            normalized.icons.forEach { (slot, value) -> put("icon.$id.$slot", value) }
        }
    }
}
