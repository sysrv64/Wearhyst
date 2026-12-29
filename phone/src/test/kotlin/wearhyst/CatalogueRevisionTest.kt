// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import org.junit.Test
import org.junit.Assert.*

class CatalogueRevisionTest {
    @Test fun updateBundledAfterAppUpgrade() {
        assertTrue(shouldStageBundled(2,3))
        assertTrue(shouldStageBundled(null,3))
        assertFalse(shouldStageBundled(3,3))
        assertFalse(shouldStageBundled(4,3))
        assertFalse(shouldStageBundled(3,null))
        assertTrue(shouldStageBundled(null,null))
    }
}
