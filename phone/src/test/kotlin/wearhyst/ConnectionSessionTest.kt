// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import org.junit.Assert.*
import org.junit.Test

class ConnectionSessionTest {
    @Test fun transientLossIsReportedOnlyOnceAndCanRecover() {
        val session=ConnectionSession()
        val epoch=session.begin()
        assertEquals(ConnectionStatus.CONNECTING,session.status)
        assertFalse(session.lost(epoch))
        assertEquals(ConnectionStatus.OFFLINE,session.status)
        assertTrue(session.online(epoch))
        assertTrue(session.lost(epoch))
        assertTrue(session.reconnecting(epoch))
        assertFalse(session.lost(epoch))
        assertTrue(session.online(epoch))
        assertTrue(session.lost(epoch))
    }
    @Test fun staleCallbackCannotDisconnectNewWatch() {
        val session=ConnectionSession()
        val old=session.begin()
        session.online(old)
        session.disconnect()
        val current=session.begin()
        session.online(current)
        assertFalse(session.lost(old))
        assertFalse(session.online(old))
        assertFalse(session.reconnecting(old))
        assertEquals(ConnectionStatus.ONLINE,session.status)
    }
    @Test fun explicitlyDisconnectDoesNotTriggerRetryOrLossNotification() {
        val session=ConnectionSession()
        val old=session.begin()
        session.online(old)
        session.disconnect()
        assertFalse(session.current(old))
        assertFalse(session.lost(old))
        assertEquals(ConnectionStatus.OFFLINE,session.status)
    }
    @Test fun retryIsBounded() {
        val s=ConnectionSession();val epoch=s.begin();s.online(epoch);s.lost(epoch)
        s.reconnecting(epoch)
        assertEquals(listOf(500L,1500L,3000L,6000L),List(4){s.nextRetryDelay(epoch)})
        // Delayed callbacks cannot restart an exhausted retry series.
        s.lost(epoch);s.reconnecting(epoch)
        assertNull(s.nextRetryDelay(epoch))
        s.resetRetryBudget(epoch)
        assertEquals(500L,s.nextRetryDelay(epoch))
        s.online(epoch);s.lost(epoch)
        assertEquals(500L,s.nextRetryDelay(epoch))
    }
    @Test fun exhaustedBurstStillAllowsForegroundRecoveryWithoutResettingBudget() {
        val s=ConnectionSession()
        val epoch=s.begin()
        s.online(epoch);s.lost(epoch);s.reconnecting(epoch)
        repeat(4){assertNotNull(s.nextRetryDelay(epoch))}
        assertFalse(s.hasRetryBudget(epoch))
        s.lost(epoch)
        assertEquals(ForegroundProbe.RECOVERY,s.foregroundProbe(epoch,true,true,false,false))
        // A single dormant probe must not silently refill the aggressive burst.
        assertNull(s.nextRetryDelay(epoch))
        s.reconnecting(epoch)
        assertEquals(ForegroundProbe.NONE,s.foregroundProbe(epoch,true,true,false,false))
        assertFalse(s.lost(epoch))
        assertEquals(ForegroundProbe.RECOVERY,s.foregroundProbe(epoch,true,true,false,false))
        assertTrue(s.online(epoch))
        assertEquals(ForegroundProbe.HEARTBEAT,s.foregroundProbe(epoch,true,true,false,false))
        assertTrue(s.hasRetryBudget(epoch))
    }
    @Test fun foregroundProbeCannotOverlapBusyWorkOrOtherProbe() {
        val s=ConnectionSession();val epoch=s.begin()
        s.online(epoch);s.lost(epoch)
        assertEquals(ForegroundProbe.NONE,s.foregroundProbe(epoch,false,true,false,false))
        assertEquals(ForegroundProbe.NONE,s.foregroundProbe(epoch,true,true,true,false))
        assertEquals(ForegroundProbe.NONE,s.foregroundProbe(epoch,true,true,false,true))
        assertEquals(ForegroundProbe.NONE,s.foregroundProbe(epoch,true,false,false,false))
        s.disconnect()
        assertEquals(ForegroundProbe.NONE,s.foregroundProbe(epoch,true,true,false,false))
        // The current session cannot poll after an explicit forget either.
        assertEquals(ForegroundProbe.NONE,s.foregroundProbe(s.generation,true,false,false,false))
    }
    @Test fun recoveryHeartbeatCadenceRespectsPowerAndTransport() {
        assertEquals(15_000L,foregroundProbeDelay(false,false))
        assertEquals(15_000L,foregroundProbeDelay(true,false))
        assertEquals(30_000L,foregroundProbeDelay(true,true))
        assertEquals(60_000L,foregroundProbeDelay(false,true))
    }
    @Test fun staleRecoveryCannotResurrectForgottenOrChangedSession() {
        val s=ConnectionSession();val first=s.begin()
        s.online(first);s.lost(first)
        assertEquals(ForegroundProbe.RECOVERY,s.foregroundProbe(first,true,true,false,false))
        val next=s.begin()
        assertEquals(ForegroundProbe.NONE,s.foregroundProbe(first,true,true,false,false))
        assertFalse(s.online(first))
        assertEquals(ForegroundProbe.NONE,s.foregroundProbe(next,true,true,false,false))
        assertEquals(ConnectionStatus.CONNECTING,s.status)
        s.online(next)
        assertEquals(ForegroundProbe.HEARTBEAT,s.foregroundProbe(next,true,true,false,false))
    }
    @Test fun duplicateSameWatchReconnectNeverRequestsAnotherNavigation() {
        val session=ConnectionSession(7)
        val epoch=session.begin()
        assertEquals(WatchNavigation(WatchScreen.GATE,7),session.navigation(false))
        session.online(epoch)
        val current=session.navigation(true)
        assertEquals(WatchNavigation(WatchScreen.CATALOGUE,7),current)
        repeat(3) {
            assertTrue(session.online(epoch)) // repeated capability/inventory callback
            assertEquals(current,session.navigation(true))
        }
        assertTrue(session.lost(epoch))
        assertEquals(current,session.navigation(true))
        session.reconnecting(epoch)
        assertEquals(current,session.navigation(true))
        session.online(epoch)
        assertEquals(current,session.navigation(true))
    }
    @Test fun onlyExplicitForgetRequestsFreshCatalogueNavigation() {
        val session=ConnectionSession(42)
        val first=session.begin();session.online(first)
        assertEquals(WatchScreen.CATALOGUE,session.navigation(true).screen)
        session.forget()
        assertEquals(WatchNavigation(WatchScreen.GATE,43),session.navigation(false))
        assertFalse(session.online(first))
        val second=session.begin();session.online(second)
        assertEquals(WatchNavigation(WatchScreen.CATALOGUE,43),session.navigation(true))
        // Internal transport cleanup (such as ViewModel destruction) is not
        // an explicit user-requested screen reset.
        session.disconnect()
        assertEquals(43,session.navigationEpoch)
    }
    @Test fun capabilityEventsWakeOnlyTheRememberedReturningWatch() {
        assertTrue(rememberedCapabilityReturned(null,setOf("mine"),"mine"))
        assertTrue(rememberedCapabilityReturned(setOf("other"),setOf("other","mine"),"mine"))
        assertFalse(rememberedCapabilityReturned(setOf("mine"),setOf("mine","other"),"mine"))
        assertFalse(rememberedCapabilityReturned(setOf("mine"),setOf("other"),"mine"))
        assertFalse(rememberedCapabilityReturned(emptySet(),setOf("other"),"mine"))
        assertFalse(rememberedCapabilityReturned(emptySet(),setOf("mine"),null))
    }
    @Test fun numericIpv4IsLocalOnly() {
        listOf("192.168.0.1","10.0.0.7","172.16.0.1","172.31.255.255","169.254.1.2").forEach {
            assertTrue(it,WirelessEndpoint.localIpv4(it))
        }
        listOf("127.0.0.1","1.2.3.4","8.8.8.8","172.32.0.1","192.168.0.256","192.168.0","192.168..1","example.com","[::1]","192.168.0.-1").forEach {
            assertFalse(it,WirelessEndpoint.localIpv4(it))
        }
        assertThrows(IllegalArgumentException::class.java){WirelessEndpoint("192.168.0.1",0)}
        assertThrows(IllegalArgumentException::class.java){WirelessEndpoint("192.168.0.1",65536)}
    }
    @Test fun mdnsOnlyMatchesAuthenticatedGuid() {
        assertTrue(matchesAdbService("adb-43081FDAS000VS-QXjCrW","43081FDAS000VS"))
        assertTrue(matchesAdbService("adb-43081FDAS000VS","adb-43081FDAS000VS"))
        assertFalse(matchesAdbService("adb-43081FDAS000VSX-QXjCrW","43081FDAS000VS"))
        assertFalse(matchesAdbService("unrelated-43081FDAS000VS","43081FDAS000VS"))
        assertFalse(matchesAdbService("adb-any","*"))
        assertFalse(matchesAdbService("adb-43081FDAS000VS-X-Y","43081FDAS000VS"))
    }
}
