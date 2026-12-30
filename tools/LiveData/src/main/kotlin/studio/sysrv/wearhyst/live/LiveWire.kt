// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst.live

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Only bounded numerical observations are exchanged. No addresses, event titles, route coordinates,
 * notification text, account identifiers or executable data. Zero is the explicit absent value for
 * optional instants; -1 means no reported journey progress. A snapshot replaces the preceding one
 * atomically.
 */
data class LiveSnapshot(
    val sentAtMillis: Long,
    val navigationExpiresAtMillis: Long = 0,
    val journeyStartedAtMillis: Long = 0,
    val arrivalMillis: Long = 0,
    val progressPermille: Int = -1,
    val calendarExpiresAtMillis: Long = 0,
    val eventStartMillis: Long = 0,
    val windowExpiresAtMillis: Long = 0,
    val windowStartMillis: Long = 0,
    val windowEndMillis: Long = 0,
    val waymarkExpiresAtMillis: Long = 0,
    val waymarkEventEndMillis: Long = 0,
) {
    val empty: Boolean
        get() =
            navigationExpiresAtMillis == 0L &&
                calendarExpiresAtMillis == 0L &&
                windowExpiresAtMillis == 0L &&
                waymarkExpiresAtMillis == 0L

    fun navigationFresh(now: Long): Boolean =
        navigationExpiresAtMillis > now && (progressPermille >= 0 || arrivalMillis > now)

    fun calendarFresh(now: Long): Boolean = calendarExpiresAtMillis > now && eventStartMillis > now
}

/** Fixed-size, versioned, local Data Layer RPC. No general deserialization. */
object LiveWire {
    const val PATH = "/wearhyst/live-v1"
    const val CAPABILITY = "phone-live-v1"
    const val WINDOW_PATH = "/wearhyst/live-v2"
    const val WINDOW_CAPABILITY = "calendar-window-v2"
    const val WAYMARK_PATH = "/wearhyst/live-v2/waymark"
    const val WAYMARK_CAPABILITY = "waymark-route-v2"
    const val WAYMARK_COMPONENT =
        "studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.WaymarkRouteDataSource"
    const val WINDOW_COMPONENT =
        "studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.CalendarWindowDataSource"
    const val JOURNEY_COMPONENT =
        "studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.JourneyDataSource"
    const val DEADLINE_COMPONENT =
        "studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.DeadlineDataSource"
    const val NAV_TTL_MILLIS = 180_000L
    const val CALENDAR_TTL_MILLIS = 1_200_000L
    const val HORIZON_MILLIS = 86_400_000L
    const val CLOCK_SKEW_MILLIS = 30_000L
    const val SIZE = 56
    const val WINDOW_SIZE = 80
    const val WAYMARK_SIZE = 96
    const val MAX_ENCODED_SIZE = ((WAYMARK_SIZE + 2) / 3) * 4
    val ACK: ByteArray
        get() = byteArrayOf(1)

    private const val MAGIC = 0x574C5631 // WLV1
    private const val WINDOW_MAGIC = 0x574C5632 // WLV2
    private const val WAYMARK_MAGIC = 0x574C5232 // WLR2
    private const val EARLIEST = 946_684_800_000L
    private const val LATEST = 4_102_444_800_000L

