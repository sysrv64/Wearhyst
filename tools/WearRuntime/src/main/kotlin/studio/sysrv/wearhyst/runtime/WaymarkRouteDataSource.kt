// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst.runtime

import android.app.PendingIntent
import android.content.Intent
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.NoDataComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.TimeRange
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceService
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import java.time.Instant
import java.time.ZoneId
import studio.sysrv.wearhyst.live.waymarkLocalMinutes

/**
 * Dedicated numeric bridge. WM2 + bounds 0..1439 is the authored Waymark contract, not an
 * interchangeable countdown, bearing or distance source.
 */
class WaymarkRouteDataSource : ComplicationDataSourceService() {
    override fun onComplicationRequest(
        request: ComplicationRequest,
        listener: ComplicationRequestListener,
    ) {
        val now = System.currentTimeMillis()
        val snapshot = LiveStore(this).load(now)
        val data =
            if (
                request.complicationType != ComplicationType.RANGED_VALUE ||
                    snapshot == null ||
                    snapshot.waymarkExpiresAtMillis <= now
            )
                NoDataComplicationData()
            else
                runCatching {
                    val reading =
                        waymarkLocalMinutes(
                            now,
                            snapshot.arrivalMillis,
                            snapshot.eventStartMillis,
                            snapshot.waymarkExpiresAtMillis,
                            ZoneId.systemDefault(),
                        ) ?: return@runCatching NoDataComplicationData()
                    val accessibility =
                        PlainComplicationText.Builder(getString(R.string.live_waymark_description))
                            .build()
                    val valid =
                        TimeRange.between(
                            Instant.ofEpochMilli(now),
                            Instant.ofEpochMilli(reading.expiresAtMillis),
                        )
                    val tap =
                        PendingIntent.getActivity(
                            this,
                            7412,
                            Intent()
                                .setClassName(packageName, "studio.sysrv.wearhyst.WatchActivity"),
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                        )
                    RangedValueComplicationData.Builder(
                            reading.eventMinute.toFloat(),
                            0f,
                            1439f,
                            accessibility,
                        )
                        .setTitle(PlainComplicationText.Builder("WM2").build())
                        .setText(
                            PlainComplicationText.Builder(reading.arrivalMinute.toString()).build()
                        )
                        .setTapAction(tap)
                        .setValidTimeRange(valid)
                        .build()
                }
                    .getOrElse { NoDataComplicationData() }
        listener.onComplicationData(data)
    }

    // No synthetic matched route in the picker; Waymark's daily fallback remains.
    override fun getPreviewData(type: ComplicationType): ComplicationData? =
        NoDataComplicationData()
}
