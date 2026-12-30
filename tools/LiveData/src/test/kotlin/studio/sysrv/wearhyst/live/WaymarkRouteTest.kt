// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst.live

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class WaymarkRouteTest {
    private val now = Instant.parse("2026-12-30T23:50:00Z").toEpochMilli()
    private val elapsed = 10_000L

    private fun candidate() =
        WaymarkIdentity(
            "watch-a",
            "navigator",
            "notification-key",
            now - 10_000,
            now + 8 * 60_000 + 15_000,
            now + 12 * 60_000,
            now + 72 * 60_000,
            "UTC",
        )

    @Test
    fun explicitConsentAndBoundedFreshness() {
        val session = WaymarkSession()
        val first = requireNotNull(session.observe(candidate(), now, elapsed))
        assertFalse(first.confirmed)
        assertEquals(0L, session.expiry(candidate(), now, elapsed, now + 1_200_000, now + 180_000))
        val confirmed = requireNotNull(session.confirm(first.token, candidate(), now, elapsed))
        assertTrue(confirmed.confirmed)
        assertEquals(
            now + 170_000,
            session.expiry(candidate(), now, elapsed, now + 1_200_000, now + 180_000),
        )
        assertEquals(
            now + 20_000,
            session.expiry(candidate(), now, elapsed, now + 1_200_000, now + 20_000),
        )
        assertEquals(
            now + 9_000,
            session.expiry(candidate(), now, elapsed, now + 9_000, now + 180_000),
        )
    }

    @Test
    fun routeEventTargetAndZoneChangesNeverReconfirm() {
        val changes =
            listOf(
                candidate().copy(target = "watch-b"),
                candidate().copy(navigator = "different"),
                candidate().copy(notificationKey = "another"),
                candidate().copy(notificationPostedAtMillis = now),
                candidate().copy(arrivalMillis = candidate().arrivalMillis + 60_000),
                candidate().copy(eventStartMillis = candidate().eventStartMillis + 60_000),
                candidate().copy(eventEndMillis = candidate().eventEndMillis + 60_000),
                candidate().copy(zoneId = "Asia/Almaty"),
            )
        for (changed in changes) {
            val session = WaymarkSession()
            val first = requireNotNull(session.observe(candidate(), now, elapsed))
            session.confirm(first.token, candidate(), now, elapsed)
            val current = requireNotNull(session.observe(changed, now, elapsed))
            assertFalse(current.confirmed)
            assertFalse(
                requireNotNull(session.confirm(first.token, changed, now, elapsed)).confirmed
            )
            assertEquals(0L, session.expiry(changed, now, elapsed, now + 1_200_000, now + 180_000))
        }
    }

    @Test
    fun revocationAndRestartRequireNewUserAction() {
        val session = WaymarkSession()
        val token = requireNotNull(session.observe(candidate(), now, elapsed)).token
        session.confirm(token, candidate(), now, elapsed)
        assertTrue(session.revoke())
        assertFalse(requireNotNull(session.observe(candidate(), now, elapsed)).confirmed)
        assertFalse(requireNotNull(session.confirm(token, candidate(), now, elapsed)).confirmed)
        assertFalse(requireNotNull(WaymarkSession().observe(candidate(), now, elapsed)).confirmed)
    }

    @Test
    fun stalePostTimeAndWallClockRollbackFailClosed() {
        val stale = candidate().copy(notificationPostedAtMillis = now - 180_000)
        assertNull(WaymarkSession().observe(stale, now, elapsed))
        val consent = requireNotNull(WaymarkConsent.confirm(candidate(), now, elapsed))
        assertFalse(consent.stillMatches(candidate(), now + 3_001, elapsed + 1))
        assertFalse(consent.stillMatches(candidate(), now - 1, elapsed + 1))
        assertFalse(consent.stillMatches(candidate(), now + 170_000, elapsed + 170_000))
        assertFalse(consent.stillMatches(null, now, elapsed))
    }

    @Test
    fun exactLocalMinuteAndConservativeArrivalRoundingAcrossMidnight() {
        val zone = ZoneId.of("UTC")
        val value =
            requireNotNull(
                waymarkLocalMinutes(
                    now,
                    candidate().arrivalMillis,
                    candidate().eventStartMillis,
                    now + 120_000,
                    zone,
                )
            )
        assertEquals(2, value.eventMinute) // tomorrow 00:02
        assertEquals(1439, value.arrivalMinute) // 23:58:15 -> 23:59
        val almaty =
            requireNotNull(
                waymarkLocalMinutes(
                    now,
                    candidate().arrivalMillis,
                    candidate().eventStartMillis,
                    now + 120_000,
                    ZoneId.of("Asia/Almaty"),
                )
            )
        assertEquals(302, almaty.eventMinute)
        assertEquals(299, almaty.arrivalMinute)
    }

    @Test
    fun lateWalkingEtaIsHonestAndMinuteAmbiguitiesAreRejected() {
        val zone = ZoneId.of("UTC")
        val late =
            requireNotNull(
                waymarkLocalMinutes(
                    now,
                    now + 15 * 60_000,
                    now + 12 * 60_000,
                    now + 60_000,
                    zone,
                )
            )
        assertEquals(5, late.arrivalMinute)
        assertEquals(2, late.eventMinute)
        assertNull(waymarkLocalMinutes(now, now + 2 * 60_000, now + 59_000, now + 10_000, zone))
        assertNull(waymarkLocalMinutes(now, now + 86_400_000, now + 500_000, now + 10_000, zone))
        assertNull(waymarkLocalMinutes(now, now + 500_000, now + 86_400_000, now + 10_000, zone))
        assertNull(waymarkLocalMinutes(now, now + 500_000, now + 1_000_000, now + 500_001, zone))
    }

    @Test
    fun dstTransitionCannotMasqueradeAsActualWalkingDuration() {
        val zone = ZoneId.of("America/New_York")
        val clock = Instant.parse("2026-11-01T05:55:00Z").toEpochMilli()
        assertNull(
            waymarkLocalMinutes(
                clock,
                clock + 15 * 60_000,
                clock + 45 * 60_000,
                clock + 60_000,
                zone,
            )
        )
    }

    @Test
    fun watchReceiptClockMustMatchPacketZoneAndMonotonicTime() {
        val zone = ZoneId.of("UTC")
        val capture = WaymarkReceiptClock.capture(now, now, elapsed, zone)
        assertTrue(capture.valid(now, now + 1_500, elapsed + 1_500, zone))
        assertFalse(capture.valid(now + 1, now + 1_500, elapsed + 1_500, zone))
        assertFalse(capture.valid(now, now + 1_500, elapsed + 1_500, ZoneId.of("Asia/Almaty")))
        assertFalse(capture.valid(now, now + 15_000, elapsed + 1_500, zone))
        assertFalse(capture.valid(now, now + 1_500, elapsed - 1, zone))
    }

    private fun wireObservation() =
        LiveSnapshot(
            sentAtMillis = now,
            navigationExpiresAtMillis = now + 180_000,
            arrivalMillis = candidate().arrivalMillis,
            calendarExpiresAtMillis = now + 1_200_000,
            eventStartMillis = candidate().eventStartMillis,
            windowExpiresAtMillis = now + 1_200_000,
            windowStartMillis = candidate().eventStartMillis,
            windowEndMillis = candidate().eventEndMillis,
            waymarkExpiresAtMillis = now + 170_000,
            waymarkEventEndMillis = candidate().eventEndMillis,
        )

    @Test
    fun negotiatedRouteWirePreservesLegacySizesAndPaths() {
        val route = wireObservation()
        val bytes = LiveWire.encodeWaymark(route)
        assertEquals(96, bytes.size)
        assertTrue(LiveWire.matchesPath(LiveWire.WAYMARK_PATH, bytes))
        assertFalse(LiveWire.matchesPath(LiveWire.WINDOW_PATH, bytes))
        assertFalse(LiveWire.matchesPath(LiveWire.PATH, bytes))
        assertEquals(route, LiveWire.decode(bytes, now))
        assertTrue(runCatching { LiveWire.encodeV2(route) }.isFailure)
        val v2 = route.copy(waymarkExpiresAtMillis = 0, waymarkEventEndMillis = 0)
        val oldV2 = LiveWire.encodeV2(v2)
        assertEquals(80, oldV2.size)
        assertTrue(LiveWire.matchesPath(LiveWire.WINDOW_PATH, oldV2))
        assertEquals(v2, LiveWire.decode(oldV2, now))
        val v1 = v2.copy(windowExpiresAtMillis = 0, windowStartMillis = 0, windowEndMillis = 0)
        val oldV1 = LiveWire.encode(v1)
        assertEquals(56, oldV1.size)
        assertEquals(v1, LiveWire.decode(oldV1, now))
        assertArrayEquals(oldV2.copyOfRange(4, 80), bytes.copyOfRange(4, 80))
        assertArrayEquals(oldV1.copyOfRange(4, 56), bytes.copyOfRange(4, 56))
        assertNull(LiveWire.decode(bytes.copyOf(80), now))
        assertNull(LiveWire.decode(bytes.copyOf(120), now))
    }

    @Test
    fun routeFieldsRequireBothExactTimeSourcesAndCannotProlongLease() {
        val route = wireObservation()
        assertFalse(LiveWire.structurallyValid(route.copy(waymarkEventEndMillis = 0)))
        assertFalse(LiveWire.structurallyValid(route.copy(waymarkExpiresAtMillis = 0)))
        assertFalse(LiveWire.structurallyValid(route.copy(waymarkExpiresAtMillis = now + 180_001)))
        assertFalse(
            LiveWire.structurallyValid(route.copy(navigationExpiresAtMillis = 0, arrivalMillis = 0))
        )
        assertFalse(
            LiveWire.structurallyValid(
                route.copy(calendarExpiresAtMillis = 0, eventStartMillis = 0)
            )
        )
        assertFalse(
            LiveWire.structurallyValid(route.copy(waymarkEventEndMillis = route.eventStartMillis))
        )
        assertFalse(
            LiveWire.structurallyValid(
                route.copy(waymarkExpiresAtMillis = route.eventStartMillis + 1)
            )
        )
        val packet = LiveWire.encodeWaymark(route)
        assertEquals(
            LivePacketDecision.APPLY,
            decideLivePacket(true, "phone-a", "phone-a", 0, null, packet, now),
        )
        assertEquals(
            LivePacketDecision.REJECT,
            decideLivePacket(true, "phone-b", "phone-a", 0, null, packet, now),
        )
        assertEquals(
            LivePacketDecision.UNCHANGED,
            decideLivePacket(true, "phone-a", "phone-a", now, packet, packet, now),
        )
        assertEquals(
            LivePacketDecision.REJECT,
            decideLivePacket(true, "phone-a", "phone-a", now + 1, null, packet, now),
        )
    }

    @Test
    fun nextEventMustBeUnambiguousWithoutCalendarIdentifiers() {
        val event = TimedEvent(candidate().eventStartMillis, candidate().eventEndMillis)
        val later = TimedEvent(event.startMillis + 60_000, event.endMillis + 60_000)
        val active = TimedEvent(now - 60_000, now + 60_000)
        assertEquals(event, selectCalendarEvents(now, sequenceOf(later, event, active)).uniqueNext)
        assertEquals(active, selectCalendarEvents(now, sequenceOf(later, event, active)).window)
        assertNull(selectCalendarEvents(now, sequenceOf(event, event)).uniqueNext)
        assertNull(
            selectCalendarEvents(
                    now,
                    sequenceOf(event, event.copy(endMillis = event.endMillis + 1000)),
                )
                .uniqueNext
        )
        assertNull(
            selectCalendarEvents(now, sequenceOf(event.copy(endMillis = event.startMillis), later))
                .uniqueNext
        )
        assertNull(selectCalendarEvents(now, sequenceOf(event, later), limit = 1).uniqueNext)
    }
}
