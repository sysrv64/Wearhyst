// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst.runtime

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import java.time.ZoneId
import studio.sysrv.wearhyst.live.LivePacketDecision
import studio.sysrv.wearhyst.live.LiveSnapshot
import studio.sysrv.wearhyst.live.LiveWire
import studio.sysrv.wearhyst.live.WaymarkReceiptClock
import studio.sysrv.wearhyst.live.calendarLeaseRemaining
import studio.sysrv.wearhyst.live.decideLivePacket

/**
 * Watch-private, single bounded snapshot from the explicitly targeted phone's matching-signature
 * Data Layer RPC. The first useful packet binds its node; another phone cannot replace the binding
 * without a local reset.
 */
class LiveStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("wear_live_v1", Context.MODE_PRIVATE)

    enum class Result {
        APPLIED,
        UNCHANGED,
        REJECTED,
    }

    private fun bootCount(): Int = bootCount(app)

    fun enabled(): Boolean = prefs.getBoolean("enabled", true)

    fun hasBinding(): Boolean = !prefs.getString("node", null).isNullOrEmpty()

    fun applyPacket(
        node: String,
        bytes: ByteArray,
        now: Long = System.currentTimeMillis(),
    ): Result =
        synchronized(lock) {
            val previous =
                prefs
                    .getString("packet", null)
                    ?.takeIf { it.length <= LiveWire.MAX_ENCODED_SIZE }
                    ?.let {
                        runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull()
                    }
            val decoded = LiveWire.decode(bytes, now) ?: return@synchronized Result.REJECTED
            val signature = decoded.waymarkSignature()
            // Reject even a duplicate whose route was revoked by a clock or
            // node change; the sender must clear before it can reassociate.
            if (signature != null && signature == blockedWaymark)
                return@synchronized Result.REJECTED
            val decision =
                decideLivePacket(
                    enabled(),
                    node,
                    prefs.getString("node", null),
                    prefs.getLong("last_sent", 0L),
                    previous,
                    bytes,
                    now,
                )
            when (decision) {
                LivePacketDecision.REJECT -> return@synchronized Result.REJECTED
                LivePacketDecision.UNCHANGED -> return@synchronized Result.UNCHANGED
                LivePacketDecision.APPLY -> Unit
            }
            val snapshot = decoded
            val elapsed = SystemClock.elapsedRealtime()
            val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
            // Persist before ACK. No history, text, event titles, coordinates or logging.
            val committed =
                prefs
                    .edit()
                    .putString("node", node)
                    .putLong("last_sent", snapshot.sentAtMillis)
                    .putLong("received_elapsed", elapsed)
                    .putLong("received_wall", now)
                    .putInt("received_boot", bootCount())
                    .putString("packet", encoded)
                    .commit()
            if (committed) {
                waymarkSignature = signature
                waymarkClock = signature?.let {
                    WaymarkReceiptClock.capture(
                        snapshot.sentAtMillis,
                        now,
                        elapsed,
                        ZoneId.systemDefault(),
                    )
                }
                if (signature == null) blockedWaymark = null
                Result.APPLIED
            } else Result.REJECTED
        }

    fun load(now: Long = System.currentTimeMillis()): LiveSnapshot? =
        synchronized(lock) {
            if (!enabled()) return@synchronized null
            val elapsed = SystemClock.elapsedRealtime()
            val received = prefs.getLong("received_elapsed", -1L)
            // Fail closed following a reboot/clock rollback or corrupt storage.
            if (
                received < 0 ||
                    elapsed < received ||
                    elapsed - received > LiveWire.CALENDAR_TTL_MILLIS + LiveWire.CLOCK_SKEW_MILLIS
            )
                return@synchronized null
            val raw =
                prefs.getString("packet", null)?.takeIf { it.length <= LiveWire.MAX_ENCODED_SIZE }
                    ?: return@synchronized null
            val s =
                runCatching { LiveWire.decode(Base64.decode(raw, Base64.DEFAULT), now) }.getOrNull()
                    ?: return@synchronized null
            val spent = elapsed - received
            val navExpired = !s.navigationFresh(now) || spent >= LiveWire.NAV_TTL_MILLIS
            val calExpired = !s.calendarFresh(now) || spent >= LiveWire.CALENDAR_TTL_MILLIS
            val windowLease =
                calendarLeaseRemaining(
                    prefs.getLong("received_wall", -1L),
                    received,
                    prefs.getInt("received_boot", -1),
                    now,
                    elapsed,
                    bootCount(),
                )
            val windowExpiry =
                if (windowLease > 0) minOf(s.windowExpiresAtMillis, now + windowLease) else 0L
            val windowFresh = windowExpiry > now && s.windowEndMillis > now
            val routeClockValid =
                waymarkClock?.valid(s.sentAtMillis, now, elapsed, ZoneId.systemDefault()) == true
            if (!routeClockValid && waymarkSignature != null) invalidateWaymarkLocked()
            val waymarkFresh =
                routeClockValid &&
                    waymarkSignature == s.waymarkSignature() &&
                    !navExpired &&
                    !calExpired &&
                    s.waymarkExpiresAtMillis > now &&
                    s.eventStartMillis > now &&
                    s.arrivalMillis > now
            s.copy(
                navigationExpiresAtMillis = if (navExpired) 0 else s.navigationExpiresAtMillis,
                journeyStartedAtMillis = if (navExpired) 0 else s.journeyStartedAtMillis,
                arrivalMillis = if (navExpired) 0 else s.arrivalMillis,
                progressPermille = if (navExpired) -1 else s.progressPermille,
                calendarExpiresAtMillis = if (calExpired) 0 else s.calendarExpiresAtMillis,
                eventStartMillis = if (calExpired) 0 else s.eventStartMillis,
                windowExpiresAtMillis = if (windowFresh) windowExpiry else 0L,
                windowStartMillis = if (windowFresh) s.windowStartMillis else 0L,
                windowEndMillis = if (windowFresh) s.windowEndMillis else 0L,
                waymarkExpiresAtMillis = if (waymarkFresh) s.waymarkExpiresAtMillis else 0L,
                waymarkEventEndMillis = if (waymarkFresh) s.waymarkEventEndMillis else 0L,
            )
        }

    /**
     * Called by system clock/zone and bound-node changes. Does not invalidate ordinary ETA/calendar
     * data or create a new binding.
     */
    fun invalidateWaymark(node: String? = null): Boolean =
        synchronized(lock) {
            if (node != null && prefs.getString("node", null) != node) return@synchronized false
            val hadRoute = waymarkSignature != null
            invalidateWaymarkLocked()
            hadRoute
        }

    private fun invalidateWaymarkLocked() {
        if (waymarkSignature != null) blockedWaymark = waymarkSignature
        waymarkSignature = null
        waymarkClock = null
    }

    private fun LiveSnapshot.waymarkSignature(): WaymarkSignature? =
        if (waymarkExpiresAtMillis > 0)
            WaymarkSignature(eventStartMillis, waymarkEventEndMillis, arrivalMillis)
        else null

    /** Local watch-side privacy control. An explicit reset is needed to bind another phone. */
    fun setEnabled(enabled: Boolean): Boolean =
        synchronized(lock) {
            val edit = prefs.edit().putBoolean("enabled", enabled)
            if (!enabled) {
                invalidateWaymarkLocked()
                edit
                    .remove("packet")
                    .remove("received_elapsed")
                    .remove("received_wall")
                    .remove("received_boot")
            }
            edit.commit()
        }

    fun resetPhone(): Boolean =
        synchronized(lock) {
            waymarkSignature = null
            blockedWaymark = null
            waymarkClock = null
            prefs
                .edit()
                .remove("node")
                .remove("last_sent")
                .remove("packet")
                .remove("received_elapsed")
                .remove("received_wall")
                .remove("received_boot")
                .commit()
        }

    private data class WaymarkSignature(val eventStart: Long, val eventEnd: Long, val arrival: Long)

    companion object {
        private val lock = Any()
        // A restarted process cannot revive the previous user-attested lease
        // by reading a stored numerical snapshot. Fresh signed observations
        // still pass through the existing replay and node policy.
        private var waymarkClock: WaymarkReceiptClock? = null
        private var waymarkSignature: WaymarkSignature? = null
        private var blockedWaymark: WaymarkSignature? = null

        private fun bootCount(context: Context): Int = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }
            .getOrDefault(-1)

        internal fun supportsCalendarWindow(context: Context): Boolean = bootCount(context) >= 0
    }
}
