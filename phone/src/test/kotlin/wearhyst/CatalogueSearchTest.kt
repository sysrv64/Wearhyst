// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogueSearchTest {
    @Test
    fun queryMatchesNamesAndStableIdsAcrossCaseAndWordSeparators() {
        assertTrue(catalogueNameMatches("  ICE  edition ", "ice-edition", "Ice Edition"))
        assertTrue(catalogueNameMatches("ghost_lap", "ghost-lap", "Ghost Lap"))
        assertTrue(catalogueNameMatches("hi pass", "high-pass", "High Pass"))
        assertTrue(catalogueNameMatches("лоуп", "loupe", "Лоуп"))
        assertTrue(catalogueNameMatches("  ", "inlay", "Inlay"))
        assertTrue(catalogueNameMatches("lunar tide", "example", "Example", "A lunar tide dial"))
        assertFalse(catalogueNameMatches("ink face", "ink", "Ink"))
        assertFalse(catalogueNameMatches("inlay", "ink", "Ink"))
    }
}
