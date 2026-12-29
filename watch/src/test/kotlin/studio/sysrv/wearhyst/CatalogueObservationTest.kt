// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import org.junit.Assert.*
import org.junit.Test

class CatalogueObservationTest {
    @Test fun futureNamesAreObservedOnlyWhenVisibleAndNeverTreatedAsOwned() {
        val fresh = "studio.sysrv.quartet.future_face"
        val owned = "studio.sysrv.wearhyst.watchfacepush.future_face"
        val invisible = "studio.sysrv.quartet.hidden"
        val names = setOf(fresh, owned, invisible)
        val wire = ("OBSERVE1\n" + names.sorted().joinToString("\n") + "\n").toByteArray()
        assertEquals(names, CatalogueObservation.parse(wire))
        val probed = mutableListOf<String>()
        val observed = CatalogueObservation.observed(names, setOf(owned)) {
            probed += it
            it == fresh
        }
        assertEquals(listOf(fresh), observed)
        assertEquals(setOf(fresh, invisible), probed.toSet())
        assertFalse(owned in probed)
        assertTrue(CatalogueObservation.parse(ByteArray(0)).isEmpty())
    }

    @Test fun malformedRequestsAreRejected() {
        for (message in listOf(
            "OTHER\nstudio.sysrv.face\n",
            "OBSERVE1\n*\n",
            "OBSERVE1\ncom.example.face\ncom.example.face\n",
            "OBSERVE1\ncom.example.z\ncom.example.a\n",
            "OBSERVE1\ncom.example.face",
            "OBSERVE1\ncom.example.face|com.android.settings\n",
        )) assertThrows(IllegalArgumentException::class.java) {
            CatalogueObservation.parse(message.toByteArray())
        }
        assertThrows(IllegalArgumentException::class.java) {
            CatalogueObservation.parse(ByteArray(CatalogueObservation.MAX_REQUEST_BYTES + 1))
        }
    }
}
