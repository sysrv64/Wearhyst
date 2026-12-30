// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst.runtime

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicFloat
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicInstant
import androidx.wear.watchface.complications.data.*
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import androidx.wear.watchface.complications.datasource.ComplicationDataTimeline
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.TimeInterval
import androidx.wear.watchface.complications.datasource.TimelineEntry
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import studio.sysrv.wearhyst.live.CalendarPhase
import studio.sysrv.wearhyst.live.CalendarWindowReading
import studio.sysrv.wearhyst.live.LiveKind
import studio.sysrv.wearhyst.live.calendarTimeline
import studio.sysrv.wearhyst.live.deadline
import studio.sysrv.wearhyst.live.journey

object LiveUpdates {
    fun request(context: Context) {
        for (service in
            listOf(
                JourneyDataSource::class.java,
                DeadlineDataSource::class.java,
                CalendarWindowDataSource::class.java,
            )) {
            runCatching {
                ComplicationDataSourceUpdateRequester.create(
                        context,
                        ComponentName(context, service),
                    )
                    .requestUpdateAll()
            }
        }
    }
}

private fun text(value: String): ComplicationText = PlainComplicationText.Builder(value).build()

private fun liveTap(context: Context): PendingIntent =
    PendingIntent.getActivity(
        context,
        7411,
        Intent().setClassName(context.packageName, "studio.sysrv.wearhyst.WatchActivity"),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

private fun remaining(end: Long): ComplicationText =
    TimeDifferenceComplicationText.Builder(
            TimeDifferenceStyle.SHORT_SINGLE_UNIT,
            CountDownTimeReference(Instant.ofEpochMilli(end)),
        )
        .setMinimumTimeUnit(TimeUnit.MINUTES)
        .setDisplayAsNow(false)
        .build()

private fun validUntil(now: Long, end: Long): TimeRange =
    TimeRange.between(Instant.ofEpochMilli(now - 30_000), Instant.ofEpochMilli(end))

private fun clamp(value: DynamicFloat, max: Float): DynamicFloat =
    DynamicFloat.onCondition(value.lt(0f))
        .use(0f)
        .elseUse(DynamicFloat.onCondition(value.gt(max)).use(max).elseUse(value))

/** Two actual, explicitly typed navigation sources, not arbitrary WFF parameters. */
class JourneyDataSource : ComplicationDataSourceService() {
    override fun onComplicationRequest(
        request: ComplicationRequest,
        listener: ComplicationRequestListener,
    ) {
        val now = System.currentTimeMillis()
        val reading = LiveStore(this).load(now)?.journey(now)
        val data =
            if (reading == null) NoDataComplicationData()
            else
                runCatching {
                    val title =
                        text(
                            getString(
                                if (reading.kind == LiveKind.ROUTE) R.string.live_route_label
                                else R.string.live_time_label
                            )
                        )
                    val description =
                        text(
                            getString(
                                if (reading.kind == LiveKind.ROUTE) R.string.live_route_desc
                                else R.string.live_time_desc
                            )
                        )
                    val line =
                        reading.arrivalMillis?.let(::remaining)
                            ?: text(
                                reading.progress?.let {
                                    "%d%%".format(java.util.Locale.ROOT, it.toInt())
                                } ?: "—"
                            )
                    val valid = validUntil(now, reading.expiresAtMillis)
                    val tap = liveTap(this)
                    when (request.complicationType) {
                        ComplicationType.SHORT_TEXT ->
                            ShortTextComplicationData.Builder(line, description)
                                .setTitle(title)
                                .setTapAction(tap)
                                .setValidTimeRange(valid)
                                .build()
                        ComplicationType.RANGED_VALUE -> {
                            val reported = reading.progress
                            val builder =
                                if (reported != null) {
                                    RangedValueComplicationData.Builder(
                                        reported,
                                        0f,
                                        100f,
                                        description,
                                    )
                                } else {
                                    val end = requireNotNull(reading.arrivalMillis)
                                    val durationSeconds =
                                        (end - reading.startMillis).coerceAtLeast(1000) / 1000f
                                    val left =
                                        DynamicInstant.platformTimeWithSecondsPrecision()
                                            .durationUntil(
                                                DynamicInstant.withSecondsPrecision(
                                                    Instant.ofEpochMilli(end)
                                                )
                                            )
                                            .toIntSeconds()
                                            .asFloat()
                                            .times(100f / durationSeconds)
                                    // Explicitly estimated elapsed time, not physical route
                                    // position.
                                    val elapsed = DynamicFloat.constant(100f).minus(left)
                                    RangedValueComplicationData.Builder(
                                        clamp(elapsed, 100f),
                                        0f,
                                        100f,
                                        description,
                                    )
                                }
                            builder
                                .setText(line)
                                .setTitle(title)
                                .setTapAction(tap)
                                .setValidTimeRange(valid)
                                .build()
                        }
                        else -> NoDataComplicationData()
                    }
                }
                    .getOrElse { NoDataComplicationData() }
        listener.onComplicationData(data)
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? =
        neutralPreview(type, 100f, getString(R.string.live_journey))
}

/** Next real navigation ETA, otherwise next timed calendar event on the opted-in phone. */
class DeadlineDataSource : ComplicationDataSourceService() {
    override fun onComplicationRequest(
        request: ComplicationRequest,
        listener: ComplicationRequestListener,
    ) {
        val now = System.currentTimeMillis()
        val reading = LiveStore(this).load(now)?.deadline(now)
        val data =
            if (reading == null) NoDataComplicationData()
            else
                runCatching {
                    val title =
                        text(
                            getString(
                                if (reading.kind == LiveKind.ETA) R.string.live_eta_label
                                else R.string.live_event_label
                            )
                        )
                    val description =
                        text(
                            getString(
                                if (reading.kind == LiveKind.ETA) R.string.live_eta_desc
                                else R.string.live_event_desc
                            )
                        )
                    val line = remaining(reading.endMillis)
                    val valid = validUntil(now, reading.expiresAtMillis)
                    val tap = liveTap(this)
                    when (request.complicationType) {
                        ComplicationType.SHORT_TEXT ->
                            ShortTextComplicationData.Builder(line, description)
                                .setTitle(title)
                                .setTapAction(tap)
                                .setValidTimeRange(valid)
                                .build()
                        ComplicationType.RANGED_VALUE -> {
                            val left =
                                DynamicInstant.platformTimeWithSecondsPrecision()
                                    .durationUntil(
                                        DynamicInstant.withSecondsPrecision(
                                            Instant.ofEpochMilli(reading.endMillis)
                                        )
                                    )
                                    .toIntSeconds()
                                    .asFloat()
                            // Display one hour of progress; the platform countdown text remains
                            // exact
                            // for longer events. Never repeat or fabricate a cyclic deadline.
                            RangedValueComplicationData.Builder(
                                    clamp(left, 3600f),
                                    0f,
                                    3600f,
                                    description,
                                )
                                .setText(line)
                                .setTitle(title)
                                .setTapAction(tap)
                                .setValidTimeRange(valid)
                                .build()
                        }
                        else -> NoDataComplicationData()
                    }
                }
                    .getOrElse { NoDataComplicationData() }
        listener.onComplicationData(data)
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? =
        neutralPreview(type, 3600f, getString(R.string.live_deadline))
}

/**
 * Optional numeric timed-event boundaries, independent of navigation. A native timeline changes
 * START to END at the known event's start even if the phone is asleep. Data expires at the
 * event/lease boundary; never invent another event. Older renderers can show the current phase
 * until it expires.
 */
class CalendarWindowDataSource : ComplicationDataSourceService() {
    private fun data(reading: CalendarWindowReading): ComplicationData {
        val end = reading.targetMillis
        val left =
            DynamicInstant.platformTimeWithSecondsPrecision()
                .durationUntil(DynamicInstant.withSecondsPrecision(Instant.ofEpochMilli(end)))
                .toIntSeconds()
                .asFloat()
        val title = text(reading.phase.name) // stable START/END protocol, not translated
        val description =
            text(
                getString(
                    if (reading.phase == CalendarPhase.START) R.string.live_calendar_start_desc
                    else R.string.live_calendar_end_desc
                )
            )
        return RangedValueComplicationData.Builder(
                clamp(left, reading.maxSeconds),
                0f,
                reading.maxSeconds,
                description,
            )
            .setText(text(reading.watchLocalClock(ZoneId.systemDefault())))
            .setTitle(title)
            .setTapAction(liveTap(this))
            .setValidTimeRange(
                TimeRange.between(
                    Instant.ofEpochMilli(reading.validFromMillis),
                    Instant.ofEpochMilli(reading.validUntilMillis),
                )
            )
            .build()
    }

    override fun onComplicationRequest(
        request: ComplicationRequest,
        listener: ComplicationRequestListener,
    ) {
        if (request.complicationType != ComplicationType.RANGED_VALUE) {
            listener.onComplicationData(NoDataComplicationData())
            return
        }
        val now = System.currentTimeMillis()
        val readings = LiveStore(this).load(now)?.calendarTimeline(now).orEmpty()
        if (readings.isEmpty()) {
            listener.onComplicationData(NoDataComplicationData())
            return
        }
        val timeline = runCatching {
            val primary = data(readings.first())
            ComplicationDataTimeline(
                primary,
                readings.drop(1).map { future ->
                    TimelineEntry(
                        TimeInterval(
                            Instant.ofEpochMilli(future.validFromMillis),
                            Instant.ofEpochMilli(future.validUntilMillis),
                        ),
                        data(future),
                    )
                },
            )
        }
            .getOrNull()
        if (timeline == null) listener.onComplicationData(NoDataComplicationData())
        else listener.onComplicationDataTimeline(timeline)
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? =
        if (type == ComplicationType.RANGED_VALUE)
            neutralPreview(type, 86_400f, getString(R.string.live_calendar_window))
        else null
}

/** System-only clock/zone changes invalidate the formatted target clock. */
class CalendarClockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED))
            return
        runCatching {
            ComplicationDataSourceUpdateRequester.create(
                    context,
                    ComponentName(context, CalendarWindowDataSource::class.java),
                )
                .requestUpdateAll()
        }
    }
}

private fun neutralPreview(
    type: ComplicationType,
    maximum: Float,
    desc: String,
): ComplicationData? =
    when (type) {
        ComplicationType.RANGED_VALUE ->
            RangedValueComplicationData.Builder(0f, 0f, maximum, text(desc))
                .setText(text("—"))
                .build()
        ComplicationType.SHORT_TEXT ->
            ShortTextComplicationData.Builder(text("—"), text(desc)).build()
        else -> null
    }
