// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import org.junit.Assert.*
import org.junit.Test

class CatalogueViewportTest {
    @Test fun allFiltersHaveIndependentStablePersistenceKeys() {
        assertEquals(setOf("ALL", "DIGITAL", "ANALOG", "INSTALLED"),
            CatalogueFilter.entries.map{it.name}.toSet())
        for (f in CatalogueFilter.entries) assertEquals(f, CatalogueFilter.saved(f.name))
        assertEquals(CatalogueFilter.ALL,CatalogueFilter.saved(null))
        assertEquals(CatalogueFilter.ALL,CatalogueFilter.saved("legacy-or-invalid"))
    }

    @Test fun catalogueKeysMatchFullWidthHeadersAndFaceCards() {
        val keys=catalogueItemKeys(listOf("digital1", "digital2"),listOf("analog1"))
        assertEquals(listOf(CATALOGUE_HEADER_KEY,catalogueGroupKey(false),catalogueFaceKey("digital1"),
            catalogueFaceKey("digital2"),catalogueGroupKey(true),catalogueFaceKey("analog1")),keys)
        assertEquals(keys.size,keys.toSet().size)
        assertEquals(listOf(CATALOGUE_HEADER_KEY,CATALOGUE_EMPTY_KEY),catalogueItemKeys(emptyList(),emptyList()))
    }

    @Test fun futureFaceIdsCannotAliasStructuralRows() {
        val ids=listOf(CATALOGUE_HEADER_KEY,CATALOGUE_EMPTY_KEY,catalogueGroupKey(false),catalogueGroupKey(true))
        val keys=catalogueItemKeys(ids.take(2),ids.drop(2))
        assertEquals(keys.size,keys.toSet().size)
    }

    @Test fun viewportRestoresIdenticalFaceAndOffsetAfterInsertion() {
        val keys=catalogueItemKeys(listOf("a","b","c"),listOf("d"))
        val saved=CatalogueViewport(catalogueFaceKey("c"),keys.indexOf(catalogueFaceKey("c")),84)
        val changed=catalogueItemKeys(listOf("new","a","b","c"),listOf("d"))
        val restored=saved.resolve(changed)
        assertEquals(catalogueFaceKey("c"),restored.key)
        assertEquals(changed.indexOf(catalogueFaceKey("c")),restored.index)
        assertEquals(84,restored.offset)
    }

    @Test fun viewportRestoresSameAnalogFaceAfterDigitalChanges() {
        val original=catalogueItemKeys(listOf("digital1","digital2"),listOf("analog1","analog2"))
        val saved=CatalogueViewport(catalogueFaceKey("analog2"),original.indexOf(catalogueFaceKey("analog2")),21)
        val newKeys=catalogueItemKeys(emptyList(),listOf("analog1","analog2"))
        assertEquals(CatalogueViewport(catalogueFaceKey("analog2"),3,21),saved.resolve(newKeys))
    }

    @Test fun removedFaceFallbackClampsAndDropsStaleOffset() {
        val original=CatalogueViewport(catalogueFaceKey("removed"),100,450)
        val newKeys=catalogueItemKeys(listOf("a"),emptyList())
        assertEquals(CatalogueViewport(catalogueFaceKey("a"),2,0),original.resolve(newKeys))
    }

    @Test fun emptyInstalledFilterReturnsSafePlaceholder() {
        val saved=CatalogueViewport(catalogueFaceKey("formerly-installed"),7,71)
        assertEquals(CatalogueViewport(CATALOGUE_EMPTY_KEY,1,0),
            saved.resolve(catalogueItemKeys(emptyList(),emptyList())))
        assertEquals(CatalogueViewport(),saved.resolve(emptyList()))
    }

    @Test fun persistedBoundsAreNormalizedWithoutOverflow() {
        assertEquals(CatalogueViewport(null,0,0),CatalogueViewport("x".repeat(193),Int.MIN_VALUE,-1).sanitized())
        assertEquals(CatalogueViewport(null,4096,1_000_000),
            CatalogueViewport("",Int.MAX_VALUE,Int.MAX_VALUE).sanitized())
    }

    @Test fun initiallyUnscrolledFilterStartsAtItsOwnHeader() {
        val keys=catalogueItemKeys(listOf("b"),emptyList())
        assertEquals(CatalogueViewport(CATALOGUE_HEADER_KEY,0,0),CatalogueViewport().resolve(keys))
    }
}
