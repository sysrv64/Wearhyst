// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package studio.sysrv.wearhyst

import android.os.*
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.core.view.WindowCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import studio.sysrv.awa.*
import studio.sysrv.awa.Design
import studio.sysrv.wearos.toolkit.Fidelity

class MainActivity : AppCompatActivity() {
    private lateinit var state: Home

    override fun onResume() {
        super.onResume()
        if (::state.isInitialized) state.resume()
    }

    override fun onPause() {
        if (::state.isInitialized) state.pause()
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.isNavigationBarContrastEnforced = false
        setContent {
            val ctx = LocalContext.current
            val completion = remember(ctx) { GuideCompletion(ctx) }
            var guideCompleted by remember { mutableStateOf(completion.completed) }
            // Do not create or start the catalogue/connection model before the
            // guide is completed. A restored task cannot reveal the normal UI
            // underneath an unfinished guide.
            val h: Home? = if (guideCompleted) viewModel() else null
            if (h != null) state = h
            LaunchedEffect(h) {
                if (h != null) {
                    h.start()
                    if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
                        h.resume()
                }
            }
            val appearance = remember(ctx) { ctx.getSharedPreferences("preferences", MODE_PRIVATE) }
            val theme = h?.theme ?: appearance.getInt("theme", 0)
            val dynamic = h?.dynamic ?: appearance.getBoolean("dynamic", true)
            val dark = if (theme == 0) isSystemInDarkTheme() else theme == 2
            val colors =
                remember(dark, dynamic, LocalConfiguration.current) {
                    if (Build.VERSION.SDK_INT >= 31 && dynamic) {
                        if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
                    } else if (dark)
                        darkColorScheme(
                            primary = Color(0xff86d7b6),
                            onPrimary = Color(0xff003829),
                            primaryContainer = Color(0xff00513c),
                            onPrimaryContainer = Color(0xffa4f4d1),
                            surface = Color(0xff101512),
                            surfaceContainer = Color(0xff1c2421),
                            surfaceContainerHigh = Color(0xff26302b),
                            secondaryContainer = Color(0xff344c41),
                            onSecondaryContainer = Color(0xffd4ebdf),
                        )
                    else
                        lightColorScheme(
                            primary = Color(0xff006c50),
                            primaryContainer = Color(0xffa4f4d1),
                            onPrimaryContainer = Color(0xff003829),
                            surface = Color(0xfff5faf6),
                            surfaceContainer = Color(0xffe8efea),
                            surfaceContainerHigh = Color(0xffe0e9e3),
                            secondaryContainer = Color(0xffd2ebde),
                            onSecondaryContainer = Color(0xff15372b),
                        )
                }
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            MaterialExpressiveTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize()) {
                    Box(
                        Modifier.fillMaxSize()
                            .windowInsetsPadding(
                                WindowInsets.safeDrawing.only(
                                    WindowInsetsSides.Horizontal + WindowInsetsSides.Top
                                )
                            )
                    ) {
                        if (h == null) {
                            FirstRunGuide(completion) { guideCompleted = true }
                        } else {
                            val mainState = rememberSaveableStateHolder()
                            val navigationEpoch = h.navigationEpoch
                            var previousEpoch by rememberSaveable {
                                mutableLongStateOf(navigationEpoch)
                            }
                            LaunchedEffect(navigationEpoch) {
                                if (previousEpoch != navigationEpoch) {
                                    mainState.removeState("main-$previousEpoch")
                                    previousEpoch = navigationEpoch
                                }
                            }
                            // Keep the authenticated last-watch screen when a transport
                            // disappears; only an explicit forget/switch returns to the gate.
                            AnimatedContent(
                                targetState = h.watchScreen,
                                modifier = Modifier.fillMaxSize(),
                                transitionSpec = {
                                    fadeIn(tween(200)).togetherWith(fadeOut(tween(130)))
                                },
                                label = "watch-screen",
                            ) { page ->
                                if (page == WatchScreen.CATALOGUE) {
                                    // A verified catalogue does not require a watch.
                                    // Keep the nullable, authenticated device profile;
                                    // never invent a profile just to allow browsing.
                                    mainState.SaveableStateProvider("main-$navigationEpoch") {
                                        Main(h, h.watch)
                                    }
                                } else Gate(h)
                            }
                            if (h.showAdb) WirelessDialog(h)
                            Status(h)
                        }
                    }
                }
            }
        }
    }
}

val colors
    @Composable get() = MaterialTheme.colorScheme
val type
    @Composable get() = MaterialTheme.typography

@Composable fun s(id: Int) = stringResource(id)

@Composable
fun Glyph(
    id: Int,
    label: Int? = null,
    mod: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    Icon(painterResource(id), label?.let { s(it) }, mod, tint)
}

@Composable
fun Group(title: String) {
    Text(
        title,
        Modifier.padding(start = 12.dp, top = 18.dp, bottom = 8.dp),
        style = type.titleSmall,
        color = colors.primary,
    )
}

