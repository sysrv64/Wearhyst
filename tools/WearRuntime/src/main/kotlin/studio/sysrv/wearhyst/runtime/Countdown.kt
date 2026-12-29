// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst.runtime

import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** A bounded, immutable, non-repeating event. Saved as absolute instants, not local wall-clock text. */
class Countdown private constructor(val start: Instant, val end: Instant) {
    val durationSeconds: Long get() = Duration.between(start, end).seconds
    fun remainingSeconds(now: Instant): Long =
        Duration.between(now, end).seconds.coerceIn(0L, durationSeconds)
    fun remainingPercent(now: Instant): Float =
        (100.0 * remainingSeconds(now) / durationSeconds).toFloat()

    /** Versioned storage encoding; no executable or free-form expressions, no external data. */
    fun encode(): String = "1:${start.epochSecond}:${end.epochSecond}"

    companion object {
        const val MAX_DURATION_SECONDS = 30L * 24 * 60 * 60
        // Bounds prevent invalid/corrupt values and long-to-int overflow in time expressions.
        private val earliest = Instant.parse("2000-01-01T00:00:00Z")
        private val latest = Instant.parse("2100-01-01T00:00:00Z")

        fun create(start: Instant, end: Instant): Countdown? {
            val s = Instant.ofEpochSecond(start.epochSecond)
            val e = Instant.ofEpochSecond(end.epochSecond)
            if (s < earliest || e > latest) return null
            if (Duration.between(s, e).seconds !in 60L..MAX_DURATION_SECONDS) return null
            return Countdown(s, e)
        }

        /** Reject nonexistent and ambiguous local times rather than silently moving the event. */
        fun resolveLocal(local: LocalDateTime, zone: ZoneId): Instant? {
            val offsets = zone.rules.getValidOffsets(local)
            return offsets.singleOrNull()?.let(local::toInstant)
        }

        fun decode(value: String?): Countdown? {
            if (value == null || value.length > 64) return null
            val fields = value.split(':')
            if (fields.size != 3 || fields[0] != "1") return null
            val start = fields[1].toLongOrNull() ?: return null
            val end = fields[2].toLongOrNull() ?: return null
            if (start !in earliest.epochSecond..latest.epochSecond ||
                end !in earliest.epochSecond..latest.epochSecond) return null
            return create(Instant.ofEpochSecond(start), Instant.ofEpochSecond(end))
        }
    }
}
