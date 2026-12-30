// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import studio.sysrv.wearhyst.live.CalendarSelection
import studio.sysrv.wearhyst.live.LiveSnapshot
import studio.sysrv.wearhyst.live.LiveWire
import studio.sysrv.wearhyst.live.TimedEvent
import studio.sysrv.wearhyst.live.selectCalendarEvents

internal data class LiveOptions(
    val target: String? = null,
    val targetName: String = "",
    val navigator: String? = null,
    val calendar: Boolean = false,
    val synced: Boolean? = null,
)

/**
 * One opt-in, identity-bound destination. Preferences contain switches and selected device/provider
 * IDs only. No source payload is written to disk.
 */
internal class LivePhone private constructor(private val context: Context) {
    companion object {
        private const val CALENDAR_PERIODIC = 7301
        internal const val CALENDAR_CHANGED = 7302
        private const val NAV_TTL = 180_000L
        private const val CALENDAR_TTL = 1_200_000L
        val navigators =
            linkedMapOf(
                "com.google.android.apps.maps" to "Google Maps",
                "net.osmand" to "OsmAnd",
                "net.osmand.plus" to "OsmAnd+",
                "app.organicmaps" to "Organic Maps",
                "ru.yandex.yandexnavi" to "Yandex Navigator",
                "com.waze" to "Waze",
            )
        @Volatile private var singleton: LivePhone? = null

        fun get(context: Context): LivePhone =
            singleton
                ?: synchronized(this) {
                    singleton ?: LivePhone(context.applicationContext).also { singleton = it }
                }

        fun supported(watch: Watch?): Boolean =
            watch != null &&
                watch.profile.pushApiAvailable &&
                LiveWire.CAPABILITY in watch.profile.runtimeCapabilities
    }

    private val prefs = context.getSharedPreferences("live_phone", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val mutable =
        MutableStateFlow(
            LiveOptions(
                prefs.getString("target", null),
                prefs.getString("target_name", "").orEmpty(),
                prefs.getString("navigator", null)?.takeIf(navigators::containsKey),
                prefs.getBoolean("calendar", false),
            )
        )
    val options = mutable.asStateFlow()
    @Volatile private var listener: LiveNavigationListener? = null
    private var lastNavigationKey: String? = null
    private var firstSeen = 0L
    @Volatile private var lastConfirmed = 0L
    private var lastSent = 0L
    private var delivered: Pair<String, LiveSnapshot>? = null
    // Never persist calendar observations or negotiated capability with user data.
    // A fresh confirmation of this exact selected watch unlocks v2 only for it.
    @Volatile private var windowTarget: String? = null
    private var scheduledBoundary: Long = 0L
    @Volatile private var boundaryRefreshJob: Job? = null
    private val forceResend = java.util.concurrent.atomic.AtomicBoolean(true)

    fun listenerAllowed(): Boolean =
        context
            .getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(
                ComponentName(context, LiveNavigationListener::class.java)
            )

    fun calendarAllowed(): Boolean =
        context.checkSelfPermission(Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

    fun enable(watch: Watch) {
        if (!supported(watch) || mutable.value.target != null) return
        windowTarget =
            watch.node.id.takeIf { LiveWire.WINDOW_CAPABILITY in watch.profile.runtimeCapabilities }
        val value = LiveOptions(target = watch.node.id, targetName = watch.node.displayName)
        mutable.value = value
        save(value)
        forceRefresh()
    }

    fun disable() {
        val previous = mutable.value.target ?: return
        mutable.value = LiveOptions()
        windowTarget = null
        save(mutable.value)
        arrangeCalendar()
        // One final clear is attempted, even when the watch is not reachable.
        // If it cannot be delivered, the companion's bounded TTL still applies.
        scope.launch {
            lock.withLock {
                if (mutable.value.target != previous) {
                    nextTimestamp()?.let { deliver(previous, LiveSnapshot(it)) }
                    delivered = null
                }
            }
        }
    }

    fun setNavigator(packageName: String?) {
        if (packageName != null && packageName !in navigators) return
        val old = mutable.value
        if (old.target == null) return
        mutable.value = old.copy(navigator = packageName, synced = null)
        save(mutable.value)
        forceRefresh()
    }

    fun setCalendar(enabled: Boolean) {
        val old = mutable.value
        if (old.target == null || enabled && !calendarAllowed()) return
        mutable.value = old.copy(calendar = enabled, synced = null)
        save(mutable.value)
        arrangeCalendar()
        forceRefresh()
    }

    fun onConfirmedWatch(watch: Watch) {
        if (!supported(watch) || mutable.value.target != watch.node.id) return
        val negotiated =
            watch.node.id.takeIf { LiveWire.WINDOW_CAPABILITY in watch.profile.runtimeCapabilities }
        if (windowTarget != negotiated) {
            windowTarget = negotiated
            forceRefresh()
        }
        val now = android.os.SystemClock.elapsedRealtime()
        // Home may report many successful inventory probes in one burst.
        if (lastConfirmed != 0L && now - lastConfirmed < 10_000L) return
        lastConfirmed = now
        arrangeCalendar()
        forceRefresh()
    }

    fun permissionsChanged() {
        arrangeCalendar()
        forceRefresh()
    }

    fun listenerChanged(
        service: LiveNavigationListener?,
        previous: LiveNavigationListener? = null,
    ) {
        if (service != null || listener === previous) listener = service
        refresh()
    }

    private fun save(value: LiveOptions) {
        prefs
            .edit()
            .putString("target", value.target)
            .putString("target_name", value.targetName)
            .putString("navigator", value.navigator)
            .putBoolean("calendar", value.calendar)
            .apply()
    }

    private val refreshSignals = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            for (signal in refreshSignals) {
                delay(2_000)
                update()
            }
        }
    }

