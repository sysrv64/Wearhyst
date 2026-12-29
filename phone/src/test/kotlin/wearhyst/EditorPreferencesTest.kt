// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import org.junit.Assert.*
import org.junit.Test
import studio.sysrv.awa.*
import studio.sysrv.wearos.catalogue.*

class EditorPreferencesTest {
    private fun face(id: String = "sample", colors: List<String> = listOf("#123456", "#AABBCC")) =
        Design(
            CatalogueEntry(
                id,
                id,
                "studio.test.$id",
                1,
                "1",
                4,
                36,
                36,
                "",
                "",
                emptyList(),
                BundleDescriptor("raw.zip", "", 100, 2, 200),
                PreviewDescriptor("preview.png", "", 100, 100, 100, "image/png"),
            ),
            false,
            PaletteSpec(
                "palette",
                "base",
                listOf(
                    PalettePreset("base", "Base", colors, false),
                    PalettePreset("other", "Other", listOf("#001122", "#334455"), true),
                ),
            ),
            listOf(SlotSpec(1, setOf("SHORT_TEXT", "EMPTY"))),
            listOf(
                ListPaletteSpec(
                    "theme",
                    "Style",
                    "one",
                    listOf(
                        ListPreset("one", "One", false),
                        ListPreset("two", "Two", true),
                        ListPreset("three", "Three", true),
                    ),
                )
            ),
        )

    private fun write(map: MutableMap<String, String>, f: Design, o: Options) =
        EditorPreferences.changes(f, o, map.keys).forEach { (key, value) ->
            if (value == null) map.remove(key) else map[key] = value
        }

    @Test
    fun allEditorChangesRoundTripAndClearedValuesAreRemoved() {
        val f = face()
        val map = mutableMapOf("unrelated" to "safe", "icon.another.1" to "EMPTY")
        val opt =
            f.normalizedOptions(
                Options(
                    palettes = listOf(listOf("#7A1234", "#11BB22"), listOf("#444444", "#888888")),
                    paletteIds = listOf(1, 3),
                    presetColors = mapOf("base" to listOf("#010203", "#040506")),
                    removedPresets = setOf("other"),
                    selectedPreset = "awa_3",
                    listSelections = mapOf("theme" to "two"),
                    listRemovals = mapOf("theme" to setOf("three")),
                    icons = mapOf(1 to "WATCH_BATTERY"),
                )
            )
        write(map, f, opt)
        assertEquals(opt, EditorPreferences.load(f, map::get))
        assertEquals("awa_3", EditorPreferences.load(f, map::get).selectedPreset)
        assertEquals(listOf(1, 3), EditorPreferences.load(f, map::get).paletteIds)
        write(map, f, Options())
        assertEquals(Options(), EditorPreferences.load(f, map::get))
        assertFalse("preset-selected.sample" in map)
        assertFalse("icon.sample.1" in map)
        assertEquals("safe", map["unrelated"])
        assertEquals("EMPTY", map["icon.another.1"])
    }

    @Test
    fun stalePaletteSchemaDropsOnlyPaletteEdits() {
        val old = face()
        val map = mutableMapOf<String, String>()
        write(map, old, Options(selectedPreset = "other", icons = mapOf(1 to "WATCH_BATTERY")))
        assertEquals("other", EditorPreferences.load(old, map::get).selectedPreset)
        val revised = face(colors = listOf("#999999", "#111111"))
        val o = EditorPreferences.load(revised, map::get)
        assertNull(o.selectedPreset)
        assertEquals(mapOf(1 to "WATCH_BATTERY"), o.icons)
    }

    @Test
    fun malformedChoicesNeverReachCompiler() {
        val f = face()
        val data =
            mapOf(
                "colors.sample" to "#BAD;#FF0000,#00FF00",
                "palette-ids.sample" to "1,12",
                "preset-selected.sample" to "unavailable",
                "preset-hidden.sample" to "base,notreal",
                "preset-colors.sample" to "base=bad,bad;notreal=#000000,#FFFFFF",
                "list-selected.sample" to "theme=missing",
                "list-hidden.sample" to "theme=one,invalid",
                "icon.sample.1" to "NONEXISTENT",
            )
        assertEquals(Options(), EditorPreferences.load(f, data::get))
    }

