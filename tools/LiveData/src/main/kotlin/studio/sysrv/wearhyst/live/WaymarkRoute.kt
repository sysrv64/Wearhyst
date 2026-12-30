// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst.live

import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs

private const val MAX_WALL_DRIFT_MILLIS = 1_000L

/** Ephemeral phone-local identity. It is never serialized or logged. */
data class WaymarkIdentity(
    val target: String,
    val navigator: String,
    private val notificationKey: String,
    val notificationPostedAtMillis: Long,
    val arrivalMillis: Long,
    val eventStartMillis: Long,
    val eventEndMillis: Long,
    val zoneId: String,
) {
    fun eligible(now: Long): Boolean =
        target.isNotBlank() &&
            navigator.isNotBlank() &&
            notificationKey.isNotBlank() &&
            now > LiveWire.HORIZON_MILLIS &&
            now < Long.MAX_VALUE - 2 * LiveWire.HORIZON_MILLIS &&
            notificationPostedAtMillis in (now - LiveWire.NAV_TTL_MILLIS + 1)..now &&
            arrivalMillis in (now + 1)..(now + LiveWire.HORIZON_MILLIS) &&
            eventStartMillis in (now + 1)..(now + LiveWire.HORIZON_MILLIS) &&
            eventEndMillis > eventStartMillis &&
            eventEndMillis - eventStartMillis <= LiveWire.HORIZON_MILLIS &&
            eventEndMillis <= now + 2 * LiveWire.HORIZON_MILLIS &&
            runCatching { ZoneId.of(zoneId) }.isSuccess

    override fun toString(): String = "WaymarkIdentity(redacted)"
}

/**
 * An exact route+next-event association attested by the user; no inference from coincident
 * ETA/event values, no ability to restore from preferences.
 */
class WaymarkConsent
private constructor(
    private val identity: WaymarkIdentity,
    private val confirmedWallMillis: Long,
    private val confirmedElapsedMillis: Long,
) {
    companion object {
        fun confirm(candidate: WaymarkIdentity, now: Long, elapsed: Long): WaymarkConsent? =
            if (elapsed >= 0 && candidate.eligible(now)) WaymarkConsent(candidate, now, elapsed)
            else null
    }

    fun stillMatches(candidate: WaymarkIdentity?, now: Long, elapsed: Long): Boolean =
        candidate != null &&
            identity == candidate &&
            identity.eligible(now) &&
            elapsed >= confirmedElapsedMillis &&
            now >= confirmedWallMillis &&
            elapsed - confirmedElapsedMillis < LiveWire.NAV_TTL_MILLIS &&
            abs((now - confirmedWallMillis) - (elapsed - confirmedElapsedMillis)) <=
                MAX_WALL_DRIFT_MILLIS

    fun expiry(
        candidate: WaymarkIdentity?,
        now: Long,
        elapsed: Long,
        calendarLease: Long,
        navigationLease: Long,
    ): Long {
        if (!stillMatches(candidate, now, elapsed)) return 0L
        return minOf(
                calendarLease,
                navigationLease,
                identity.arrivalMillis,
                identity.eventStartMillis,
                identity.notificationPostedAtMillis + LiveWire.NAV_TTL_MILLIS,
                confirmedWallMillis + LiveWire.NAV_TTL_MILLIS,
            )
            .takeIf { it > now } ?: 0L
    }

    override fun toString(): String = "WaymarkConsent(redacted)"
}

/**
 * A watch captures these facts when applying the packet, never from the phone's locale or presumed
 * zone. Losing the in-memory receipt fails closed.
 */
data class WaymarkReceiptClock(
    val sentAtMillis: Long,
    val wallMillis: Long,
    val elapsedMillis: Long,
    val zoneId: String,
    val offsetSeconds: Int,
) {
    fun valid(sentAt: Long, now: Long, elapsed: Long, zone: ZoneId): Boolean {
        if (
            sentAt != sentAtMillis ||
                wallMillis <= 0 ||
                elapsedMillis < 0 ||
                now < wallMillis ||
                elapsed < elapsedMillis ||
                elapsed - elapsedMillis >= LiveWire.NAV_TTL_MILLIS ||
                now - wallMillis >= LiveWire.NAV_TTL_MILLIS ||
                zone.id != zoneId ||
                abs((now - wallMillis) - (elapsed - elapsedMillis)) > MAX_WALL_DRIFT_MILLIS
        )
            return false
        return zone.rules.getOffset(Instant.ofEpochMilli(now)).totalSeconds == offsetSeconds
    }

    companion object {
        fun capture(sentAt: Long, now: Long, elapsed: Long, zone: ZoneId): WaymarkReceiptClock =
            WaymarkReceiptClock(
                sentAt,
                now,
                elapsed,
                zone.id,
                zone.rules.getOffset(Instant.ofEpochMilli(now)).totalSeconds,
            )
    }
}

