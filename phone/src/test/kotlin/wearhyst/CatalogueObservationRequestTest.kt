// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import org.junit.Assert.*
import org.junit.Test

class CatalogueObservationRequestTest {
    @Test fun futureNamesAreBatchedWithoutTruncationAtMaximumCatalogueSize() {
        val names = (0 until MAX_CATALOGUE_OBSERVATION_NAMES).map {
            "com.example.${"a".repeat(210)}_$it"
        }.toSet()
        val batches = catalogueObservationRequests(names)
        assertTrue(batches.size > 1)
        assertTrue(batches.all { it.size <= MAX_OBSERVATION_REQUEST_BYTES })
        val decoded = batches.flatMap {
            val rows = it.decodeToString().dropLast(1).split('\n')
            assertEquals("OBSERVE1", rows.first())
            rows.drop(1)
        }
        assertEquals(names.sorted(), decoded)
        assertTrue(catalogueObservationRequests(emptySet()).single().isEmpty())
    }

    @Test fun malformedPackageNotTransmitted() {
        assertThrows(IllegalArgumentException::class.java) {
            catalogueObservationRequests(setOf("com.example.face|com.example.other"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            catalogueObservationRequests((0..MAX_CATALOGUE_OBSERVATION_NAMES).map { "com.example.a$it" }.toSet())
        }
    }
}
