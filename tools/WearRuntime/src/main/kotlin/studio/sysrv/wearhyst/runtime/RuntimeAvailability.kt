// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst.runtime

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import studio.sysrv.wearhyst.live.LiveWire

/** Queries the installed companion, not a remote catalogue claim. */
object RuntimeAvailability {
    fun capabilities(context: Context): List<String> {
        val manager = context.packageManager
        if (!manager.hasSystemFeature(PackageManager.FEATURE_WATCH)) return emptyList()
        fun available(className: String): Boolean = runCatching {
            val component = ComponentName(context.packageName, className)
            val info = manager.getServiceInfo(component, PackageManager.ComponentInfoFlags.of(0))
            val enabled =
                when (manager.getComponentEnabledSetting(component)) {
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> info.enabled
                    else -> false
                }
            info.applicationInfo.enabled &&
                enabled &&
                info.exported &&
                info.permission ==
                    "com.google.android.wearable.permission.BIND_COMPLICATION_PROVIDER"
        }
            .getOrDefault(false)
        return buildList {
            if (available(WearRuntimeRegistry.COMPONENT_CLASS))
                add(WearRuntimeRegistry.CAPABILITY_ID)
            if (
                available(JourneyDataSource::class.java.name) &&
                    available(DeadlineDataSource::class.java.name)
            )
                add(LiveWire.CAPABILITY)
            if (
                LiveWire.CAPABILITY in this &&
                    available(CalendarWindowDataSource::class.java.name) &&
                    LiveStore.supportsCalendarWindow(context)
            )
                add(LiveWire.WINDOW_CAPABILITY)
            if (
                LiveWire.WINDOW_CAPABILITY in this &&
                    available(WaymarkRouteDataSource::class.java.name)
            )
                add(LiveWire.WAYMARK_CAPABILITY)
        }
    }
}