@Composable
fun Mini(title: String, dismiss: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = dismiss) {
        Surface(
            shape = RoundedCornerShape(32.dp),
            color = colors.surfaceContainerHigh,
            modifier = Modifier.widthIn(max = 390.dp),
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    title,
                    Modifier.padding(10.dp),
                    style = type.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                body()
            }
        }
    }
}

@Composable
fun Option(text: String, icon: Int, active: Boolean = false, click: () -> Unit) {
    ListItem(
        onClick = click,
        modifier = Modifier.clip(RoundedCornerShape(18.dp)),
        leadingContent = { Glyph(icon) },
        trailingContent = { if (active) Glyph(R.drawable.i_check) },
        colors =
            ListItemDefaults.colors(
                containerColor = if (active) colors.primaryContainer else Color.Transparent
            ),
    ) {
        Text(text)
    }
}

@Composable
private fun Gate(h: Home) {
    // First-run catalogue loading is independent of pairing. A missing or
    // unverified catalogue is the only reason to stay on this entry screen.
    Column(
        Modifier.fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(30.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(shape = RoundedCornerShape(38.dp), color = colors.primaryContainer) {
            Glyph(R.drawable.i_watch, null, Modifier.padding(26.dp).size(60.dp))
        }
        Spacer(Modifier.height(28.dp))
        Text("Wearhyst", style = type.displaySmall, fontWeight = FontWeight.Bold)
        Text(
            s(R.string.settings_catalogue_explainer),
            Modifier.padding(vertical = 14.dp),
            style = type.bodyLarge,
            textAlign = TextAlign.Center,
            color = colors.onSurfaceVariant,
        )
        if (h.work == null) {
            if (h.error != 0) {
                Text(
                    s(h.error),
                    Modifier.padding(vertical = 8.dp),
                    style = type.bodyMedium,
                    textAlign = TextAlign.Center,
                    color = colors.error,
                )
                h.errorDetail?.takeIf { it.isNotBlank() }?.let { detail ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = colors.errorContainer.copy(alpha = 0.6f),
                        modifier = Modifier.padding(bottom = 12.dp).testTag("gate-error-detail"),
                    ) {
                        Text(
                            stringResource(R.string.error_detail_label, detail),
                            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            style = type.bodySmall,
                            textAlign = TextAlign.Center,
                            color = colors.onErrorContainer,
                        )
                    }
                }
            }
            Button(onClick = h::loadCatalogue, modifier = Modifier.heightIn(min = 52.dp)) {
                Glyph(R.drawable.i_refresh)
                Spacer(Modifier.width(6.dp))
                Text(s(R.string.retry))
            }
        }
    }
}

