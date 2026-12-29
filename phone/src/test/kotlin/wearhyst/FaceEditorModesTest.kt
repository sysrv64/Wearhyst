// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import org.junit.Assert.*
import org.junit.Test
import studio.sysrv.awa.*
import studio.sysrv.wearos.catalogue.*

class FaceEditorModesTest {
    private fun hybrid(): Design =
        Design(
            CatalogueEntry(
                "sample",
                "Sample",
                "studio.test.sample",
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
                "accent_palette",
                "original",
                listOf(PalettePreset("original", "Original", listOf("#123456"), false)),
            ),
            emptyList(),
            listOf(
                ListPaletteSpec(
                    "palette",
                    "Artwork",
                    "classic",
                    listOf(
                        ListPreset("classic", "Classic", false),
                        ListPreset("custom_accents", "Custom accents", false),
                        ListPreset("green", "Green", true),
                    ),
                ),
                ListPaletteSpec(
                    "peer_zone",
                    "Time zone",
                    "device",
                    listOf(
                        ListPreset("device", "Device", false),
                        ListPreset("utc", "UTC", false),
                    ),
                ),
            ),
        )

    @Test
    fun selectingNativePresetOnlyActivatesTheActualAccentMode() {
        val face = hybrid()
        val previous =
            Options(
                listSelections = mapOf("peer_zone" to "utc"),
                listRemovals = mapOf("palette" to setOf("green")),
            )
        assertFalse(face.nativeColorsActive(previous))
        val next = face.enableNativeAccentMode(previous)
        assertTrue(face.nativeColorsActive(next))
        assertEquals(
            mapOf("palette" to "custom_accents", "peer_zone" to "utc"),
            next.listSelections,
        )
        assertEquals(mapOf("palette" to setOf("green")), next.listRemovals)
    }

    @Test
    fun independentAccentColorsNeverReplaceArtworkSelections() {
        val face = hybrid().copy(listPalettes = hybrid().listPalettes.drop(1))
        val previous = Options(listSelections = mapOf("peer_zone" to "utc"))
        assertEquals(previous, face.enableNativeAccentMode(previous))
        assertTrue(face.nativeColorsActive(previous))
    }
}
