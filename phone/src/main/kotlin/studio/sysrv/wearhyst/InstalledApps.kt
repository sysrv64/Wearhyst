// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
package studio.sysrv.wearhyst

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale

/** Only the installed set confirmed by the current connection can be removed. */
internal fun canUninstallInstalled(w:Watch, pkg:String, connected:Boolean, idle:Boolean):Boolean =
    connected && idle && pkg in w.installed &&
        (w.wireless || w.protocol >= 2 || w.installed.size == 1)

internal fun filterInstalledPackages(packages: List<String>, query: String, label:(String)->String):List<String> {
    val terms = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter(String::isNotBlank)
    return packages.distinct().filter { pkg ->
        val searchable = (label(pkg) + " " + pkg).lowercase(Locale.ROOT)
        terms.all(searchable::contains)
    }.sortedWith(compareBy<String> { label(it).lowercase(Locale.ROOT) }.thenBy { it })
}

@Composable private fun InstalledIcon(h:Home, pkg:String, size:Int = 48) {
    val design = h.packageDesign(pkg)
    if (design != null) FaceImage(h, design, Modifier.size(size.dp))
    else Surface(shape = CircleShape, color = colors.secondaryContainer, modifier = Modifier.size(size.dp)) {
        Box(contentAlignment = Alignment.Center) {
            Glyph(R.drawable.i_watch, null, Modifier.size((size / 2).dp), tint = colors.onSecondaryContainer)
        }
    }
}

@Composable internal fun InstalledApps(
    h:Home, w:Watch, query:String, onQuery:(String)->Unit, listState:LazyListState,
    modifier:Modifier=Modifier, inspect:(String)->Unit,
) {
    val visible = w.visibleInstalled()
    val filtered = filterInstalledPackages(visible, query, h::packageLabel)
    val focus = LocalFocusManager.current
    Column(modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp)) {
        SearchBar(
            inputField = {
                SearchBarDefaults.InputField(
                    query = query, onQueryChange = onQuery, onSearch = { focus.clearFocus() },
                    expanded = false, onExpandedChange = {},
                    placeholder = { Text(s(R.string.installed_search)) },
                    leadingIcon = { Glyph(R.drawable.i_apps_search) },
                    trailingIcon = if (query.isNotEmpty()) {
                        { IconButton({ onQuery("") }) { Glyph(R.drawable.i_close, R.string.clear) } }
                    } else null,
                )
            }, expanded = false, onExpandedChange = {},
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            windowInsets = WindowInsets(0, 0, 0, 0),
        ) {}
        Text(if (h.connected) stringResource(R.string.inventory_count, visible.size)
            else stringResource(R.string.inventory_count, visible.size) + " · " + s(R.string.inventory_last_seen),
            Modifier.padding(horizontal = 12.dp, vertical = 9.dp), style = type.bodyMedium,
            color = colors.onSurfaceVariant)
        if (!w.wireless) Text(s(R.string.inventory_push_scope),
            Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            style = type.bodySmall, color = colors.onSurfaceVariant)
        if (filtered.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Glyph(R.drawable.i_apps_search, null, Modifier.size(40.dp), tint = colors.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp))
                    Text(s(if (visible.isEmpty()) R.string.inventory_empty else R.string.installed_no_results),
                        style = type.bodyLarge, color = colors.onSurfaceVariant)
                }
            }
        } else LazyColumn(state = listState, modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
            contentPadding = PaddingValues(top = 5.dp, bottom = 20.dp)) {
            itemsIndexed(filtered, key = { _, pkg -> pkg }) { index, pkg ->
                ListItem(
                    onClick = { focus.clearFocus(); inspect(pkg) },
                    leadingContent = { InstalledIcon(h, pkg) },
                    supportingContent = {
                        Text(if (h.packageDesign(pkg) != null) pkg else s(
                            if (pkg in w.installed) R.string.inventory_manageable else R.string.inventory_adb_required),
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    },
                    trailingContent = { Glyph(R.drawable.i_arrow_forward) },
                    colors = ListItemDefaults.colors(containerColor = colors.surfaceContainer),
                    shapes = ListItemDefaults.segmentedShapes(index, filtered.size),
                ) {
                    Text(h.packageLabel(pkg), fontWeight = FontWeight.Medium, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable internal fun InstalledAppInfo(h:Home, w:Watch, pkg:String?, modifier:Modifier=Modifier,
                                        onRemove:(String)->Unit) {
    if (pkg == null) return
    val present = pkg in w.visibleInstalled()
    val allowed = canUninstallInstalled(w, pkg, h.connected, h.work == null)
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
        .padding(horizontal = 16.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        InstalledIcon(h, pkg, 100)
        Text(h.packageLabel(pkg), Modifier.padding(top = 16.dp, bottom = 4.dp),
            style = type.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text(if (present) s(if (h.connected) R.string.installed else R.string.inventory_last_seen)
            else s(R.string.installed_not_present), style = type.bodyMedium, color = colors.onSurfaceVariant)
        Button(onClick = { onRemove(pkg) }, enabled = allowed,
            modifier = Modifier.fillMaxWidth().padding(vertical = 22.dp).heightIn(min = 50.dp),
            colors = ButtonDefaults.buttonColors(containerColor = colors.errorContainer, contentColor = colors.onErrorContainer)) {
            Glyph(R.drawable.i_delete); Spacer(Modifier.width(10.dp)); Text(s(R.string.installed_uninstall))
        }
        Surface(shape = RoundedCornerShape(24.dp), color = colors.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(s(R.string.installed_package_name), style = type.labelLarge, color = colors.primary)
                androidx.compose.foundation.text.selection.SelectionContainer { Text(pkg, style = type.bodyLarge) }
                HorizontalDivider(Modifier.padding(vertical = 5.dp))
                Text(s(R.string.installed_management), style = type.labelLarge, color = colors.primary)
                Text(s(when {
                    !present -> R.string.installed_not_present
                    !h.connected -> R.string.inventory_last_seen
                    pkg !in w.installed -> R.string.inventory_adb_required
                    !w.wireless && w.protocol < 2 && w.installed.size > 1 -> R.string.installed_old_protocol
                    else -> R.string.inventory_manageable
                }), style = type.bodyMedium)
            }
        }
    }
}