@Composable
private fun Status(h: Home) {
    val w = h.work
    val plan = h.plan
    val r = h.release
    when {
        w != null -> {
            val value by animateFloatAsState(w.fraction.coerceIn(0f, 1f), tween(160))
            Dialog(onDismissRequest = {}) {
                Surface(shape = RoundedCornerShape(32.dp), color = colors.surfaceContainerHigh) {
                    Column(
                        Modifier.padding(26.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        // Fixed phase/name/percentage tracks prevent progress dialogs
                        // from changing their measured height at every pipeline step.
                        Text(
                            s(w.title),
                            style = type.titleLarge,
                            minLines = 2,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            w.name.ifBlank { " " },
                            color = colors.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (w.fraction < 0f) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                        else LinearWavyProgressIndicator({ value }, Modifier.fillMaxWidth())
                        Text(
                            if (w.fraction < 0f) " " else "${(value*100).toInt()}%",
                            Modifier.align(Alignment.End),
                            style = type.labelLarge,
                        )
                    }
                }
            }
        }
        h.pendingReinstall != null -> {
            val pending = requireNotNull(h.pendingReinstall)
            AlertDialog(
                onDismissRequest = h::cancelReinstall,
                title = { Text(s(R.string.reinstall_conflict_title)) },
                text = {
                    Text(
                        stringResource(
                            R.string.reinstall_conflict_body,
                            pending.design.entry.name,
                            pending.token.pkg,
                        )
                    )
                },
                confirmButton = {
                    Button(
                        { h.confirmReinstall(pending) },
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = colors.error,
                                contentColor = colors.onError,
                            ),
                    ) {
                        Text(s(R.string.reinstall_confirm))
                    }
                },
                dismissButton = { TextButton(h::cancelReinstall) { Text(s(R.string.cancel)) } },
            )
        }
        h.reinstallReport != null -> {
            val report = requireNotNull(h.reinstallReport)
            val message =
                when (report.result) {
                    ReinstallOutcome.INSTALLED -> R.string.reinstall_done
                    ReinstallOutcome.UNCHANGED -> R.string.reinstall_unchanged
                    ReinstallOutcome.REMOVED_INSTALL_FAILED -> R.string.reinstall_partial
                    ReinstallOutcome.RESTORED_APK -> R.string.reinstall_restored_apk
                    ReinstallOutcome.UNKNOWN -> R.string.reinstall_unknown
                }
            AlertDialog(
                onDismissRequest = { h.reinstallReport = null },
                title = { Text(report.name) },
                text = { Text(s(message)) },
                confirmButton = {
                    TextButton({ h.reinstallReport = null }) { Text(s(R.string.ok)) }
                },
            )
        }
        plan != null && plan.watch.wireless ->
            AlertDialog(
                onDismissRequest = { h.plan = null },
                title = { Text(stringResource(R.string.adapted, plan.watch.profile.maxWff)) },
                text = {
                    Text(
                        plan.designs
                            .filter { it.target(plan.watch.profile)?.fidelity == Fidelity.DEGRADED }
                            .joinToString { it.entry.name } + "\n\n" + s(R.string.changes)
                    )
                },
                confirmButton = { Button({ h.confirm(plan) }) { Text(s(R.string.next)) } },
                dismissButton = { TextButton({ h.plan = null }) { Text(s(R.string.cancel)) } },
            )
        plan != null ->
            Mini(s(R.string.replace), { h.plan = null }) {
                Text(
                    stringResource(R.string.replace_body, plan.designs.single().entry.name),
                    Modifier.padding(10.dp),
                )
                plan.watch.installed.forEach { pkg ->
                    Option(h.packageLabel(pkg), R.drawable.i_watch) {
                        h.confirm(plan.copy(replace = pkg))
                    }
                }
            }
        h.removalOutcome != null -> {
            val result = requireNotNull(h.removalOutcome)
            AlertDialog(
                onDismissRequest = { h.removalOutcome = null },
                title = {
                    Text(
                        s(
                            if (result.ok) R.string.inventory_removed
                            else R.string.inventory_remove_incomplete
                        )
                    )
                },
                text = {
                    Text(
                        if (result.ok)
                            stringResource(R.string.inventory_removed_count, result.requested)
                        else
                            stringResource(R.string.inventory_remaining, result.remaining) +
                                "\n" +
                                result.failedPackages.joinToString("\n") { h.packageLabel(it) }
                    )
                },
                confirmButton = {
                    TextButton({ h.removalOutcome = null }) { Text(s(R.string.ok)) }
                },
            )
        }
        h.completed > 0 ->
            AlertDialog(
                onDismissRequest = { h.completed = 0 },
                icon = { Glyph(R.drawable.i_watch_check) },
                title = { Text(stringResource(R.string.done, h.completed)) },
                text = { Text(s(R.string.picker)) },
                confirmButton = { TextButton({ h.completed = 0 }) { Text(s(R.string.ok)) } },
            )
        h.catalogueReady && h.error != 0 -> {
            val retryRelease = h.failedRelease
            AlertDialog(
                onDismissRequest = h::dismissError,
                title = { Text(s(h.error)) },
                text = {
                    val detail = h.errorDetail?.takeIf { it.isNotBlank() }
                    if (detail != null) {
                        Text(stringResource(R.string.error_detail_label, detail))
                    }
                },
                confirmButton = {
                    if (retryRelease != null) {
                        Button({ h.update(retryRelease) }) { Text(s(R.string.retry)) }
                    } else {
                        TextButton(h::dismissError) { Text(s(R.string.ok)) }
                    }
                },
                dismissButton =
                    if (retryRelease != null) {
                        { TextButton(h::dismissError) { Text(s(R.string.cancel)) } }
                    } else null,
            )
        }
        r != null ->
            AlertDialog(
                onDismissRequest = { h.release = null },
                title = { Text(s(R.string.new_faces)) },
                text = {
                    Text(stringResource(R.string.release, r.tag, (r.size + 1048575) / 1048576))
                },
                confirmButton = { Button({ h.update(r) }) { Text(s(R.string.update)) } },
                dismissButton = { TextButton({ h.release = null }) { Text(s(R.string.later)) } },
            )
    }
}

@Composable
internal fun Main(h: Home, w: Watch?) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val filter = h.catalogueFilter
    val style = h.catalogueStyle
    val styleScroll = rememberScrollState()
    var catalogueQuery by rememberSaveable { mutableStateOf("") }
    var connectionPanel by rememberSaveable { mutableStateOf(false) }
    // IDs remain restorable even when the catalogue metadata objects are rebuilt.
    var detailsId by rememberSaveable { mutableStateOf<String?>(null) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    val details = h.faces.firstOrNull { it.id == detailsId }
    val edit = h.faces.firstOrNull { it.id == editId && w != null }
    val settings = rememberScrollState()
    var settingsSection by rememberSaveable { mutableStateOf(SettingsSection.ROOT) }
    val selecting = w != null && h.selected.isNotEmpty()
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    LaunchedEffect(h.faces, detailsId, editId, w) {
        if (detailsId != null && details == null) detailsId = null
        if (editId != null && edit == null) editId = null
    }
    LaunchedEffect(h.nodes, w, tab) {
        if (tab == 0 && w == null && h.nodes.isNotEmpty()) connectionPanel = true
    }
    BackHandler(
        edit == null && details == null && (selecting || tab == 1 || catalogueQuery.isNotBlank())
    ) {
        when {
            tab == 1 && settingsSection != SettingsSection.ROOT ->
                settingsSection = settingsSection.parent
            selecting -> h.selected = emptySet()
            tab == 0 && catalogueQuery.isNotBlank() -> catalogueQuery = ""
            else -> tab = 0
        }
    }
    Box(Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = tab,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                val forward = targetState > initialState
                (slideInHorizontally(tween(230)) { if (forward) it / 8 else -it / 8 } +
                        fadeIn(tween(180)))
                    .togetherWith(
                        slideOutHorizontally(tween(180)) { if (forward) -it / 8 else it / 8 } +
                            fadeOut(tween(130))
                    )
            },
            label = "main-tab",
        ) { page ->
            if (page == 0)
                key(filter, style) {
                    LibraryGrid(
                        h,
                        w,
                        filter,
                        style,
                        styleScroll,
                        catalogueQuery,
                        { catalogueQuery = it },
                        h::selectCatalogueFilter,
                        h::selectCatalogueStyle,
                        onConnect = { connectionPanel = true },
                    ) {
                        detailsId = it.id
                    }
                }
            else SettingsPages(h, w, settings, settingsSection) { settingsSection = it }
        }
        // Keep the dock at a stable position; its existing pill morph handles selection.
        AnimatedVisibility(
            !imeVisible && (tab == 0 || settingsSection == SettingsSection.ROOT),
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(tween(180)) + slideInVertically(tween(210)) { it / 3 },
            exit = fadeOut(tween(140)) + slideOutVertically(tween(180)) { it / 3 },
        ) {
            CatalogueSelectionDock(
                selecting = selecting && tab == 0,
                connected = h.connected,
                paused = h.installationPaused,
                tab = tab,
                modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
                onTab = {
                    if (tab != it) {
                        tab = it
                        settingsSection = SettingsSection.ROOT
                    }
                },
                onClear = { h.selected = emptySet() },
                onAction = { if (h.connected) h.prepare() else h.retryConnection() },
            )
        }
        // Pass the design as AnimatedContent state so exit composition never
        // dereferences a null edit ID mid-animation.
        AnimatedContent(
            targetState = edit,
            contentKey = { it?.id },
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                if (targetState != null)
                    (slideInHorizontally(tween(240)) { it } + fadeIn(tween(180))).togetherWith(
                        ExitTransition.None
                    )
                else
                    EnterTransition.None.togetherWith(
                        slideOutHorizontally(tween(200)) { it } + fadeOut(tween(150))
                    )
            },
            label = "face-editor",
        ) { design ->
            if (design != null && w != null) {
                var gesture by remember { mutableFloatStateOf(0f) }
                val progress by
                    animateFloatAsState(
                        gesture,
                        if (gesture == 0f) spring(dampingRatio = .9f, stiffness = 580f) else snap(),
                        label = "editor-back",
                    )
                PredictiveBackHandler(edit != null) { events ->
                    try {
                        events.collect { gesture = it.progress }
                        editId = null
                    } catch (e: CancellationException) {
                        gesture = 0f
                    }
                }
                Surface(
                    Modifier.fillMaxSize()
                        .graphicsLayer {
                            translationX = size.width * .32f * progress
                            scaleY = 1f - .06f * progress
                            shape = RoundedCornerShape((progress * 30).dp)
                            clip = progress > 0f
                        }
                        .pointerInput(Unit) {
                            // The screen owns taps even on empty spaces; do not leak
                            // touches through the editor to the moving tab dock.
                            awaitPointerEventScope { while (true) awaitPointerEvent() }
                        }
                ) {
                    Editor(h, design, w) { editId = null }
                }
            }
        }
    }
    if (connectionPanel) WatchConnectionPanel(h, { connectionPanel = false })
    details?.let { face ->
        val sheet =
            rememberBottomSheetState(
                SheetValue.Hidden,
                setOf(SheetValue.Hidden, SheetValue.Expanded),
            )
        val sheetScope = rememberCoroutineScope()
        var opening by remember(face.id) { mutableStateOf(false) }
        fun leaveSheet(action: () -> Unit) {
            if (opening) return
            opening = true
            sheetScope.launch {
                try {
                    sheet.hide()
                    if (detailsId == face.id) {
                        detailsId = null
                        action()
                    }
                } finally {
                    opening = false
                }
            }
        }
        ModalBottomSheet(
            onDismissRequest = { detailsId = null },
            sheetState = sheet,
            shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
        ) {
            FaceDetails(
                h = h,
                face = face,
                w = w,
                canOpenEditor = !opening,
                connect = { leaveSheet { connectionPanel = true } },
                install = {
                    leaveSheet {
                        if (h.connected && h.work == null) {
                            h.selected = setOf(face.id)
                            h.prepare()
                        }
                    }
                },
                select = { leaveSheet { h.selected = h.selected + face.id } },
                edit = { leaveSheet { editId = face.id } },
            )
        }
    }
}

