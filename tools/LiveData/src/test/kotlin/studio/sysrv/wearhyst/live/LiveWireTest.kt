// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst.live

import org.junit.Assert.*
import org.junit.Test

class LiveWireTest {
    private val now = 1_798_000_000_000L

    private fun sample() =
        LiveSnapshot(
            now,
            now + 120_000,
            now - 120_000,
            now + 900_000,
            410,
            now + 900_000,
            now + 1_800_000,
        )

    @Test
    fun roundTripAndClear() {
        val s = sample()
        assertEquals(LiveWire.SIZE, LiveWire.encode(s).size)
        assertEquals(s, LiveWire.decode(LiveWire.encode(s), now))
        val empty = LiveSnapshot(now)
        assertTrue(LiveWire.decode(LiveWire.encode(empty), now)!!.empty)
    }

    @Test
    fun rejectsMalformedAndClockSkew() {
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

    @Test
    fun deadlineAndJourneyExpireAndFallback() {
        val s = sample()
        assertEquals(LiveKind.ROUTE, s.journey(now)?.kind)
        assertEquals(41f, s.journey(now)?.progress)
        assertEquals(LiveKind.ETA, s.deadline(now)?.kind)
        assertNull(s.journey(now + 120_000))
        assertEquals(LiveKind.EVENT, s.deadline(now + 120_000)?.kind)
        assertNull(s.deadline(now + 900_000))
    }

    @Test
    fun estimatedTimeIsNotReportedRouteProgress() {
        val s = sample().copy(progressPermille = -1)
        assertEquals(LiveKind.TIME, s.journey(now)?.kind)
        assertNull(s.journey(now)?.progress)
        assertNull(s.copy(journeyStartedAtMillis = 0).journey(now))
        assertFalse(LiveWire.structurallyValid(s.copy(journeyStartedAtMillis = now + 1)))
    }

    @Test
    fun rejectsOutOfRangeDeadlinesAndExpiry() {
        val s = sample()
        for (bad in
            listOf(
                s.copy(arrivalMillis = now),
                s.copy(arrivalMillis = now + LiveWire.HORIZON_MILLIS + 1),
                s.copy(navigationExpiresAtMillis = now + LiveWire.NAV_TTL_MILLIS + 1),
                s.copy(calendarExpiresAtMillis = now + LiveWire.CALENDAR_TTL_MILLIS + 1),
                s.copy(eventStartMillis = 0),
                s.copy(progressPermille = -1, arrivalMillis = 0),
            )) assertFalse(LiveWire.structurallyValid(bad))
    }

    @Test
    fun inboxBindsOneLocalPeerRejectsReplaysAndHonorsPause() {
        val good = LiveWire.encode(sample())
        val newer = LiveWire.encode(sample().copy(sentAtMillis = now + 1))
        val clear = LiveWire.encode(LiveSnapshot(now + 2))
        val different = LiveWire.encode(sample().copy(progressPermille = 42))
        fun check(
            enabled: Boolean = true,
            from: String = "phone-a",
            bound: String? = "phone-a",
            last: Long = now,
            previous: ByteArray? = good,
            packet: ByteArray = newer,
        ) = decideLivePacket(enabled, from, bound, last, previous, packet, now + 2)
        assertEquals(LivePacketDecision.APPLY, check())
        assertEquals(LivePacketDecision.REJECT, check(enabled = false))
        assertEquals(LivePacketDecision.REJECT, check(from = "phone-b"))
        assertEquals(LivePacketDecision.UNCHANGED, check(packet = good))
        assertEquals(LivePacketDecision.REJECT, check(packet = different))
        assertEquals(LivePacketDecision.REJECT, check(last = now + 1, packet = good))
        assertEquals(LivePacketDecision.APPLY, check(packet = clear))
        assertEquals(
            LivePacketDecision.UNCHANGED,
            check(bound = null, last = 0, previous = null, packet = clear),
        )
        assertEquals(
            LivePacketDecision.APPLY,
            check(bound = null, last = 0, previous = null, packet = good),
        )
    }

    @Test
    fun exactV1CompatibilityAndNegotiatedV2() {
        val legacy = sample()
        val bytes = LiveWire.encode(legacy)
        val expected =
            java.nio.ByteBuffer.allocate(56)
                .putInt(0x574C5631)
                .putLong(now)
                .putLong(now + 120_000)
                .putLong(now - 120_000)
                .putLong(now + 900_000)
                .putInt(410)
                .putLong(now + 900_000)
                .putLong(now + 1_800_000)
                .array()
        assertArrayEquals(expected, bytes)
        val window =
            legacy.copy(
                windowExpiresAtMillis = now + 900_000,
                windowStartMillis = now + 120_000,
                windowEndMillis = now + 240_000,
            )
        assertThrows(IllegalArgumentException::class.java) { LiveWire.encode(window) }
        val v2 = LiveWire.encodeV2(window)
        assertEquals(80, v2.size)
        assertEquals(window, LiveWire.decode(v2, now))
        assertEquals(legacy, LiveWire.decode(LiveWire.encodeV2(legacy), now))
        assertTrue(LiveWire.matchesPath(LiveWire.PATH, bytes))
        assertTrue(LiveWire.matchesPath(LiveWire.WINDOW_PATH, v2))
        assertFalse(LiveWire.matchesPath(LiveWire.PATH, v2))
        assertFalse(LiveWire.matchesPath(LiveWire.WINDOW_PATH, bytes))
        assertNull(LiveWire.decode(v2.copyOf(56), now))
        assertNull(LiveWire.decode(bytes.copyOf(80), now))
        assertEquals(legacy.deadline(now), window.deadline(now))
        assertEquals(legacy.journey(now), window.journey(now))
    }

    @Test
    fun nativeCalendarWindowTransitionsAtRealBoundaries() {
        val s =
            LiveSnapshot(
                now,
                windowExpiresAtMillis = now + 900_000,
                windowStartMillis = now + 60_000,
                windowEndMillis = now + 180_000,
            )
        val upcoming = s.calendarTimeline(now)
        assertEquals(listOf(CalendarPhase.START, CalendarPhase.END), upcoming.map { it.phase })
        assertEquals(now + 60_000, upcoming[0].validUntilMillis)
        assertEquals(now + 60_000, upcoming[1].validFromMillis)
        assertEquals(60f, upcoming[0].remainingSeconds(now), 0f)
        assertEquals(86400f, upcoming[0].maxSeconds, 0f)
        assertEquals(0f, upcoming[0].remainingSeconds(now + 60_000), 0f)
        val active = s.calendarTimeline(now + 60_000).single()
        assertEquals(CalendarPhase.END, active.phase)
        assertEquals(120f, active.remainingSeconds(now + 60_000), 0f)
        assertEquals(0f, active.remainingSeconds(Long.MAX_VALUE), 0f)
        assertEquals(86400f, active.remainingSeconds(Long.MIN_VALUE), 0f)
        assertTrue(s.calendarTimeline(now + 180_000).isEmpty())
        val short = s.copy(windowExpiresAtMillis = now + 30_000)
        assertEquals(CalendarPhase.START, short.calendarTimeline(now).single().phase)
        assertTrue(short.calendarTimeline(now + 30_000).isEmpty())
        val inProgress = s.copy(windowStartMillis = now - 1000)
        assertEquals(CalendarPhase.END, inProgress.calendarTimeline(now).single().phase)
        assertFalse(inProgress.empty)
    }

    @Test
    fun rejectsMalformedWindowAndAcrossVersionReplays() {
        val s =
            LiveSnapshot(
                now,
                windowExpiresAtMillis = now + 600_000,
                windowStartMillis = now + 1000,
                windowEndMillis = now + 60_000,
            )
        for (bad in
            listOf(
                s.copy(windowStartMillis = 0),
                s.copy(windowEndMillis = now),
                s.copy(windowEndMillis = s.windowStartMillis),
                s.copy(windowExpiresAtMillis = 0),
                s.copy(windowExpiresAtMillis = now + LiveWire.CALENDAR_TTL_MILLIS + 1),
                s.copy(
                    windowStartMillis = now + LiveWire.HORIZON_MILLIS + 1,
                    windowEndMillis = now + LiveWire.HORIZON_MILLIS + 2,
                ),
                s.copy(windowEndMillis = Long.MAX_VALUE),
            )) {
            assertFalse(LiveWire.structurallyValid(bad))
            assertThrows(IllegalArgumentException::class.java) { LiveWire.encodeV2(bad) }
        }
        val packet = LiveWire.encodeV2(s)
        val clearV1 = LiveWire.encode(LiveSnapshot(now + 1))
        fun decide(
            from: String = "phone-a",
            adopted: String? = "phone-a",
            enabled: Boolean = true,
            ts: Long = now,
            previous: ByteArray? = packet,
            bytes: ByteArray = clearV1,
        ) = decideLivePacket(enabled, from, adopted, ts, previous, bytes, now + 2)
        assertEquals(LivePacketDecision.APPLY, decide())
        assertTrue(LiveWire.decode(clearV1, now + 2)!!.calendarTimeline(now + 2).isEmpty())
        assertEquals(
            LivePacketDecision.REJECT,
            decide(ts = now + 1, previous = clearV1, bytes = packet),
        )
        assertEquals(LivePacketDecision.REJECT, decide(from = "phone-b"))
        assertEquals(LivePacketDecision.REJECT, decide(enabled = false))
        assertEquals(LivePacketDecision.UNCHANGED, decide(adopted = null, ts = 0, previous = null))
        assertEquals(
            LivePacketDecision.APPLY,
            decide(adopted = null, ts = 0, previous = null, bytes = packet),
        )
        assertEquals(LivePacketDecision.UNCHANGED, decide(bytes = packet))
    }

    @Test
    fun boundedCalendarSelectionPrefersActiveThenNext() {
        val ongoing = TimedEvent(now - 3000, now + 100_000)
        val endsEarlier = TimedEvent(now - 2000, now + 60_000)
        val future = TimedEvent(now + 30_000, now + 50_000)
        val futureLater = TimedEvent(now + 300_000, now + 400_000)
        val selected =
            selectCalendarEvents(now, sequenceOf(futureLater, ongoing, future, endsEarlier))
        assertEquals(future.startMillis, selected.nextStartMillis)
        assertEquals(endsEarlier, selected.window)
        assertEquals(future, selectCalendarEvents(now, sequenceOf(futureLater, future)).window)
        assertEquals(CalendarSelection(), selectCalendarEvents(now, sequenceOf(ongoing, future), 1))
        assertNull(selectCalendarEvents(now, sequenceOf(TimedEvent(0, Long.MAX_VALUE))).window)
        assertNull(selectCalendarEvents(now, sequenceOf(TimedEvent(now + 3000, now + 3000))).window)
        assertNull(
            selectCalendarEvents(
                    now,
                    sequenceOf(TimedEvent(now + 1, now + LiveWire.HORIZON_MILLIS + 2)),
                )
                .window
        )
        assertNull(selectCalendarEvents(now, sequenceOf(TimedEvent(now - 10_000, now))).window)
    }

    @Test
    fun leaseFailsClosedAfterRebootClockChangeAndExpiry() {
        val elapsed = 123_456L
        val lease = LiveWire.CALENDAR_TTL_MILLIS
        fun remaining(
            wall: Long = now + 60_000,
            m: Long = elapsed + 60_000,
            boot: Int = 7,
            received: Int = 7,
        ) = calendarLeaseRemaining(now, elapsed, received, wall, m, boot)
        assertEquals(lease - 60_000, remaining())
        assertEquals(0L, remaining(boot = 8))
        assertEquals(0L, remaining(m = 0))
        assertEquals(0L, remaining(received = -1, boot = -1))
        assertEquals(0L, remaining(wall = now - 1))
        assertEquals(0L, remaining(wall = now + 90_001))
        assertEquals(0L, remaining(wall = now + lease, m = elapsed + lease))
        assertEquals(lease - 90_000, remaining(wall = now + 90_000))
    }

    @Test
    fun targetClockUsesWatchZoneAndRealDstOffset() {
        val instant = java.time.Instant.parse("2026-03-29T01:30:00Z").toEpochMilli()
        val reading = CalendarWindowReading(CalendarPhase.END, instant, instant - 60_000, instant)
        assertEquals("01:30", reading.watchLocalClock(java.time.ZoneOffset.UTC))
        assertEquals("03:30", reading.watchLocalClock(java.time.ZoneId.of("Europe/Berlin")))
        assertEquals("06:30", reading.watchLocalClock(java.time.ZoneOffset.ofHours(5)))
    }
}
