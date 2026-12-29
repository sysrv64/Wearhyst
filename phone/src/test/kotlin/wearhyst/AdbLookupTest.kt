// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import org.junit.Assert.*
import org.junit.Test

class AdbLookupTest {
    @Test fun pairingAndConnectionUseDistinctServiceTypes(){
        assertEquals("_adb-tls-pairing._tcp.",AdbService.PAIR.type)
        assertEquals("_adb-tls-connect._tcp.",AdbService.CONNECT.type)
        assertNotEquals(AdbService.PAIR.type,AdbService.CONNECT.type)
    }
    @Test fun lookupInitialPairingOnlyAtEnteredHost(){
        val q=AdbLookup(AdbService.PAIR,null,"192.168.1.5")
        assertEquals(setOf(WirelessEndpoint("192.168.1.5",42981)),q.endpoints("adb-GUID-a1",listOf("192.168.1.5","192.168.1.6","2001:db8::1"),42981))
        assertTrue(q.endpoints("studio-QR",listOf("192.168.1.5"),42981).isEmpty())
        assertTrue(q.endpoints("adb-GUID",listOf("192.168.1.6"),42981).isEmpty())
    }
    @Test fun knownGuidSupportsNewPortAndAddress(){
        val q=AdbLookup(AdbService.CONNECT,"DEVICE")
        val new=WirelessEndpoint("10.0.0.20",38852)
        assertEquals(setOf(new),q.endpoints("adb-DEVICE-abcABC",listOf("10.0.0.20"),38852))
        assertTrue(q.endpoints("adb-OTHER",listOf("10.0.0.20"),38852).isEmpty())
    }
    @Test fun ambiguousEndpointsFailClosedAndDuplicatesCollapse(){
        val q=AdbLookup(AdbService.CONNECT,null,"192.168.1.5")
        val a=WirelessEndpoint("192.168.1.5",31201)
        val b=WirelessEndpoint("192.168.1.5",31202)
        assertEquals(a,q.unique(listOf(a,a)))
        assertNull(q.unique(listOf(a,b)))
        assertNull(q.unique(emptyList()))
    }
    @Test fun invalidPublicAndNonNumericAddressesAreRejected(){
        val q=AdbLookup(AdbService.CONNECT,"GUID")
        assertTrue(q.endpoints("adb-GUID",listOf("example.com","1.1.1.1","::1","127.0.0.1"),1234).isEmpty())
        assertTrue(q.endpoints("adb-GUID",listOf("192.168.1.2"),0).isEmpty())
        assertThrows(IllegalArgumentException::class.java){AdbLookup(AdbService.PAIR,null,null)}
    }
}