/**
 * Both controls occupy the same resting dock footprint. The grid keeps its original content
 * padding/scroll anchor while the chrome changes.
 */
@Composable
internal fun CatalogueSelectionDock(
    selecting: Boolean,
    connected: Boolean,
    tab: Int,
    modifier: Modifier = Modifier,
    onTab: (Int) -> Unit,
    onClear: () -> Unit,
    onAction: () -> Unit,
    paused: Boolean = false,
) {
    AnimatedContent(
        targetState = selecting,
        modifier = modifier.height(64.dp).testTag("catalogue-dock"),
        contentAlignment = Alignment.Center,
        transitionSpec = {
            (fadeIn(tween(180, delayMillis = 35)) +
                    slideInVertically(tween(220, easing = FastOutSlowInEasing)) { it / 5 })
                .togetherWith(
                    fadeOut(tween(120)) +
                        slideOutVertically(tween(160, easing = FastOutSlowInEasing)) { it / 6 }
                )
                .using(null)
        },
        label = "catalogue-selection-dock",
    ) { active ->
        Box(
            Modifier.fillMaxWidth()
                .height(64.dp)
                .then(if (active != selecting) Modifier.clearAndSetSemantics {} else Modifier)
        ) {
            if (!active) {
                Dock(tab, Modifier.align(Alignment.Center)) { if (!selecting) onTab(it) }
            } else {
                Row(
                    Modifier.fillMaxWidth().align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    FilledTonalIconButton(
                        { if (selecting) onClear() },
                        Modifier.size(56.dp),
                        enabled = selecting,
                    ) {
                        Glyph(R.drawable.i_close, R.string.clear)
                    }
                    val actionLabel =
                        s(
                            if (connected && paused) R.string.resume_install
                            else if (connected) R.string.next else R.string.retry
                        )
                    ExtendedFloatingActionButton(
                        onClick = { if (selecting) onAction() },
                        // AnimatedContent has independent semantic subtree(s);
                        // the button must always expose one current action label.
                        modifier =
                            Modifier.weight(1f).semantics { contentDescription = actionLabel },
                        icon = {
                            AnimatedContent(
                                connected,
                                transitionSpec = {
                                    fadeIn(tween(140)).togetherWith(fadeOut(tween(100)))
                                },
                                label = "selection-action-icon",
                            ) { online ->
                                Glyph(
                                    if (online) R.drawable.i_arrow_forward else R.drawable.i_refresh
                                )
                            }
                        },
                        text = {
                            AnimatedContent(
                                actionLabel,
                                modifier = Modifier.clearAndSetSemantics {},
                                transitionSpec = {
                                    fadeIn(tween(140)).togetherWith(fadeOut(tween(100)))
                                },
                                label = "selection-action-text",
                            ) { label ->
                                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun CatalogueSelectionTitle(count: Int) {
    AnimatedContent(
        targetState = count,
        modifier = Modifier.fillMaxWidth().testTag("catalogue-title"),
        transitionSpec = {
            val direction = if (targetState > initialState) 1 else -1
            (fadeIn(tween(170, delayMillis = 25)) +
                    slideInVertically(tween(200, easing = FastOutSlowInEasing)) {
                        direction * it / 5
                    })
                .togetherWith(
                    fadeOut(tween(110)) +
                        slideOutVertically(tween(150, easing = FastOutSlowInEasing)) {
                            -direction * it / 5
                        }
                )
                .using(null)
        },
        label = "catalogue-selection-title",
    ) { value ->
        Text(
            if (value > 0) stringResource(R.string.selection, value) else "Wearhyst",
            modifier = if (value != count) Modifier.clearAndSetSemantics {} else Modifier,
            style = type.displaySmall,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-1).sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun Dock(tab: Int, mod: Modifier, select: (Int) -> Unit) {
    val offset by animateDpAsState((tab * 82).dp, spring(dampingRatio = .9f, stiffness = 650f))
    Surface(mod, shape = CircleShape, color = colors.surfaceContainerHigh, shadowElevation = 7.dp) {
        Box(Modifier.padding(6.dp)) {
            Box(
                Modifier.offset { IntOffset(offset.roundToPx(), 0) }
                    .size(82.dp, 52.dp)
                    .background(colors.primary, CircleShape)
            )
            Row {
                listOf(R.drawable.i_grid_view, R.drawable.i_settings).forEachIndexed { i, id ->
                    val label = s(if (i == 0) R.string.library else R.string.settings)
                    val tint by
                        animateColorAsState(
                            if (i == tab) colors.onPrimary else colors.onSurfaceVariant,
                            tween(150),
                        )
                    Box(
                        Modifier.size(82.dp, 52.dp)
                            .clip(CircleShape)
                            .selectable(i == tab, role = Role.Tab) { select(i) }
                            .semantics { contentDescription = label },
                        contentAlignment = Alignment.Center,
                    ) {
                        Glyph(id, null, Modifier.size(26.dp), tint)
                    }
                }
            }
        }
    }
}

private data class FacePreviewState(val bitmap: ImageBitmap?, val loading: Boolean)

@Composable
fun FaceImage(h: Home, f: Design, mod: Modifier) {
    // Reset on an authenticated revision change, not a transient recomposition.
    key(f.id, h.revision) {
        val cached = h.cachedPreview(f.id)
        val preview by
            produceState(FacePreviewState(cached, cached == null), f.id, h.revision) {
                if (value.loading) value = FacePreviewState(h.preview(f.id), false)
            }
        Box(
            mod.aspectRatio(1f).clip(CircleShape).background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            when {
                preview.bitmap != null ->
                    Image(requireNotNull(preview.bitmap), null, Modifier.fillMaxSize())
                preview.loading -> CircularProgressIndicator(Modifier.size(22.dp))
                else -> Glyph(R.drawable.i_watch, null, Modifier.size(30.dp), Color.LightGray)
            }
        }
    }
}

@Composable
private fun connectionLabel(h: Home): String =
    s(
        when (h.connection) {
            ConnectionStatus.ONLINE -> R.string.settings_connected
            ConnectionStatus.OFFLINE -> R.string.settings_not_connected
            ConnectionStatus.CONNECTING -> R.string.connecting
            ConnectionStatus.RECONNECTING -> R.string.reconnecting
        }
    )

@Composable
private fun WatchStatusBadge(h: Home, w: Watch?, modifier: Modifier = Modifier) {
    val status = connectionLabel(h)
    val tint by
        animateColorAsState(
            if (h.connected) colors.primaryContainer else colors.surfaceContainerHigh,
            tween(180),
            label = "watch-badge-container",
        )
    val foreground by
        animateColorAsState(
            if (h.connected) colors.onPrimaryContainer else colors.onSurfaceVariant,
            tween(180),
            label = "watch-badge-text",
        )
    Surface(
        modifier.semantics(mergeDescendants = true) { stateDescription = status },
        shape = CircleShape,
        color = tint,
        contentColor = foreground,
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Glyph(
                if (h.connected) R.drawable.i_watch_check else R.drawable.i_watch,
                null,
                Modifier.size(16.dp),
            )
            Text(
                w?.node?.displayName ?: s(R.string.catalogue_no_watch),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = type.labelLarge,
            )
        }
    }
}

/** A single inline line, no giant tertiary-color warning or duplicate settings shortcut. */
@Composable
private fun CatalogueConnectionStatus(
    h: Home,
    w: Watch?,
    selecting: Boolean,
    onConnect: () -> Unit,
) {
    val reconnecting =
        h.connection == ConnectionStatus.RECONNECTING || h.connection == ConnectionStatus.CONNECTING
    val label =
        when {
            h.installationPaused ->
                h.installationProgress?.let {
                    stringResource(R.string.resume_progress, it.first, it.second)
                } ?: s(R.string.resume_paused)
            reconnecting ->
                s(
                    if (h.connection == ConnectionStatus.CONNECTING) R.string.connecting
                    else R.string.reconnecting
                )
            w == null -> s(R.string.catalogue_connect_hint)
            !h.connected -> s(R.string.offline_browse_short)
            selecting && w.wireless -> "ADB  ·  WFF ${w.profile.maxWff}"
            !w.wireless -> stringResource(R.string.slots, w.free, w.free + w.installed.size)
            else -> stringResource(R.string.inventory_count, w.visibleInstalled().size)
        }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AnimatedContent(
            targetState = label,
            modifier = Modifier.weight(1f),
            transitionSpec = { fadeIn(tween(160)).togetherWith(fadeOut(tween(110))) },
            label = "catalogue-status",
        ) { value ->
            Text(value, color = colors.onSurfaceVariant, style = type.bodyMedium)
        }
        // Stable reserved space on both sides of a transition. Offline access
        // remains available without covering the catalogue or shifting its rows.
        if (w == null && !reconnecting) {
            TextButton(onClick = onConnect, enabled = h.work == null) {
                Text(s(R.string.connect))
            }
        } else
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                AnimatedContent(
                    targetState = h.connection,
                    transitionSpec = { fadeIn(tween(150)).togetherWith(fadeOut(tween(100))) },
                    label = "connection-indicator",
                ) { state ->
                    when (state) {
                        ConnectionStatus.ONLINE -> Spacer(Modifier.size(48.dp))
                        ConnectionStatus.CONNECTING,
                        ConnectionStatus.RECONNECTING ->
                            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            }
                        ConnectionStatus.OFFLINE ->
                            IconButton(
                                onClick = h::retryConnection,
                                enabled = h.work == null && !h.connected,
                            ) {
                                Glyph(R.drawable.i_refresh, R.string.retry)
                            }
                    }
                }
            }
    }
}

private fun captureCatalogueViewport(grid: LazyGridState): CatalogueViewport? {
    val index = grid.firstVisibleItemIndex
    val key =
        grid.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key as? String
            ?: return null
    return CatalogueViewport(key, index, grid.firstVisibleItemScrollOffset)
}

@Composable
private fun LibraryGrid(
    h: Home,
    w: Watch?,
    filter: CatalogueFilter,
    style: CatalogueStyle,
    styleScroll: ScrollState,
    query: String,
    onQuery: (String) -> Unit,
    change: (CatalogueFilter) -> Unit,
    changeStyle: (CatalogueStyle) -> Unit,
    onConnect: () -> Unit,
    open: (Design) -> Unit,
) {
    var dialog by remember { mutableStateOf(false) }
    val selecting = w != null && h.selected.isNotEmpty()
    val insets = WindowInsets.navigationBars.asPaddingValues()
    val feedback = LocalHapticFeedback.current
    val searching = query.isNotBlank()
    val focus = LocalFocusManager.current
    val filtered =
        remember(h.faces, filter, style, w, h.catalogueStyles) {
            h.faces.filter {
                filter.includes(
                    it.analog,
                    filter == CatalogueFilter.INSTALLED && w?.contains(it) == true,
                ) && h.matchesCatalogueStyle(style, it.id)
            }
        }
    val visible =
        remember(filtered, query) {
            filtered.filter { catalogueNameMatches(query, it.id, it.entry.name, it.summary) }
        }
    val keys =
        remember(filtered) {
            catalogueItemKeys(
                filtered.filterNot { it.analog }.map { it.id },
                filtered.filter { it.analog }.map { it.id },
            )
        }
    // Search never overwrites a remembered unfiltered position. When the query
    // clears the previous viewport returns, even after a catalogue refresh.
    val browseGrid =
        remember(filter, style) {
            val anchor = h.catalogueViewport(filter, style).resolve(keys)
            LazyGridState(
                firstVisibleItemIndex = anchor.index,
                firstVisibleItemScrollOffset = anchor.offset,
            )
        }
    val searchGrid = remember(filter, style) { LazyGridState() }
    val grid = if (searching) searchGrid else browseGrid
    LaunchedEffect(query) {
        if (searching) searchGrid.requestScrollToItem(0)
    }
    // Saving only settled positions avoids disk writes and jumps for every fling frame.
    // Save the last even if a tab switches or the activity is recreated mid-scroll.
    LaunchedEffect(grid, filter, style, searching) {
        if (searching) return@LaunchedEffect
        snapshotFlow { if (grid.isScrollInProgress) null else captureCatalogueViewport(grid) }
            .filterNotNull()
            .collect { h.saveCatalogueViewport(filter, it, style) }
    }
    DisposableEffect(grid, filter, style, searching) {
        onDispose {
            if (!searching)
                captureCatalogueViewport(grid)?.let { h.saveCatalogueViewport(filter, it, style) }
        }
    }
    val cols = if (LocalConfiguration.current.screenWidthDp >= 540) 3 else 2
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyVerticalGrid(
            GridCells.Fixed(cols),
            Modifier.widthIn(max = 840.dp).fillMaxSize().imePadding().testTag("catalogue-grid"),
            state = grid,
            contentPadding =
                PaddingValues(16.dp, 14.dp, 16.dp, 112.dp + insets.calculateBottomPadding()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = CATALOGUE_HEADER_KEY, span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.padding(horizontal = 6.dp)) {
                    CatalogueSelectionTitle(h.selected.size)
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        FilterChip(
                            selected = filter != CatalogueFilter.ALL,
                            onClick = { dialog = true },
                            label = { Text(s(filter.label)) },
                            leadingIcon = {
                                Glyph(
                                    R.drawable.i_filter_list,
                                    R.string.filter,
                                    Modifier.size(18.dp),
                                )
                            },
                            trailingIcon = {
                                Glyph(R.drawable.i_expand_more, null, Modifier.size(18.dp))
                            },
                        )
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                            WatchStatusBadge(h, w)
                        }
                    }
                    CatalogueConnectionStatus(h, w, selecting, onConnect)
                    if (filter == CatalogueFilter.INSTALLED && w?.wireless == false)
                        Text(
                            s(R.string.inventory_push_scope),
                            style = type.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    if (w?.profile?.sdk == 34)
                        Text(s(R.string.legacy), style = type.bodySmall, color = colors.primary)
                    CatalogueStyleChips(
                        style,
                        styleScroll,
                        changeStyle,
                        Modifier.padding(top = 6.dp),
                        chips = h.catalogueStyles,
                    )
                    CatalogueSearchField(
                        query,
                        onQuery,
                        { focus.clearFocus() },
                        Modifier.padding(top = 6.dp),
                    )
                    Text(
                        stringResource(R.string.catalogue_result_count, visible.size),
                        Modifier.padding(start = 2.dp, top = 10.dp),
                        style = type.labelMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            if (visible.isEmpty())
                item(key = CATALOGUE_EMPTY_KEY, span = { GridItemSpan(maxLineSpan) }) {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            s(
                                when {
                                    filter == CatalogueFilter.INSTALLED && w == null ->
                                        R.string.catalogue_installed_requires_watch
                                    !searching &&
                                        filter == CatalogueFilter.INSTALLED &&
                                        style == CatalogueStyle.ALL -> R.string.empty
                                    else -> R.string.style_empty
                                }
                            ),
                            style = type.bodyLarge,
                        )
                        if (filter == CatalogueFilter.INSTALLED && w == null)
                            TextButton(onClick = onConnect) { Text(s(R.string.connect)) }
                        if (searching)
                            TextButton(onClick = { onQuery("") }) {
                                Text(s(R.string.catalogue_clear_search))
                            }
                        if (style != CatalogueStyle.ALL)
                            TextButton(onClick = { changeStyle(CatalogueStyle.ALL) }) {
                                Text(s(R.string.style_all))
                            }
                    }
                }
            for (analog in listOf(false, true)) {
                val group = visible.filter { it.analog == analog }
                if (group.isEmpty()) continue
                item(key = catalogueGroupKey(analog), span = { GridItemSpan(maxLineSpan) }) {
                    Row(
                        Modifier.padding(start = 6.dp, top = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            s(if (analog) R.string.analog else R.string.digital),
                            style = type.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.width(9.dp))
                        AnimatedContent(
                            targetState = group.size,
                            transitionSpec = {
                                fadeIn(tween(150)).togetherWith(fadeOut(tween(100)))
                            },
                            label = "catalogue-group-count",
                        ) { count ->
                            Text(
                                count.toString(),
                                Modifier.background(colors.secondaryContainer, CircleShape)
                                    .padding(horizontal = 9.dp, vertical = 3.dp),
                                style = type.labelMedium,
                                color = colors.onSecondaryContainer,
                            )
                        }
                    }
                }
                items(group, key = { catalogueFaceKey(it.id) }) { f ->
                    val picked = f.id in h.selected
                    val marked = w?.contains(f) == true
                    fun toggle() {
                        h.selected = if (picked) h.selected - f.id else h.selected + f.id
                    }
                    val shape = RoundedCornerShape(28.dp)
                    val container by
                        animateColorAsState(
                            if (picked) colors.primaryContainer else colors.surfaceContainer,
                            tween(180),
                            label = "face-selection-fill",
                        )
                    val outline by
                        animateColorAsState(
                            if (picked) colors.primary else colors.primary.copy(alpha = 0f),
                            tween(180),
                            label = "face-selection-outline",
                        )
                    val foreground by
                        animateColorAsState(
                            if (picked) colors.onPrimaryContainer else colors.onSurface,
                            tween(180),
                            label = "face-selection-text",
                        )
                    Surface(
                        Modifier.fillMaxWidth()
                            .clip(shape)
                            .combinedClickable(
                                onClick = {
                                    focus.clearFocus()
                                    if (selecting) toggle() else open(f)
                                },
                                onLongClickLabel = s(R.string.select),
                                onLongClick =
                                    if (w != null) {
                                        {
                                            feedback.performHapticFeedback(
                                                HapticFeedbackType.LongPress
                                            )
                                            toggle()
                                        }
                                    } else null,
                            )
                            .semantics { selected = picked },
                        shape = shape,
                        color = container,
                        contentColor = foreground,
                        border = BorderStroke(2.dp, outline),
                    ) {
                        Box {
                            Column(
                                Modifier.padding(14.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                FaceImage(h, f, Modifier.fillMaxWidth())
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    f.entry.name,
                                    style = type.titleMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            val badgeColor by
                                animateColorAsState(
                                    if (picked) colors.primary else colors.secondaryContainer,
                                    tween(160),
                                    label = "face-badge-color",
                                )
                            val badgeTint by
                                animateColorAsState(
                                    if (picked) colors.onPrimary else colors.onSecondaryContainer,
                                    tween(160),
                                    label = "face-badge-tint",
                                )
                            AnimatedVisibility(
                                visible = picked || marked,
                                modifier = Modifier.align(Alignment.TopEnd).padding(7.dp),
                                enter =
                                    fadeIn(tween(150)) + scaleIn(tween(180), initialScale = .78f),
                                exit =
                                    fadeOut(tween(120)) + scaleOut(tween(150), targetScale = .78f),
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = badgeColor,
                                    contentColor = badgeTint,
                                ) {
                                    Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
                                        AnimatedContent(
                                            targetState = picked,
                                            transitionSpec = {
                                                fadeIn(tween(130)).togetherWith(fadeOut(tween(100)))
                                            },
                                            label = "face-badge-icon",
                                        ) { selected ->
                                            Glyph(
                                                if (selected) R.drawable.i_check
                                                else R.drawable.i_watch_check,
                                                if (selected) null else R.string.installed,
                                                Modifier.size(15.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (dialog)
        CatalogueFilterDialog(filter, { dialog = false }) { choice ->
            dialog = false
            change(choice)
        }
}
