// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package studio.sysrv.wearhyst

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as SystemSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.os.LocaleListCompat

internal enum class SettingsSection(val title: Int, val icon: Int) {
    ROOT(R.string.settings, R.drawable.i_settings),
    CONNECTION(R.string.settings_connection, R.drawable.i_watch),
    LIVE_DATA(R.string.live_data_title, R.drawable.i_calendar_month),
    APPEARANCE(R.string.appearance, R.drawable.i_palette),
    CATALOGUE(R.string.settings_catalogue, R.drawable.i_grid_view),
    SIGNING(R.string.settings_security, R.drawable.i_key),
    ABOUT(R.string.settings_about, R.drawable.i_auto_awesome),
    INSTALLED_APPS(R.string.installed_apps, R.drawable.i_grid_view),
    INSTALLED_APP_INFO(R.string.installed_app_info, R.drawable.i_watch);

    val parent: SettingsSection
        get() =
            when (this) {
                INSTALLED_APP_INFO -> INSTALLED_APPS
                INSTALLED_APPS -> CONNECTION
                else -> ROOT
            }

    val depth: Int
        get() =
            when (this) {
                ROOT -> 0
                INSTALLED_APPS -> 2
                INSTALLED_APP_INFO -> 3
                else -> 1
            }
}

@Composable
private fun SettingsRow(
    title: String,
    icon: Int,
    index: Int,
    count: Int,
    summary: String? = null,
    enabled: Boolean = true,
    navigate: Boolean = false,
    tail: @Composable (() -> Unit)? = null,
    toggleState: Boolean? = null,
    summaryMaxLines: Int = 3,
    click: () -> Unit,
) {
    ListItem(
        onClick = click,
        enabled = enabled,
        modifier =
            if (toggleState != null)
                Modifier.semantics {
                    role = Role.Switch
                    toggleableState = if (toggleState) ToggleableState.On else ToggleableState.Off
                }
            else Modifier,
        leadingContent = {
            Surface(shape = CircleShape, color = colors.secondaryContainer) {
                Glyph(
                    icon,
                    null,
                    Modifier.padding(10.dp).size(22.dp),
                    tint = colors.onSecondaryContainer,
                )
            }
        },
        supportingContent =
            summary?.let { value ->
                { Text(value, maxLines = summaryMaxLines, overflow = TextOverflow.Ellipsis) }
            },
        trailingContent = tail ?: if (navigate) ({ Glyph(R.drawable.i_arrow_forward) }) else null,
        colors =
            ListItemDefaults.colors(
                containerColor = colors.surfaceContainer,
                disabledContainerColor = colors.surfaceContainer,
            ),
        shapes = ListItemDefaults.segmentedShapes(index, count),
    ) {
        Text(title, style = type.bodyLarge, fontWeight = FontWeight.Medium)
    }
}

