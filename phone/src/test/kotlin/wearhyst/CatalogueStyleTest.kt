// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import org.junit.Assert.*
import org.junit.Test
import studio.sysrv.awa.SignedCatalogueStyle

internal fun styleFixture(id: String, vararg faces: String) =
    SignedCatalogueStyle(id, "Label $id", "Название $id", "标签 $id", faces.toSet())

class CatalogueStyleTest {
    @Test fun signedFutureStyleNeedsNoAppCodeAndCanOverlapOtherGroups() {
        val chips = catalogueStyleChips(listOf(
            styleFixture("new-design", "future-face", "existing-face"),
            styleFixture("classic", "existing-face"),
        ))
        assertEquals(listOf("ALL", "NEW-DESIGN", "CLASSIC"), chips.map { it.style.name })
        assertTrue(chips[0].includes("unclassified-future"))
        assertTrue(chips[1].includes("future-face"))
        assertTrue(chips[1].includes("existing-face"))
        assertFalse(chips[2].includes("future-face"))
        assertTrue(chips[2].includes("existing-face"))
        assertEquals("Название new-design", chips[1].definition?.label(java.util.Locale.forLanguageTag("ru-KZ")))
    }

    @Test fun unsupportedStylesFallBackToAllAndLegacyFilesRemainUsable() {
        val chips = catalogueStyleChips(emptyList())
        assertEquals(listOf(CatalogueStyle.ALL), chips.map { it.style })
        assertEquals(CatalogueStyle.ALL, resolveCatalogueStyle(CatalogueStyle.saved("gone"), chips))
        assertEquals(CatalogueStyle.ALL, CatalogueStyle.saved("../settings"))
        assertEquals(CatalogueStyle.ALL, CatalogueStyle.saved(null))
        assertTrue(CatalogueFilter.ANALOG.includes(true, false))
        assertFalse(CatalogueFilter.DIGITAL.includes(true, false))
        assertTrue(CatalogueFilter.INSTALLED.includes(false, true))
        assertTrue(CatalogueFilter.ALL.includes(false, false))
    }

    @Test fun viewportKeysAreStableAcrossNewMetadata() {
        val style = CatalogueStyle.saved("Industrial")
        val before = catalogueStyleChips(listOf(styleFixture("industrial", "old-face")))
        val after = catalogueStyleChips(listOf(styleFixture("industrial", "new-face"), styleFixture("fresh", "fresh-face")))
        assertEquals(style, resolveCatalogueStyle(style, before))
        assertEquals(style, resolveCatalogueStyle(style, after))
        val keys = CatalogueFilter.entries.flatMap { filter ->
            after.map { catalogueViewportPrefix(filter, it.style) }
        }
        assertEquals(12, keys.size)
        assertEquals(keys.size, keys.toSet().size)
        assertEquals("catalogue.viewport.ALL.", catalogueViewportPrefix(CatalogueFilter.ALL, CatalogueStyle.ALL))
        assertEquals("catalogue.viewport.INSTALLED.style.INDUSTRIAL.", catalogueViewportPrefix(CatalogueFilter.INSTALLED, style))
    }
}
