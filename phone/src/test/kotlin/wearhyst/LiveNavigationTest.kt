// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class LiveNavigationTest {
    private val now = Instant.parse("2026-04-04T23:45:00Z").toEpochMilli()

    @Test fun determinateProgressUsesPermilleWithoutOverflow() {
        val r = structuredNavigation(now, now, Int.MAX_VALUE / 2, Int.MAX_VALUE, false, false, 0)
        assertEquals(499, r?.progress)
        assertEquals(0L, r?.arrival)
    }

    @Test fun rejectsAbsentIndeterminateOrImpossibleProgress() {
        assertNull(structuredNavigation(now, now, 100, 99, false, false, 0))
        assertNull(structuredNavigation(now, now, 1, 100, true, false, 0))
        assertNull(structuredNavigation(now, now, -1, 0, false, false, 0))
    }

    @Test fun etaMustBeAnExplicitFutureCountdown() {
        assertNull(structuredNavigation(now, now, -1, 0, false, false, now + 60_000))
        assertNull(structuredNavigation(now, now, -1, 0, false, true, now))
        assertNull(structuredNavigation(now, now, -1, 0, false, true, now + 86_400_001))
        val r = structuredNavigation(now, now - 5000, -1, 0, false, true, now + 60_000)
        assertEquals(-1, r?.progress)
        assertEquals(now - 5000, r?.startedAt)
        assertEquals(now + 60_000, r?.arrival)
    }

    @Test fun etaSummaryCrossesMidnightAndRequiresClockAgreement() {
        val zone = ZoneId.of("UTC")
        val good = "20 min · 3.8 km · ETA 00:05"
        assertEquals(now + 1_200_000, mapsSummaryEta(good, now, now, zone))
        assertEquals(now + 1_200_000, mapsSummaryEta("20 min • 3.8 mi • ETA 12:05 AM", now, now, zone))
        assertNull(mapsSummaryEta("20 min · 3.8 km · ETA 08:05", now, now, zone))
        assertNull(mapsSummaryEta(good, now + 180_001, now, zone))
        assertNull(mapsSummaryEta("123 Home street · ETA 00:05", now, now, zone))
        assertNull(mapsSummaryEta(good + " at home", now, now, zone))
        assertNull(mapsSummaryEta("x".repeat(1000), now, now, zone))
    }
}