    fun structurallyValid(s: LiveSnapshot): Boolean {
        val sent = s.sentAtMillis
        if (sent !in EARLIEST..LATEST) return false
        if (s.progressPermille !in -1..1000) return false
        val nav = s.navigationExpiresAtMillis
        if (nav == 0L) {
            if (s.journeyStartedAtMillis != 0L || s.arrivalMillis != 0L || s.progressPermille != -1)
                return false
        } else {
            if (nav !in (sent + 1)..(sent + NAV_TTL_MILLIS)) return false
            if (
                s.journeyStartedAtMillis != 0L &&
                    s.journeyStartedAtMillis !in (sent - HORIZON_MILLIS)..sent
            )
                return false
            if (s.arrivalMillis != 0L && s.arrivalMillis !in (sent + 1)..(sent + HORIZON_MILLIS))
                return false
            if (s.progressPermille < 0 && s.arrivalMillis == 0L) return false
        }
        val eventExpiry = s.calendarExpiresAtMillis
        if (eventExpiry == 0L) {
            if (s.eventStartMillis != 0L) return false
        } else {
            if (eventExpiry !in (sent + 1)..(sent + CALENDAR_TTL_MILLIS)) return false
            if (s.eventStartMillis !in (sent + 1)..(sent + HORIZON_MILLIS)) return false
        }
        val windowExpiry = s.windowExpiresAtMillis
        if (windowExpiry == 0L) {
            if (s.windowStartMillis != 0L || s.windowEndMillis != 0L) return false
        } else {
            if (windowExpiry !in (sent + 1)..(sent + CALENDAR_TTL_MILLIS)) return false
            if (!TimedEvent(s.windowStartMillis, s.windowEndMillis).validWindow(sent)) return false
        }
        // An optional route association only accompanies already-valid ETA and
        // future calendar fields. It may not extend either underlying lease.
        if (s.waymarkExpiresAtMillis == 0L) {
            if (s.waymarkEventEndMillis != 0L) return false
        } else {
            if (
                s.arrivalMillis <= sent ||
                    s.eventStartMillis <= sent ||
                    !TimedEvent(s.eventStartMillis, s.waymarkEventEndMillis).validWindow(sent)
            )
                return false
            val limit = minOf(nav, eventExpiry, s.arrivalMillis, s.eventStartMillis)
            if (s.waymarkExpiresAtMillis !in (sent + 1)..limit) return false
        }
        return true
    }

    // Preserve the exact 56-byte v1 encoding for old peers. V2 is sent only
    // after the selected companion advertises the dedicated capability.
    fun encode(snapshot: LiveSnapshot): ByteArray {
        require(
            snapshot.windowExpiresAtMillis == 0L &&
                snapshot.windowStartMillis == 0L &&
                snapshot.windowEndMillis == 0L
        ) {
            "Window requires v2"
        }
        return encodePacket(snapshot, SIZE)
    }

    fun encodeV2(snapshot: LiveSnapshot): ByteArray = encodePacket(snapshot, WINDOW_SIZE)

    fun encodeWaymark(snapshot: LiveSnapshot): ByteArray = encodePacket(snapshot, WAYMARK_SIZE)

    private fun encodePacket(snapshot: LiveSnapshot, size: Int): ByteArray {
        require(structurallyValid(snapshot)) { "Invalid live snapshot" }
        require(
            size == WAYMARK_SIZE ||
                (snapshot.waymarkExpiresAtMillis == 0L && snapshot.waymarkEventEndMillis == 0L)
        ) {
            "Route association requires negotiated Waymark path"
        }
        val magic =
            when (size) {
                SIZE -> MAGIC
                WINDOW_SIZE -> WINDOW_MAGIC
                WAYMARK_SIZE -> WAYMARK_MAGIC
                else -> error("Unknown wire size")
            }
        val b =
            ByteBuffer.allocate(size)
                .order(ByteOrder.BIG_ENDIAN)
                .putInt(magic)
                .putLong(snapshot.sentAtMillis)
                .putLong(snapshot.navigationExpiresAtMillis)
                .putLong(snapshot.journeyStartedAtMillis)
                .putLong(snapshot.arrivalMillis)
                .putInt(snapshot.progressPermille)
                .putLong(snapshot.calendarExpiresAtMillis)
                .putLong(snapshot.eventStartMillis)
        if (size != SIZE)
            b.putLong(snapshot.windowExpiresAtMillis)
                .putLong(snapshot.windowStartMillis)
                .putLong(snapshot.windowEndMillis)
        if (size == WAYMARK_SIZE)
            b.putLong(snapshot.waymarkExpiresAtMillis).putLong(snapshot.waymarkEventEndMillis)
        return b.array()
    }

    fun matchesPath(path: String, bytes: ByteArray): Boolean =
        when (path) {
            PATH -> bytes.size == SIZE && ByteBuffer.wrap(bytes).int == MAGIC
            WINDOW_PATH -> bytes.size == WINDOW_SIZE && ByteBuffer.wrap(bytes).int == WINDOW_MAGIC
            WAYMARK_PATH ->
                bytes.size == WAYMARK_SIZE && ByteBuffer.wrap(bytes).int == WAYMARK_MAGIC
            else -> false
        }