data class WaymarkMinuteReading(
    val eventMinute: Int,
    val arrivalMinute: Int,
    val expiresAtMillis: Long,
)

/**
 * Waymark's declared wire-to-complication bridge is WM2 with min=0, max=1439. Event local minute is
 * floored, arrival local minute is rounded UP (conservative). Modulo 1440 is safe only if BOTH
 * local-minute distances are in 1..1439 and no offset transition occurs before either timestamp. Do
 * not guess across DST, repeated local times, or an exactly-next-day same-minute ambiguity.
 */
fun waymarkLocalMinutes(
    now: Long,
    arrival: Long,
    eventStart: Long,
    expiry: Long,
    zone: ZoneId,
): WaymarkMinuteReading? {
    if (
        now <= 0 ||
            now > Long.MAX_VALUE - 2 * LiveWire.HORIZON_MILLIS ||
            arrival !in (now + 1)..(now + LiveWire.HORIZON_MILLIS) ||
            eventStart !in (now + 1)..(now + LiveWire.HORIZON_MILLIS) ||
            expiry !in (now + 1)..minOf(arrival, eventStart)
    )
        return null
    val current = Instant.ofEpochMilli(now)
    val event = Instant.ofEpochMilli(eventStart)
    val arrivalCeil = Instant.ofEpochMilli(((arrival + 59_999L) / 60_000L) * 60_000L)
    val transition = zone.rules.nextTransition(current.minusNanos(1))
    if (transition != null && transition.instant <= maxOf(event, arrivalCeil)) return null
    val currentLocal = current.atZone(zone).toLocalDateTime().truncatedTo(ChronoUnit.MINUTES)
    val eventLocal = event.atZone(zone).toLocalDateTime().truncatedTo(ChronoUnit.MINUTES)
    val arrivalLocal = arrivalCeil.atZone(zone).toLocalDateTime().truncatedTo(ChronoUnit.MINUTES)
    if (
        ChronoUnit.MINUTES.between(currentLocal, eventLocal) !in 1L..1439L ||
            ChronoUnit.MINUTES.between(currentLocal, arrivalLocal) !in 1L..1439L
    )
        return null
    return WaymarkMinuteReading(
        eventLocal.hour * 60 + eventLocal.minute,
        arrivalLocal.hour * 60 + arrivalLocal.minute,
        expiry,
    )
}

/**
 * Only numeric values shown by the confirmation UI. The random-looking token is a process-local
 * generation, never a remote credential or stored setting.
 */
data class WaymarkPrompt(
    val token: Long,
    val eventStartMillis: Long,
    val eventEndMillis: Long,
    val arrivalMillis: Long,
    val confirmed: Boolean,
)

/**
 * Small synchronized state machine; callers may invalidate asynchronously while a Data Layer
 * transmission is in flight. No persistent state.
 */
class WaymarkSession {
    private var observed: WaymarkIdentity? = null
    private var consent: WaymarkConsent? = null
    private var generation = 0L

    @Synchronized
    fun observe(candidate: WaymarkIdentity?, now: Long, elapsed: Long): WaymarkPrompt? {
        val current = candidate?.takeIf { it.eligible(now) }
        if (observed != current || consent?.stillMatches(current, now, elapsed) == false) {
            generation++
            consent = null
        }
        observed = current
        return current?.let {
            WaymarkPrompt(
                generation,
                it.eventStartMillis,
                it.eventEndMillis,
                it.arrivalMillis,
                consent != null,
            )
        }
    }

    /** Must receive a newly sampled identity, not a stale UI/notification cache. */
    @Synchronized
    fun confirm(
        token: Long,
        candidate: WaymarkIdentity?,
        now: Long,
        elapsed: Long,
    ): WaymarkPrompt? {
        if (token != generation || candidate == null || candidate != observed)
            return observe(candidate, now, elapsed)
        consent = WaymarkConsent.confirm(candidate, now, elapsed)
        return observe(candidate, now, elapsed)
    }

    @Synchronized
    fun revoke(): Boolean {
        val hadConsent = consent != null
        consent = null
        observed = null
        generation++
        return hadConsent
    }

    @Synchronized
    fun expiry(
        candidate: WaymarkIdentity?,
        now: Long,
        elapsed: Long,
        calendarLease: Long,
        navigationLease: Long,
    ): Long = consent?.expiry(candidate, now, elapsed, calendarLease, navigationLease) ?: 0L
}
