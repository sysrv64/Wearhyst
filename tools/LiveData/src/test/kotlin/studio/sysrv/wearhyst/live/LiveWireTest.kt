// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst.live

import org.junit.Assert.*
import org.junit.Test

class LiveWireTest {
    private val now = 1_798_000_000_000L
    private fun sample() = LiveSnapshot(now, now + 120_000, now - 120_000,
        now + 900_000, 410, now + 900_000, now + 1_800_000)

    @Test fun roundTripAndClear() {
        val s = sample()
        assertEquals(LiveWire.SIZE, LiveWire.encode(s).size)
        assertEquals(s, LiveWire.decode(LiveWire.encode(s), now))
        val empty = LiveSnapshot(now)
        assertTrue(LiveWire.decode(LiveWire.encode(empty), now)!!.empty)
    }

    @Test fun rejectsMalformedAndClockSkew() {
        val good = LiveWire.encode(sample())
        assertNull(LiveWire.decode(good.copyOf(good.size - 1), now))
        assertNull(LiveWire.decode(good + byteArrayOf(0), now))
        assertNull(LiveWire.decode(good.copyOf().apply { this[0] = 0 }, now))
        assertNull(LiveWire.decode(good, now - 31_000))
        assertNull(LiveWire.decode(good, now + 1_230_001))
        assertThrows(IllegalArgumentException::class.java) {
            LiveWire.encode(sample().copy(progressPermille = 1001))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LiveWire.encode(sample().copy(navigationExpiresAtMillis = 0))
        }
    }

    @Test fun deadlineAndJourneyExpireAndFallback() {
        val s = sample()
        assertEquals(LiveKind.ROUTE, s.journey(now)?.kind)
        assertEquals(41f, s.journey(now)?.progress)
        assertEquals(LiveKind.ETA, s.deadline(now)?.kind)
        assertNull(s.journey(now + 120_000))
        assertEquals(LiveKind.EVENT, s.deadline(now + 120_000)?.kind)
        assertNull(s.deadline(now + 900_000))
    }

    @Test fun estimatedTimeIsNotReportedRouteProgress() {
        val s = sample().copy(progressPermille = -1)
        assertEquals(LiveKind.TIME, s.journey(now)?.kind)
        assertNull(s.journey(now)?.progress)
        assertNull(s.copy(journeyStartedAtMillis = 0).journey(now))
        assertFalse(LiveWire.structurallyValid(s.copy(journeyStartedAtMillis = now + 1)))
    }

    @Test fun rejectsOutOfRangeDeadlinesAndExpiry() {
        val s = sample()
        for (bad in listOf(
            s.copy(arrivalMillis = now),
            s.copy(arrivalMillis = now + LiveWire.HORIZON_MILLIS + 1),
            s.copy(navigationExpiresAtMillis = now + LiveWire.NAV_TTL_MILLIS + 1),
            s.copy(calendarExpiresAtMillis = now + LiveWire.CALENDAR_TTL_MILLIS + 1),
            s.copy(eventStartMillis = 0),
            s.copy(progressPermille = -1, arrivalMillis = 0)
        )) assertFalse(LiveWire.structurallyValid(bad))
    }
    @Test fun inboxBindsOneLocalPeerRejectsReplaysAndHonorsPause() {
        val good = LiveWire.encode(sample())
        val newer = LiveWire.encode(sample().copy(sentAtMillis = now + 1))
        val clear = LiveWire.encode(LiveSnapshot(now + 2))
        val different = LiveWire.encode(sample().copy(progressPermille = 42))
        fun check(enabled: Boolean = true, from: String = "phone-a", bound: String? = "phone-a",
                  last: Long = now, previous: ByteArray? = good, packet: ByteArray = newer) =
            decideLivePacket(enabled, from, bound, last, previous, packet, now + 2)
        assertEquals(LivePacketDecision.APPLY, check())
        assertEquals(LivePacketDecision.REJECT, check(enabled = false))
        assertEquals(LivePacketDecision.REJECT, check(from = "phone-b"))
        assertEquals(LivePacketDecision.UNCHANGED, check(packet = good))
        assertEquals(LivePacketDecision.REJECT, check(packet = different))
        assertEquals(LivePacketDecision.REJECT, check(last = now + 1, packet = good))
        assertEquals(LivePacketDecision.APPLY, check(packet = clear))
        assertEquals(LivePacketDecision.UNCHANGED, check(bound = null, last = 0, previous = null, packet = clear))
        assertEquals(LivePacketDecision.APPLY, check(bound = null, last = 0, previous = null, packet = good))
    }
}