    /** Reject malformed, future or replay-window-expired packets before storing them. */
    fun decode(bytes: ByteArray, nowMillis: Long): LiveSnapshot? {
        if (bytes.size !in setOf(SIZE, WINDOW_SIZE, WAYMARK_SIZE) || nowMillis !in EARLIEST..LATEST)
            return null
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val magic =
            when (bytes.size) {
                SIZE -> MAGIC
                WINDOW_SIZE -> WINDOW_MAGIC
                WAYMARK_SIZE -> WAYMARK_MAGIC
                else -> return null
            }
        if (b.int != magic) return null
        val window = bytes.size != SIZE
        val base = LiveSnapshot(b.long, b.long, b.long, b.long, b.int, b.long, b.long)
        val v2 =
            if (window)
                base.copy(
                    windowExpiresAtMillis = b.long,
                    windowStartMillis = b.long,
                    windowEndMillis = b.long,
                )
            else base
        val s =
            if (bytes.size == WAYMARK_SIZE)
                v2.copy(waymarkExpiresAtMillis = b.long, waymarkEventEndMillis = b.long)
            else v2
        if (!structurallyValid(s)) return null
        if (
            s.sentAtMillis !in
                (nowMillis - CALENDAR_TTL_MILLIS - CLOCK_SKEW_MILLIS)..(nowMillis +
                        CLOCK_SKEW_MILLIS)
        )
            return null
        return s
    }
}

/** Deterministic clock-independent model used by provider and unit tests. */
enum class LiveKind {
    ROUTE,
    TIME,
    ETA,
    EVENT,
}

data class JourneyReading(
    val kind: LiveKind,
    val progress: Float?,
    val startMillis: Long,
    val arrivalMillis: Long?,
    val expiresAtMillis: Long,
)

data class DeadlineReading(val kind: LiveKind, val endMillis: Long, val expiresAtMillis: Long)

fun LiveSnapshot.journey(now: Long): JourneyReading? {
    if (!navigationFresh(now)) return null
    val arrival = arrivalMillis.takeIf { it > now }
    if (progressPermille >= 0)
        return JourneyReading(
            LiveKind.ROUTE,
            progressPermille / 10f,
            0L,
            arrival,
            navigationExpiresAtMillis,
        )
    if (journeyStartedAtMillis <= 0 || arrival == null || arrival <= journeyStartedAtMillis)
        return null
    // This represents elapsed estimated journey time, never geographical progress.
    return JourneyReading(
        LiveKind.TIME,
        null,
        journeyStartedAtMillis,
        arrival,
        minOf(navigationExpiresAtMillis, arrival),
    )
}

fun LiveSnapshot.deadline(now: Long): DeadlineReading? {
    if (navigationFresh(now) && arrivalMillis > now)
        return DeadlineReading(
            LiveKind.ETA,
            arrivalMillis,
            minOf(navigationExpiresAtMillis, arrivalMillis),
        )
    if (calendarFresh(now))
        return DeadlineReading(
            LiveKind.EVENT,
            eventStartMillis,
            minOf(calendarExpiresAtMillis, eventStartMillis),
        )
    return null
}

/** Pure, single-node inbox policy. The watch persists a decision before ACK. */
enum class LivePacketDecision {
    APPLY,
    UNCHANGED,
    REJECT,
}

fun decideLivePacket(
    enabled: Boolean,
    sender: String,
    boundNode: String?,
    lastSent: Long,
    previousPacket: ByteArray?,
    packet: ByteArray,
    nowMillis: Long,
): LivePacketDecision {
    if (!enabled || sender.length !in 1..128 || sender.any(Char::isISOControl))
        return LivePacketDecision.REJECT
    val snapshot = LiveWire.decode(packet, nowMillis) ?: return LivePacketDecision.REJECT
    if (boundNode != null && boundNode != sender) return LivePacketDecision.REJECT
    if (boundNode == null && snapshot.empty) return LivePacketDecision.UNCHANGED
    if (snapshot.sentAtMillis < lastSent) return LivePacketDecision.REJECT
    if (snapshot.sentAtMillis == lastSent)
        return if (previousPacket?.contentEquals(packet) == true) LivePacketDecision.UNCHANGED
        else LivePacketDecision.REJECT
    return LivePacketDecision.APPLY
}
