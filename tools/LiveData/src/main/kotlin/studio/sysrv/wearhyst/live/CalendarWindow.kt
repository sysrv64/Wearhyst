// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst.live

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Only absolute numeric event boundaries. No calendar IDs or descriptive metadata. */
data class TimedEvent(val startMillis: Long, val endMillis: Long) {
    fun validWindow(now: Long): Boolean =
        now in LiveWire.HORIZON_MILLIS..(Long.MAX_VALUE - 2 * LiveWire.HORIZON_MILLIS) &&
            startMillis in (now - LiveWire.HORIZON_MILLIS)..(now + LiveWire.HORIZON_MILLIS) &&
            endMillis in (now + 1)..(now + 2 * LiveWire.HORIZON_MILLIS) &&
            endMillis > startMillis &&
            endMillis - startMillis <= LiveWire.HORIZON_MILLIS
}

data class CalendarSelection(
    val nextStartMillis: Long = 0L,
    val window: TimedEvent? = null,
    /** Null for tied or incomplete next-event boundaries: no identity is inferred. */
    val uniqueNext: TimedEvent? = null,
)

/**
 * Select the next future start independently for legacy deadline consumers. The window prefers an
 * in-progress event (earliest ending when overlapping) and otherwise the next bounded timed event.
 * Reject truncated queries rather than asserting an incomplete observation is the next event.
 */
fun selectCalendarEvents(
    now: Long,
    events: Sequence<TimedEvent>,
    limit: Int = 512,
): CalendarSelection {
    require(limit in 1..512)
    if (now <= 0 || now > Long.MAX_VALUE - 2 * LiveWire.HORIZON_MILLIS) return CalendarSelection()
    var nextStart = 0L
    var uniqueNext: TimedEvent? = null
    var active: TimedEvent? = null
    var next: TimedEvent? = null
    for ((index, event) in events.withIndex()) {
        if (index >= limit) return CalendarSelection()
        if (
            event.startMillis in (now + 1)..(now + LiveWire.HORIZON_MILLIS) &&
                event.endMillis >= event.startMillis
        ) {
            if (nextStart == 0L || event.startMillis < nextStart) {
                nextStart = event.startMillis
                uniqueNext = event.takeIf { it.validWindow(now) }
            } else if (event.startMillis == nextStart) {
                // Even identical time ranges may belong to independent events.
                // Without reading identifiers the user cannot confirm either one.
                uniqueNext = null
            }
        }
        if (!event.validWindow(now)) continue
        if (event.startMillis <= now) {
            val old = active
            if (
                old == null ||
                    event.endMillis < old.endMillis ||
                    (event.endMillis == old.endMillis && event.startMillis < old.startMillis)
            )
                active = event
        } else {
            val old = next
            if (
                old == null ||
                    event.startMillis < old.startMillis ||
                    (event.startMillis == old.startMillis && event.endMillis < old.endMillis)
            )
                next = event
        }
    }
    return CalendarSelection(nextStart, active ?: next, uniqueNext)
}

enum class CalendarPhase {
    START,
    END,
}

data class CalendarWindowReading(
    val phase: CalendarPhase,
    val targetMillis: Long,
    val validFromMillis: Long,
    val validUntilMillis: Long,
) {
    fun watchLocalClock(zone: ZoneId): String =
        DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
            .withZone(zone)
            .format(Instant.ofEpochMilli(targetMillis))

    val maxSeconds: Float
        get() = LiveWire.HORIZON_MILLIS / 1000f

    fun remainingSeconds(now: Long): Float =
        (targetMillis - now.coerceIn(targetMillis - LiveWire.HORIZON_MILLIS, targetMillis)) / 1000f
}

/** One current START/END phase and, where the lease permits, the subsequent END phase. */
fun LiveSnapshot.calendarTimeline(now: Long): List<CalendarWindowReading> {
    if (
        !LiveWire.structurallyValid(this) ||
            now < sentAtMillis - LiveWire.CLOCK_SKEW_MILLIS ||
            windowExpiresAtMillis <= now ||
            !TimedEvent(windowStartMillis, windowEndMillis).validWindow(now)
    )
        return emptyList()
    val end = minOf(windowExpiresAtMillis, windowEndMillis)
    return buildList {
        if (now < windowStartMillis) {
            val startExpiry = minOf(windowStartMillis, windowExpiresAtMillis)
            if (now < startExpiry)
                add(
                    CalendarWindowReading(
                        CalendarPhase.START,
                        windowStartMillis,
                        now,
                        startExpiry,
                    )
                )
        }
        val from = maxOf(now, windowStartMillis)
        if (from < end) add(CalendarWindowReading(CalendarPhase.END, windowEndMillis, from, end))
    }
}

/**
 * A window lease requires a coherent monotonic/wall pair and the same known boot count. Wall-clock
 * changes cannot prolong it; reboot fails closed.
 */
fun calendarLeaseRemaining(
    receivedWallMillis: Long,
    receivedElapsedMillis: Long,
    receivedBoot: Int,
    now: Long,
    elapsed: Long,
    boot: Int,
): Long {
    if (
        receivedWallMillis <= 0 ||
            receivedElapsedMillis < 0 ||
            receivedBoot < 0 ||
            receivedBoot != boot ||
            elapsed < receivedElapsedMillis ||
            now < receivedWallMillis
    )
        return 0L
    val spent = elapsed - receivedElapsedMillis
    val wallSpent = now - receivedWallMillis
    if (
        spent >= LiveWire.CALENDAR_TTL_MILLIS ||
            wallSpent >= LiveWire.CALENDAR_TTL_MILLIS ||
            kotlin.math.abs(wallSpent - spent) > LiveWire.CLOCK_SKEW_MILLIS
    )
        return 0L
    return LiveWire.CALENDAR_TTL_MILLIS - maxOf(spent, wallSpent)
}