    fun refresh() {
        refreshSignals.trySend(Unit)
    }

    fun forceRefresh() {
        forceResend.set(true)
        refresh()
    }

    suspend fun update() =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val current = mutable.value
                val target = current.target ?: return@withLock
                val now = nextTimestamp() ?: return@withLock
                val reading = runCatching { navigation(current.navigator, now) }.getOrNull()
                val useWindow = windowTarget == target
                val calendar = current.calendar && calendarAllowed()
                // Preserve the exact previous future-start selection for v1/legacy deadline.
                val event = if (calendar) nextEvent(now) else 0L
                val window = if (calendar && useWindow) calendarEvents(now).window else null
                val snapshot =
                    LiveSnapshot(
                        sentAtMillis = now,
                        navigationExpiresAtMillis = if (reading != null) now + NAV_TTL else 0L,
                        journeyStartedAtMillis = reading?.startedAt ?: 0L,
                        arrivalMillis = reading?.arrival ?: 0L,
                        progressPermille = reading?.progress ?: -1,
                        calendarExpiresAtMillis = if (event != 0L) now + CALENDAR_TTL else 0L,
                        eventStartMillis = event,
                        windowExpiresAtMillis = if (window != null) now + CALENDAR_TTL else 0L,
                        windowStartMillis = window?.startMillis ?: 0L,
                        windowEndMillis = window?.endMillis ?: 0L,
                    )
                if (mutable.value != current || useWindow != (windowTarget == target))
                    return@withLock
                arrangeBoundary(window, now)
                val previous = delivered?.takeIf { it.first == target }?.second
                val forced = forceResend.getAndSet(false)
                val unchanged =
                    previous != null &&
                        previous.journeyStartedAtMillis == snapshot.journeyStartedAtMillis &&
                        previous.arrivalMillis == snapshot.arrivalMillis &&
                        previous.progressPermille == snapshot.progressPermille &&
                        previous.eventStartMillis == snapshot.eventStartMillis &&
                        previous.windowStartMillis == snapshot.windowStartMillis &&
                        previous.windowEndMillis == snapshot.windowEndMillis &&
                        // Refresh leases ahead of expiry rather than waking the watch on
                        // each identical navigation or calendar notification.
                        (if (snapshot.navigationExpiresAtMillis == 0L)
                            previous.navigationExpiresAtMillis == 0L
                        else previous.navigationExpiresAtMillis > now + 90_000L) &&
                        (if (snapshot.calendarExpiresAtMillis == 0L)
                            previous.calendarExpiresAtMillis == 0L
                        else previous.calendarExpiresAtMillis > now + 300_000L) &&
                        (if (snapshot.windowExpiresAtMillis == 0L)
                            previous.windowExpiresAtMillis == 0L
                        else previous.windowExpiresAtMillis > now + 300_000L)
                if (unchanged && !forced) return@withLock
                val success = deliver(target, snapshot, useWindow)
                delivered = if (success) target to snapshot else null
                mutable.compareAndSet(current, current.copy(synced = success))
            }
        }

    // Serialize timestamp allocation under the same lock as delivery. A local
    // clock rollback does not produce a stale or excessively future packet.
    private fun nextTimestamp(): Long? {
        val real = System.currentTimeMillis()
        val candidate = maxOf(real, lastSent + 1)
        if (candidate - real > LiveWire.CLOCK_SKEW_MILLIS) return null
        lastSent = candidate
        return candidate
    }

    private suspend fun deliver(
        target: String,
        snapshot: LiveSnapshot,
        window: Boolean = false,
    ): Boolean =
        try {
            withTimeoutOrNull(8_000L) {
                Wearable.getMessageClient(context)
                    .sendRequest(
                        target,
                        if (window) LiveWire.WINDOW_PATH else LiveWire.PATH,
                        if (window) LiveWire.encodeV2(snapshot) else LiveWire.encode(snapshot),
                    )
                    .await()
                    .contentEquals(LiveWire.ACK)
            } == true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }

    private fun navigation(provider: String?, now: Long): NavigationReading? {
        val candidate =
            if (provider != null && provider in navigators && listenerAllowed()) {
                listener?.navigation(provider)
            } else null
        if (candidate == null) {
            lastNavigationKey = null
            firstSeen = 0
            return null
        }
        if (lastNavigationKey != candidate.key || firstSeen > now) {
            lastNavigationKey = candidate.key
            firstSeen = now
        }
        val n = candidate.notification
        val extras = n.extras
        val freshProgress = candidate.postTime <= now && now - candidate.postTime <= NAV_TTL
        val structured =
            structuredNavigation(
                now,
                firstSeen,
                if (freshProgress) extras.getInt(Notification.EXTRA_PROGRESS, -1) else -1,
                extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0),
                extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false),
                extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false) &&
                    extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false),
                n.`when`,
            )
        if (structured != null && structured.arrival != 0L) return structured
        // Treat only a very narrowly defined Google Maps ETA summary as an
        // estimate. No other notification strings are read or retained.
        val arrival =
            if (provider == "com.google.android.apps.maps") {
                mapsSummaryEta(
                    extras.getCharSequence(Notification.EXTRA_SUB_TEXT),
                    now,
                    candidate.postTime,
                    java.time.ZoneId.systemDefault(),
                )
            } else null
        return if (arrival != null) {
            NavigationReading(
                firstSeen.coerceIn(now - LiveWire.HORIZON_MILLIS, now),
                arrival,
                structured?.progress ?: -1,
            )
        } else structured
    }

    // Instances expands recurrence. Only times and the all-day flag are read.
    private fun nextEvent(now: Long): Long =
        try {
            val end = now + 86_400_000L
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(uri, now)
            ContentUris.appendId(uri, end)
            val projection =
                arrayOf(
                    CalendarContract.Instances.BEGIN,
                    CalendarContract.Instances.END,
                    CalendarContract.Instances.ALL_DAY,
                )
            context.contentResolver
                .query(
                    uri.build(),
                    projection,
                    "${CalendarContract.Instances.BEGIN} > ? AND ${CalendarContract.Instances.ALL_DAY} = 0 " +
                        "AND ${CalendarContract.Instances.VISIBLE} = 1 " +
                        "AND (${CalendarContract.Instances.STATUS} IS NULL OR ${CalendarContract.Instances.STATUS} != ?) " +
                        "AND (${CalendarContract.Instances.SELF_ATTENDEE_STATUS} IS NULL OR ${CalendarContract.Instances.SELF_ATTENDEE_STATUS} != ?)",
                    arrayOf(
                        now.toString(),
                        CalendarContract.Events.STATUS_CANCELED.toString(),
                        CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED.toString(),
                    ),
                    "${CalendarContract.Instances.BEGIN} ASC",
                )
                ?.use { cursor ->
                    if (cursor.moveToFirst())
                        cursor.getLong(0).takeIf {
                            it > now &&
                                it <= end &&
                                cursor.getLong(1) >= it &&
                                cursor.getInt(2) == 0
                        } ?: 0L
                    else 0L
                } ?: 0L
        } catch (_: Exception) {
            0L
        }

    // Instances expands recurrence, including events overlapping the query period.
    // Only the numerical times are read; visibility/decline/all-day filters
    // are enforced by the existing calendar provider selection.
    private fun calendarEvents(now: Long): CalendarSelection =
        try {
            val end = now + 86_400_000L
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(uri, now)
            ContentUris.appendId(uri, end)
            val projection =
                arrayOf(
                    CalendarContract.Instances.BEGIN,
                    CalendarContract.Instances.END,
                    CalendarContract.Instances.ALL_DAY,
                )
            context.contentResolver
                .query(
                    uri.build(),
                    projection,
                    "${CalendarContract.Instances.END} > ? AND ${CalendarContract.Instances.ALL_DAY} = 0 " +
                        "AND ${CalendarContract.Instances.VISIBLE} = 1 " +
                        "AND (${CalendarContract.Instances.STATUS} IS NULL OR ${CalendarContract.Instances.STATUS} != ?) " +
                        "AND (${CalendarContract.Instances.SELF_ATTENDEE_STATUS} IS NULL OR ${CalendarContract.Instances.SELF_ATTENDEE_STATUS} != ?)",
                    arrayOf(
                        now.toString(),
                        CalendarContract.Events.STATUS_CANCELED.toString(),
                        CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED.toString(),
                    ),
                    "${CalendarContract.Instances.BEGIN} ASC",
                )
                ?.use { cursor ->
                    selectCalendarEvents(
                        now,
                        sequence {
                            while (cursor.moveToNext()) {
                                // Bound even invalid rows; selection never reads names or IDs.
                                yield(
                                    if (
                                        cursor.getInt(2) == 0 &&
                                            !cursor.isNull(0) &&
                                            !cursor.isNull(1)
                                    )
                                        TimedEvent(cursor.getLong(0), cursor.getLong(1))
                                    else TimedEvent(0L, 0L)
                                )
                            }
                        },
                    )
                } ?: CalendarSelection()
        } catch (_: Exception) {
            CalendarSelection()
        }

    private fun arrangeBoundary(window: TimedEvent?, now: Long) {
        val boundary =
            window?.let { if (it.startMillis > now) it.startMillis else it.endMillis } ?: 0L
        if (scheduledBoundary == boundary && boundaryRefreshJob?.isActive == true) return
        boundaryRefreshJob?.cancel()
        scheduledBoundary = boundary
        boundaryRefreshJob =
            if (boundary == 0L) null
            else
                scope.launch {
                    // Best effort while the app stays alive. The native timeline has
                    // its own validity boundary; periodic/calendar-change jobs handle
                    // resync after process death without exact-alarm permission.
                    delay((boundary - now).coerceAtLeast(1_000L))
                    forceRefresh()
                }
    }

    fun arrangeCalendar(rearmContent: Boolean = false) {
        runCatching { arrangeCalendarJobs(rearmContent) }
    }

    private fun arrangeCalendarJobs(rearmContent: Boolean) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (options.value.target == null || !options.value.calendar || !calendarAllowed()) {
            scheduler.cancel(CALENDAR_PERIODIC)
            scheduler.cancel(CALENDAR_CHANGED)
            boundaryRefreshJob?.cancel()
            return
        }
        val service = ComponentName(context, LiveCalendarJob::class.java)
        if (scheduler.getPendingJob(CALENDAR_PERIODIC) == null) {
            scheduler.schedule(
                JobInfo.Builder(CALENDAR_PERIODIC, service)
                    .setPeriodic(15 * 60_000L)
                    .setPersisted(true)
                    .build()
            )
        }
        if (rearmContent || scheduler.getPendingJob(CALENDAR_CHANGED) == null) {
            scheduler.schedule(
                JobInfo.Builder(CALENDAR_CHANGED, service)
                    .addTriggerContentUri(
                        JobInfo.TriggerContentUri(
                            CalendarContract.Events.CONTENT_URI,
                            JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS,
                        )
                    )
                    .setTriggerContentUpdateDelay(2_000L)
                    .setTriggerContentMaxDelay(15_000L)
                    .build()
            )
        }
    }
}