@Composable
internal fun SettingsPages(
    h: Home,
    w: Watch?,
    rootScroll: ScrollState,
    section: SettingsSection,
    onSection: (SettingsSection) -> Unit,
) {
    val ctx = LocalContext.current
    val themes = listOf(s(R.string.system), s(R.string.light), s(R.string.dark))
    val languages = listOf(s(R.string.system), "English", "Русский", "简体中文")
    val codes = listOf("", "en", "ru", "zh")
    val theme = themes.getOrElse(h.theme) { themes.first() }
    val themeIcons =
        listOf(R.drawable.i_theme_system, R.drawable.i_light_mode, R.drawable.i_dark_mode)
    val language =
        languages[
            codes
                .indexOf(AppCompatDelegate.getApplicationLocales().get(0)?.language.orEmpty())
                .coerceAtLeast(0)]
    var dialog by rememberSaveable { mutableIntStateOf(0) }
    var inspectedPackage by rememberSaveable { mutableStateOf<String?>(null) }
    var appsQuery by rememberSaveable { mutableStateOf("") }
    val appsListState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(section) {
        if (section == SettingsSection.CONNECTION || section == SettingsSection.ROOT) {
            inspectedPackage = null
            appsQuery = ""
            appsListState.requestScrollToItem(0)
        }
    }
    var removalRequest by remember { mutableStateOf<Pair<Watch, Set<String>>?>(null) }
    var file by remember { mutableStateOf<Uri?>(null) }
    var exporting by remember { mutableStateOf(false) }
    val save =
        rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) {
            if (it != null) {
                exporting = true
                file = it
            }
        }
    val load =
        rememberLauncherForActivityResult(OpenDocument()) {
            if (it != null) {
                exporting = false
                file = it
            }
        }
    val status =
        s(
            when (h.connection) {
                ConnectionStatus.ONLINE -> R.string.settings_connected
                ConnectionStatus.OFFLINE -> R.string.settings_not_connected
                ConnectionStatus.CONNECTING -> R.string.connecting
                ConnectionStatus.RECONNECTING -> R.string.reconnecting
            }
        )
    val route = w?.let { if (it.wireless) s(R.string.wireless) else s(R.string.settings_google) }
    val versionName =
        remember(ctx) {
            runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }
                .getOrNull()
                .orEmpty()
        }
    AnimatedContent(
        targetState = section,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = {
            val forward = targetState.depth > initialState.depth
            (slideInHorizontally(tween(230)) { if (forward) it / 4 else -it / 4 } +
                    fadeIn(tween(190)))
                .togetherWith(
                    slideOutHorizontally(tween(190)) { if (forward) -it / 4 else it / 4 } +
                        fadeOut(tween(145))
                )
        },
        label = "settings-page",
    ) { page ->
        if (page == SettingsSection.ROOT) {
            Column(
                Modifier.fillMaxSize()
                    .verticalScroll(rootScroll)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .padding(bottom = 110.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    s(R.string.settings),
                    Modifier.padding(start = 8.dp, bottom = 8.dp),
                    style = type.displaySmall,
                    fontWeight = FontWeight.Bold,
                )
                Surface(
                    // This is an informational watch summary, not a second link to
                    // the Connection page listed directly below it.
                    modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
                    color = colors.secondaryContainer,
                    shape = RoundedCornerShape(28.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Surface(shape = CircleShape, color = colors.primary) {
                            Glyph(
                                if (h.connected) R.drawable.i_watch_check else R.drawable.i_watch,
                                null,
                                Modifier.padding(13.dp).size(26.dp),
                                tint = colors.onPrimary,
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                w?.node?.displayName ?: s(R.string.catalogue_no_watch),
                                style = type.titleLarge,
                                color = colors.onSecondaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                listOfNotNull(status, route).joinToString(" · "),
                                style = type.bodyMedium,
                                color = colors.onSecondaryContainer,
                            )
                        }
                    }
                }
                val pages =
                    listOf(
                        SettingsSection.CONNECTION,
                        SettingsSection.LIVE_DATA,
                        SettingsSection.APPEARANCE,
                        SettingsSection.CATALOGUE,
                        SettingsSection.SIGNING,
                        SettingsSection.ABOUT,
                    )
                val summaries =
                    listOf(
                        w?.let { "Wear OS · WFF ${it.profile.maxWff}" }
                            ?: s(R.string.catalogue_connect_hint),
                        s(R.string.live_data_summary),
                        "$theme · $language",
                        stringResource(
                            R.string.settings_catalogue_summary,
                            h.revision,
                            h.faces.size,
                        ),
                        s(R.string.settings_security_summary),
                        listOf("Wearhyst", versionName)
                            .filter { it.isNotBlank() }
                            .joinToString(" "),
                    )
                pages.forEachIndexed { index, dest ->
                    SettingsRow(
                        s(dest.title),
                        dest.icon,
                        index,
                        pages.size,
                        summaries[index],
                        navigate = true,
                    ) {
                        onSection(dest)
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                TopAppBar(
                    title = {
                        Text(
                            if (page == SettingsSection.INSTALLED_APP_INFO)
                                inspectedPackage?.let(h::packageLabel) ?: s(page.title)
                            else s(page.title),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        IconButton({ onSection(page.parent) }) {
                            Glyph(R.drawable.i_arrow_back, R.string.back)
                        }
                    },
                    windowInsets = WindowInsets(0, 0, 0, 0),
                )
                if (page == SettingsSection.INSTALLED_APPS && w != null) {
                    InstalledApps(
                        h,
                        w,
                        appsQuery,
                        { appsQuery = it },
                        appsListState,
                        modifier = Modifier.weight(1f),
                        inspect = { pkg ->
                            inspectedPackage = pkg
                            onSection(SettingsSection.INSTALLED_APP_INFO)
                        },
                    )
                } else if (page == SettingsSection.INSTALLED_APP_INFO && w != null) {
                    InstalledAppInfo(h, w, inspectedPackage, Modifier.weight(1f)) { pkg ->
                        removalRequest = w to setOf(pkg)
                    }
                } else
                    Column(
                        Modifier.fillMaxWidth()
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp)
                            .padding(top = 10.dp, bottom = 30.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        when (page) {
                            SettingsSection.ROOT -> Unit
                            SettingsSection.LIVE_DATA -> LiveDataSettings(h, w)
                            SettingsSection.CONNECTION -> {
                                if (w == null) {
                                    Group(s(R.string.settings_connection))
                                    Text(
                                        s(R.string.catalogue_connect_hint),
                                        Modifier.padding(12.dp),
                                        style = type.bodyMedium,
                                        color = colors.onSurfaceVariant,
                                    )
                                    SettingsRow(
                                        s(R.string.settings_google),
                                        R.drawable.i_watch,
                                        0,
                                        2,
                                        enabled = h.work == null,
                                    ) {
                                        h.connect()
                                    }
                                    SettingsRow(
                                        s(R.string.wireless),
                                        R.drawable.i_sync_problem,
                                        1,
                                        2,
                                        enabled = h.work == null,
                                    ) {
                                        h.showAdb = true
                                    }
                                    if (h.nodes.isNotEmpty()) {
                                        Group(s(R.string.choose))
                                        h.nodes.forEachIndexed { index, node ->
                                            SettingsRow(
                                                node.displayName,
                                                R.drawable.i_watch,
                                                index,
                                                h.nodes.size,
                                                enabled = h.work == null,
                                            ) {
                                                h.connect(node)
                                            }
                                        }
                                    }
                                    if (h.error != 0) {
                                        Text(
                                            s(h.error),
                                            Modifier.padding(12.dp),
                                            style = type.bodyMedium,
                                            color = colors.onSurfaceVariant,
                                        )
                                        h.errorDetail?.takeIf { it.isNotBlank() }?.let { detail ->
                                            Text(
                                                stringResource(R.string.error_detail_label, detail),
                                                Modifier.padding(horizontal = 12.dp),
                                                style = type.bodySmall,
                                                color = colors.error,
                                            )
                                        }
                                    }
                                } else {
                                    Group(s(R.string.watch))
                                    Surface(
                                        shape = RoundedCornerShape(24.dp),
                                        color = colors.surfaceContainer,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(
                                            Modifier.padding(18.dp),
                                            verticalArrangement = Arrangement.spacedBy(7.dp),
                                        ) {
                                            Text(
                                                w.node.displayName,
                                                style = type.titleLarge,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                            Text(
                                                "$status · $route",
                                                color = colors.primary,
                                                style = type.bodyMedium,
                                            )
                                            Text(
                                                "SDK ${w.profile.sdk}  ·  WFF ${w.profile.maxWff}",
                                                color = colors.onSurfaceVariant,
                                            )
                                            if (h.connected)
                                                Text(
                                                    s(
                                                        if (
                                                            "local-countdown-v1" in
                                                                w.profile.runtimeCapabilities
                                                        )
                                                            R.string.settings_runtime_ready
                                                        else R.string.settings_runtime_optional
                                                    ),
                                                    style = type.bodySmall,
                                                    color = colors.onSurfaceVariant,
                                                )
                                            if (!w.wireless && h.connected)
                                                Text(
                                                    stringResource(
                                                        R.string.slots,
                                                        w.free,
                                                        w.free + w.installed.size,
                                                    ),
                                                    style = type.bodyMedium,
                                                    color = colors.onSurfaceVariant,
                                                )
                                        }
                                    }
                                    Group(s(R.string.settings_connection))
                                    SettingsRow(
                                        s(R.string.settings_refresh_connection),
                                        R.drawable.i_refresh,
                                        0,
                                        3,
                                        enabled = h.work == null,
                                    ) {
                                        h.retryConnection()
                                    }
                                    SettingsRow(
                                        s(
                                            if (w.wireless) R.string.settings_switch_google
                                            else R.string.wireless
                                        ),
                                        R.drawable.i_sync_problem,
                                        1,
                                        3,
                                        enabled = h.work == null,
                                    ) {
                                        h.disconnect()
                                        if (w.wireless) h.connect() else h.showAdb = true
                                    }
                                    SettingsRow(
                                        s(R.string.disconnect),
                                        R.drawable.i_close,
                                        2,
                                        3,
                                        enabled = h.work == null,
                                    ) {
                                        h.disconnect()
                                    }
                                    Group(s(R.string.installed_on_watch))
                                    val visiblePackages = w.visibleInstalled()
                                    // Removal remains limited to the current transport's confirmed
                                    // inventory.
                                    SettingsRow(
                                        s(R.string.installed_uninstall_all),
                                        R.drawable.i_delete_sweep,
                                        0,
                                        2,
                                        enabled =
                                            h.connected &&
                                                w.installed.isNotEmpty() &&
                                                h.work == null,
                                        summary =
                                            if (h.connected)
                                                stringResource(
                                                    R.string.settings_installed_count,
                                                    w.installed.size,
                                                )
                                            else s(R.string.settings_not_connected),
                                    ) {
                                        removalRequest = w to w.installed.toSet()
                                    }
                                    SettingsRow(
                                        s(R.string.installed_apps),
                                        R.drawable.i_grid_view,
                                        1,
                                        2,
                                        summary =
                                            if (h.connected)
                                                stringResource(
                                                    R.string.inventory_count,
                                                    visiblePackages.size,
                                                )
                                            else
                                                stringResource(
                                                    R.string.inventory_count,
                                                    visiblePackages.size,
                                                ) + "\n" + s(R.string.inventory_last_seen),
                                        navigate = true,
                                    ) {
                                        onSection(SettingsSection.INSTALLED_APPS)
                                    }
                                }
                            }
                            SettingsSection.INSTALLED_APPS,
                            SettingsSection.INSTALLED_APP_INFO ->
                                Text(
                                    s(R.string.catalogue_installed_requires_watch),
                                    Modifier.padding(12.dp),
                                    style = type.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                )
                            SettingsSection.APPEARANCE -> {
                                Group(s(R.string.appearance))
                                val dynamicSupported = Build.VERSION.SDK_INT >= 31
                                val count = if (dynamicSupported) 3 else 2
                                SettingsRow(
                                    s(R.string.theme),
                                    themeIcons.getOrElse(h.theme) { themeIcons.first() },
                                    0,
                                    count,
                                    theme,
                                    navigate = true,
                                ) {
                                    dialog = 1
                                }
                                if (dynamicSupported)
                                    SettingsRow(
                                        s(R.string.dynamic),
                                        R.drawable.i_palette,
                                        1,
                                        count,
                                        toggleState = h.dynamic,
                                        tail = {
                                            Switch(checked = h.dynamic, onCheckedChange = null)
                                        },
                                    ) {
                                        h.appearance(h.theme, !h.dynamic)
                                    }
                                SettingsRow(
                                    s(R.string.language),
                                    R.drawable.i_language,
                                    count - 1,
                                    count,
                                    language,
                                    navigate = true,
                                ) {
                                    if (
                                        Build.VERSION.SDK_INT < 33 ||
                                            runCatching {
                                                ctx.startActivity(
                                                    Intent(
                                                        SystemSettings.ACTION_APP_LOCALE_SETTINGS,
                                                        Uri.parse("package:${ctx.packageName}"),
                                                    )
                                                )
                                            }
                                                .isFailure
                                    )
                                        dialog = 2
                                }
                                Spacer(Modifier.height(12.dp))
                                Group(s(R.string.smooth_motion_group))
                                val smoothEnabled = h.work == null && !h.economyBuild
                                SettingsRow(
                                    s(R.string.smooth_motion_title),
                                    R.drawable.i_auto_awesome,
                                    0,
                                    2,
                                    summary = s(
                                        if (h.economyBuild) R.string.smooth_motion_economy_summary
                                        else R.string.smooth_motion_summary
                                    ),
                                    summaryMaxLines = 5,
                                    enabled = smoothEnabled,
                                    toggleState = h.smoothMotion,
                                    tail = {
                                        Switch(
                                            checked = h.smoothMotion,
                                            onCheckedChange = null,
                                            enabled = smoothEnabled,
                                        )
                                    },
                                ) {
                                    h.updateSmoothMotion(!h.smoothMotion)
                                }
                                SettingsRow(
                                    s(R.string.economy_build_title),
                                    R.drawable.i_battery_full,
                                    1,
                                    2,
                                    summary = s(R.string.economy_build_summary),
                                    summaryMaxLines = 5,
                                    enabled = h.work == null,
                                    toggleState = h.economyBuild,
                                    tail = {
                                        Switch(
                                            checked = h.economyBuild,
                                            onCheckedChange = null,
                                            enabled = h.work == null,
                                        )
                                    },
                                ) {
                                    h.updateEconomyBuild(!h.economyBuild)
                                }
                            }
                            SettingsSection.CATALOGUE -> {
                                Group(s(R.string.settings_catalogue))
                                Surface(
                                    shape = ListItemDefaults.segmentedShapes(0, 2).shape,
                                    color = colors.surfaceContainer,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        Modifier.padding(18.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            stringResource(
                                                R.string.settings_catalogue_summary,
                                                h.revision,
                                                h.faces.size,
                                            ),
                                            style = type.titleMedium,
                                        )
                                        Text(
                                            s(R.string.settings_catalogue_explainer),
                                            color = colors.onSurfaceVariant,
                                            style = type.bodyMedium,
                                        )
                                    }
                                }
                                SettingsRow(
                                    s(R.string.settings_check_updates),
                                    R.drawable.i_refresh,
                                    1,
                                    2,
                                    enabled = h.work == null && !h.checkingUpdate,
                                    tail =
                                        if (h.checkingUpdate) {
                                            {
                                                CircularProgressIndicator(
                                                    Modifier.size(22.dp),
                                                    strokeWidth = 2.dp,
                                                )
                                            }
                                        } else null,
                                ) {
                                    h.requestCatalogueCheck()
                                }
                            }
                            SettingsSection.SIGNING -> {
                                Group(s(R.string.key))
                                SettingsRow(
                                    s(R.string.backup),
                                    R.drawable.i_file_upload,
                                    0,
                                    2,
                                    enabled = h.fingerprint.isNotEmpty() && h.work == null,
                                ) {
                                    save.launch("Wearhyst.whk")
                                }
                                SettingsRow(
                                    s(R.string.restore),
                                    R.drawable.i_file_download,
                                    1,
                                    2,
                                    enabled = h.work == null,
                                ) {
                                    load.launch(arrayOf("*/*"))
                                }
                                Text(
                                    s(R.string.key_info),
                                    Modifier.padding(12.dp),
                                    style = type.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                )
                                if (h.fingerprint.isNotEmpty())
                                    Text(
                                        "SHA-256  " + h.fingerprint,
                                        Modifier.padding(horizontal = 12.dp),
                                        style = type.labelSmall,
                                        color = colors.onSurfaceVariant,
                                    )
                            }
                            SettingsSection.ABOUT -> {
                                Surface(
                                    shape = RoundedCornerShape(28.dp),
                                    color = colors.secondaryContainer,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        Modifier.padding(22.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Glyph(
                                            R.drawable.mark,
                                            null,
                                            Modifier.size(48.dp),
                                            tint = colors.onSecondaryContainer,
                                        )
                                        Text(
                                            "Wearhyst $versionName",
                                            style = type.headlineSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.onSecondaryContainer,
                                        )
                                        Text(
                                            stringResource(R.string.about, h.revision),
                                            color = colors.onSecondaryContainer,
                                        )
                                    }
                                }
                                Group(s(R.string.settings_licenses))
                                Text(
                                    s(R.string.settings_license_details),
                                    Modifier.padding(12.dp),
                                    style = type.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                    }
            }
        }
    }
    when (dialog) {
        1 ->
            Mini(s(R.string.theme), { dialog = 0 }) {
                themes.forEachIndexed { index, value ->
                    Option(value, themeIcons[index], h.theme == index) {
                        dialog = 0
                        h.appearance(index, h.dynamic)
                    }
                }
            }
        2 ->
            Mini(s(R.string.language), { dialog = 0 }) {
                languages.forEachIndexed { index, value ->
                    Option(
                        value,
                        R.drawable.i_language,
                        AppCompatDelegate.getApplicationLocales().get(0)?.language.orEmpty() ==
                            codes[index],
                    ) {
                        dialog = 0
                        AppCompatDelegate.setApplicationLocales(
                            LocaleListCompat.forLanguageTags(codes[index])
                        )
                    }
                }
            }
    }
    removalRequest?.let { (target, packages) ->
        val enabled =
            h.connected &&
                w != null &&
                w.node.id == target.node.id &&
                w.wireless == target.wireless &&
                h.work == null &&
                packages.all { it in w.installed } &&
                (w.wireless ||
                    w.protocol >= 2 && packages.size == 1 ||
                    packages == w.installed.toSet())
        AlertDialog(
            onDismissRequest = { removalRequest = null },
            title = {
                Text(
                    s(
                        if (packages.size == 1) R.string.inventory_remove_one
                        else R.string.delete_all
                    )
                )
            },
            text = {
                Column(
                    Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Text(
                        stringResource(
                            R.string.confirm_delete,
                            packages.size,
                            target.node.displayName,
                        )
                    )
                    packages.sorted().forEach { pkg ->
                        Text(h.packageLabel(pkg) + " · " + pkg, style = type.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    {
                        removalRequest = null
                        h.remove(target, packages)
                    },
                    enabled = enabled,
                ) {
                    Text(s(R.string.delete), color = colors.error)
                }
            },
            dismissButton = { TextButton({ removalRequest = null }) { Text(s(R.string.cancel)) } },
        )
    }
    file?.let { uri ->
        val pass = remember { TextFieldState() }
        val title = s(if (exporting) R.string.backup else R.string.restore)
        AlertDialog(
            onDismissRequest = {
                pass.clearText()
                file = null
            },
            title = { Text(title) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(s(if (exporting) R.string.backup_hint else R.string.restore_hint))
                    OutlinedSecureTextField(pass, label = { Text(s(R.string.password)) })
                }
            },
            confirmButton = {
                Button(
                    {
                        h.keyFile(uri, exporting, CharArray(pass.text.length) { pass.text[it] })
                        pass.clearText()
                        file = null
                    },
                    enabled = pass.text.length in 12..256,
                ) {
                    Text(title)
                }
            },
            dismissButton = {
                TextButton({
                    pass.clearText()
                    file = null
                }) {
                    Text(s(R.string.cancel))
                }
            },
        )
    }
}
