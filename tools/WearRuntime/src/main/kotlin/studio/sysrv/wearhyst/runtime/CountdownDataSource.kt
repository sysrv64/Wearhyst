// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst.runtime

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicFloat
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicInstant
import androidx.wear.watchface.complications.data.*
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceService
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import java.time.Instant
import java.util.concurrent.TimeUnit

class CountdownDataSource : ComplicationDataSourceService() {
    private val store by lazy { CountdownStore(this) }

    override fun onComplicationRequest(request: ComplicationRequest, listener: ComplicationRequestListener) {
        val timer = store.load(request.complicationInstanceId)
        val data = if (timer == null) NoDataComplicationData() else runCatching {
            val tap = PendingIntent.getActivity(
                this,
                request.complicationInstanceId,
                Intent(this, CountdownTapActivity::class.java)
                    .setData(Uri.parse("wearhyst-countdown://slot/${request.complicationInstanceId}"))
                    .putExtra(EXTRA_CONFIG_COMPLICATION_ID, request.complicationInstanceId),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            dataFor(timer, request.complicationType, tap)
        }.getOrElse { NoDataComplicationData() }
        listener.onComplicationData(data)
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? {
        // Only a neutral editor sample; never reused or persisted as live data.
        val desc = PlainComplicationText.Builder(getString(R.string.runtime_preview)).build()
        val sample = PlainComplicationText.Builder("—").build()
        return when (type) {
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(sample, desc).build()
            ComplicationType.RANGED_VALUE -> RangedValueComplicationData.Builder(0f, 0f, 100f, desc)
                .setText(sample).build()
            else -> null
        }
    }

    private fun dataFor(timer: Countdown, type: ComplicationType, tap: PendingIntent): ComplicationData {
        val text = TimeDifferenceComplicationText.Builder(
            TimeDifferenceStyle.SHORT_SINGLE_UNIT, CountDownTimeReference(timer.end)
        ).setMinimumTimeUnit(TimeUnit.MINUTES).setDisplayAsNow(false).build()
        val desc = TimeDifferenceComplicationText.Builder(
            TimeDifferenceStyle.SHORT_SINGLE_UNIT, CountDownTimeReference(timer.end)
        ).setMinimumTimeUnit(TimeUnit.MINUTES).setDisplayAsNow(false)
            .setText(getString(R.string.runtime_remaining_pattern)).build()
        // Local clock is evaluated by Wear OS; no service wake-ups to update each minute.
        // Valid range bounds the dynamic arithmetic even after extreme wall-clock changes.
        val validRange = TimeRange.between(timer.start.minusSeconds(86400 * 2L), timer.end.plusSeconds(86400 * 365L))
        return when (type) {
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(text, desc)
                .setTapAction(tap).setValidTimeRange(validRange).build()
            ComplicationType.RANGED_VALUE -> {
                val ratio = DynamicInstant.platformTimeWithSecondsPrecision()
                    .durationUntil(DynamicInstant.withSecondsPrecision(timer.end))
                    .toIntSeconds().asFloat().times(100f / timer.durationSeconds.toFloat())
                val clamped = DynamicFloat.onCondition(ratio.lt(0f)).use(0f)
                    .elseUse(DynamicFloat.onCondition(ratio.gt(100f)).use(100f).elseUse(ratio))
                // No stale fallback when dynamic evaluation is unsupported: constructor has no
                // fallback value. Invalidation displays a placeholder without a fabricated gauge.
                RangedValueComplicationData.Builder(clamped, 0f, 100f, desc)
                    .setText(text).setTapAction(tap).setValidTimeRange(validRange).build()
            }
            else -> NoDataComplicationData()
        }
    }
}