    @Test
    fun changingOneFaceNeverTouchesAnother() {
        val map = mutableMapOf<String, String>()
        val a = face("first")
        val b = face("second")
        write(map, a, Options(selectedPreset = "other"))
        write(map, b, Options(listSelections = mapOf("theme" to "two")))
        write(map, a, Options())
        assertEquals(Options(), EditorPreferences.load(a, map::get))
        assertEquals(mapOf("theme" to "two"), EditorPreferences.load(b, map::get).listSelections)
    }

    @Test
    fun additiveNativeAndListChoicesKeepExistingSelectionsAndEdits() {
        val old = face()
        val map = mutableMapOf<String, String>()
        val original =
            old.normalizedOptions(
                Options(
                    selectedPreset = "other",
                    presetColors = mapOf("other" to listOf("#010101", "#020202")),
                    palettes = listOf(listOf("#AB1234", "#BA4321")),
                    listSelections = mapOf("theme" to "two"),
                    listRemovals = mapOf("theme" to setOf("three")),
                    icons = mapOf(1 to "WATCH_BATTERY"),
                )
            )
        write(map, old, original)
        val palette = requireNotNull(old.palette)
        val group = old.listPalettes.single()
        val revised =
            old.copy(
                palette =
                    palette.copy(
                        presets =
                            palette.presets +
                                PalettePreset("new", "New", listOf("#FF1234", "#BA4321"), true)
                    ),
                listPalettes =
                    listOf(group.copy(presets = group.presets + ListPreset("four", "Four", true))),
            )
        assertEquals(original, EditorPreferences.load(revised, map::get))
        // Reordering is additive-compatible: identifiers, not row order, own preferences.
        val reordered =
            revised.copy(
                palette =
                    requireNotNull(revised.palette)
                        .copy(presets = requireNotNull(revised.palette).presets.reversed())
            )
        assertEquals(original, EditorPreferences.load(reordered, map::get))
    }

    @Test
    fun changedOriginalListOrNativeRoleSchemaDoesNotImportOldPaletteState() {
        val old = face()
        val map = mutableMapOf<String, String>()
        write(
            map,
            old,
            Options(
                selectedPreset = "other",
                listSelections = mapOf("theme" to "two"),
                icons = mapOf(1 to "WATCH_BATTERY"),
            ),
        )
        val group = old.listPalettes.single()
        val missing =
            old.copy(
                listPalettes =
                    listOf(group.copy(presets = group.presets.filterNot { it.id == "two" }))
            )
        val stale = EditorPreferences.load(missing, map::get)
        assertNull(stale.selectedPreset)
        assertTrue(stale.listSelections.isEmpty())
        assertEquals(mapOf(1 to "WATCH_BATTERY"), stale.icons)
    }

    @Test
    fun introducingNativeAccentsDoesNotResurrectAbsentNativeState() {
        val base = face()
        val old = base.copy(palette = null)
        val map = mutableMapOf<String, String>()
        write(map, old, Options(listSelections = mapOf("theme" to "two")))
        // Values that were never valid under the old list-only schema are ignored.
        map["preset-selected.sample"] = "other"
        map["preset-colors.sample"] = "other=#010101,#020202"
        val revised = EditorPreferences.load(base, map::get)
        assertNull(revised.selectedPreset)
        assertTrue(revised.presetColors.isEmpty())
        assertEquals(mapOf("theme" to "two"), revised.listSelections)
    }

    @Test
    fun generalSelectionsSurviveUnrelatedPaletteSchemaChanges() {
        val old =
            face().let { candidate ->
                candidate.copy(
                    listPalettes =
                        candidate.listPalettes +
                            ListPaletteSpec(
                                "peer_zone",
                                "Peer zone",
                                "device",
                                listOf(
                                    ListPreset("device", "Device", false),
                                    ListPreset("utc", "UTC", false),
                                ),
                            )
                )
            }
        val map = mutableMapOf<String, String>()
        write(
            map,
            old,
            Options(selectedPreset = "other", listSelections = mapOf("peer_zone" to "utc")),
        )
        val revised = old.copy(palette = face(colors = listOf("#010101", "#232323")).palette)
        val result = EditorPreferences.load(revised, map::get)
        assertNull(result.selectedPreset)
        assertEquals(mapOf("peer_zone" to "utc"), result.listSelections)
    }
}