/** Access is user-granted. Only the selected provider's ongoing navigation is read. */
class LiveNavigationListener : NotificationListenerService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var heartbeat: Job? = null

    internal fun navigation(provider: String): StatusBarNotification? = runCatching {
        activeNotifications
            .orEmpty()
            .filter {
                it.packageName == provider &&
                    it.notification.category == Notification.CATEGORY_NAVIGATION &&
                    it.isOngoing
            }
            .maxByOrNull { it.postTime }
    }
        .getOrNull()

    override fun onListenerConnected() {
        super.onListenerConnected()
        val phone = LivePhone.get(this)
        phone.listenerChanged(this)
        heartbeat?.cancel()
        heartbeat = serviceScope.launch {
            while (isActive) {
                delay(60_000L)
                if (phone.options.value.navigator != null) phone.refresh()
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val phone = LivePhone.get(this)
        if (
            sbn.packageName == phone.options.value.navigator &&
                sbn.notification.category == Notification.CATEGORY_NAVIGATION
        )
            phone.refresh()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) = onNotificationPosted(sbn)

    override fun onListenerDisconnected() {
        heartbeat?.cancel()
        LivePhone.get(this).listenerChanged(null, this)
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        heartbeat?.cancel()
        serviceScope.cancel()
        LivePhone.get(this).listenerChanged(null, this)
        super.onDestroy()
    }
}

class LiveCalendarJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val running = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        running[params.jobId] = scope.launch {
            val phone = LivePhone.get(this@LiveCalendarJob)
            phone.update()
            running.remove(params.jobId)
            jobFinished(params, false)
            phone.arrangeCalendar(rearmContent = params.jobId == LivePhone.CALENDAR_CHANGED)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
