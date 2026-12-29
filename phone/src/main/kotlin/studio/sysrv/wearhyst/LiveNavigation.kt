// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

internal data class NavigationReading(
    val startedAt: Long,
    val arrival: Long,
    val progress: Int,
)

/** No notification text, addresses, or route identifiers are accepted here. */
internal fun structuredNavigation(
    now: Long,
    firstSeen: Long,
    progress: Int,
    maximum: Int,
    indeterminate: Boolean,
    countdown: Boolean,
    countdownEndsAt: Long,
): NavigationReading? {
    val fraction = if (!indeterminate && maximum > 0 && progress in 0..maximum) {
        (progress.toLong() * 1000 / maximum).toInt()
    } else -1
    val arrival = countdownEndsAt.takeIf {
        countdown && it > now && it - now <= 86_400_000L
    } ?: 0L
    if (fraction == -1 && arrival == 0L) return null
    return NavigationReading(firstSeen.coerceIn(now - 86_400_000L, now), arrival, fraction)
}

/**
 * Conservative fallback for a known Google Maps summary format in English.
 * It must contain duration, numeric distance and an explicit ETA whose local
 * clock agrees with the duration at posting time. Other locales/formats are
 * deliberately unsupported rather than inferred from street names.
 */
internal fun mapsSummaryEta(
    summary: CharSequence?,
    now: Long,
    postedAt: Long,
    zone: java.time.ZoneId,
): Long? {
    if (summary == null || summary.length > 100 || postedAt > now ||
        now - postedAt > 180_000L) return null
    val match = Regex(
        """^(?:(\d{1,2}) hr(?:s)?(?:\s+(\d{1,2}) min)?|(\d{1,4}) min)\s*[·•]\s*\d{1,4}(?:\.\d{1,3})?\s*(?:km|mi|m|ft)\s*[·•]\s*ETA\s+(\d{1,2}):(\d{2})(?:\s*([AP]M))?$""",
        RegexOption.IGNORE_CASE,
    ).matchEntire(summary.toString().trim()) ?: return null
    val hours = match.groupValues[1].toIntOrNull() ?: 0
    val extraMinutes = match.groupValues[2].toIntOrNull() ?: 0
    if (extraMinutes > 59) return null
    val durationMinutes = match.groupValues[3].toIntOrNull() ?: (hours * 60 + extraMinutes)
    if (durationMinutes !in 1..1440) return null
    val rawHour = match.groupValues[4].toIntOrNull() ?: return null
    val minute = match.groupValues[5].toIntOrNull() ?: return null
    val meridiem = match.groupValues[6].uppercase(java.util.Locale.ROOT)
    if (minute !in 0..59) return null
    val hour = if (meridiem.isEmpty()) {
        rawHour.takeIf { it in 0..23 } ?: return null
    } else {
        if (rawHour !in 1..12) return null
        rawHour % 12 + if (meridiem == "PM") 12 else 0
    }
    val expected = postedAt + durationMinutes * 60_000L
    val expectedTime = java.time.Instant.ofEpochMilli(expected).atZone(zone)
    val expectedMinute = expectedTime.hour * 60 + expectedTime.minute
    val diff = kotlin.math.abs(hour * 60 + minute - expectedMinute)
    if (minOf(diff, 1440 - diff) > 2 || expected <= now) return null
    return expected
}
