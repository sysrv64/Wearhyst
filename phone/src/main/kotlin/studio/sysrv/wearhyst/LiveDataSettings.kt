// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import android.Manifest
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
internal fun LiveDataSettings(h: Home, watch: Watch?) {
    val context = LocalContext.current
    val phone = remember(context) { LivePhone.get(context) }
    val state by phone.options.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var navigationAllowed by remember { mutableStateOf(phone.listenerAllowed()) }
    var calendarAllowed by remember { mutableStateOf(phone.calendarAllowed()) }
    val calendarPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        calendarAllowed = granted
        if (granted) phone.setCalendar(true)
    }
    DisposableEffect(lifecycle, phone) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                navigationAllowed = phone.listenerAllowed()
                calendarAllowed = phone.calendarAllowed()
                phone.permissionsChanged()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val enabled = state.target != null
    Group(s(R.string.live_data_title))
    Text(
        s(R.string.live_data_privacy),
        Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        style = type.bodyMedium, color = colors.onSurfaceVariant,
    )
    Surface(shape = RoundedCornerShape(24.dp), color = colors.surfaceContainer,
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(s(R.string.live_data_target), style = type.titleMedium)
            Text(
                if (enabled) state.targetName else watch?.node?.displayName ?: s(R.string.catalogue_no_watch),
                style = type.bodyLarge,
            )
            Text(
                s(when {
                    !enabled && (!h.connected || !LivePhone.supported(watch)) -> R.string.live_data_requires_push
                    !enabled -> R.string.live_data_disabled
                    state.synced == true -> R.string.live_data_synced
                    state.synced == false -> R.string.live_data_waiting
                    else -> R.string.live_data_ready
                }),
                style = type.bodyMedium, color = colors.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (enabled) {
                    OutlinedButton(onClick = phone::disable) { Text(s(R.string.live_data_disable)) }
                    TextButton(onClick = phone::forceRefresh) { Text(s(R.string.live_data_sync)) }
                } else {
                    Button(enabled = h.connected && LivePhone.supported(watch),
                        onClick = { watch?.let(phone::enable) }) { Text(s(R.string.live_data_enable)) }
                }
            }
        }
    }
    if (!enabled) return

    Group(s(R.string.live_data_calendar))
    Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s(R.string.live_data_calendar), Modifier.weight(1f), style = type.titleMedium)
                Switch(checked = state.calendar && calendarAllowed, onCheckedChange = {
                    if (it && !calendarAllowed) calendarPermission.launch(Manifest.permission.READ_CALENDAR)
                    else phone.setCalendar(it)
                })
            }
            Text(s(R.string.live_data_calendar_detail), style = type.bodyMedium,
                color = colors.onSurfaceVariant)
            if (state.calendar && !calendarAllowed) {
                Text(s(R.string.live_data_permission_revoked), style = type.bodySmall,
                    color = colors.error)
            }
        }
    }
    Group(s(R.string.live_data_nav))
    Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(s(R.string.live_data_nav_detail), style = type.bodyMedium,
                color = colors.onSurfaceVariant)
            TextButton(onClick = {
                runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            }) {
                Text(s(if (navigationAllowed) R.string.live_data_manage_access else R.string.live_data_grant_access))
            }
            val choices = listOf(null to s(R.string.live_data_none)) + LivePhone.navigators.toList()
            choices.forEach { (id, name) ->
                Row(
                    Modifier.fillMaxWidth().selectable(
                        selected = state.navigator == id,
                        enabled = navigationAllowed || id == null,
                        role = Role.RadioButton,
                        onClick = { phone.setNavigator(id) },
                    ).padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = state.navigator == id,
                        enabled = navigationAllowed || id == null, onClick = null)
                    Spacer(Modifier.width(12.dp))
                    Text(name, style = type.bodyLarge)
                }
            }
            if (state.navigator != null && !navigationAllowed) {
                Text(s(R.string.live_data_permission_revoked), style = type.bodySmall,
                    color = colors.error)
            }
        }
    }
}
