// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

/**
 * Only durable completion is persisted. A half-read guide never grants access
 * to the catalogue. Changing the guide version deliberately requires a new
 * completion, whereas configuration changes restore the current page.
 */
internal class GuideCompletion(context: Context) {
    private val preferences =
        context.applicationContext.getSharedPreferences("first-run-guide", Context.MODE_PRIVATE)

    val completed: Boolean
        get() = preferences.getBoolean(COMPLETED_V1, false)

    /** The explicit last-page action is the sole completion path. */
    fun finish(page: Int): Boolean =
        page == GuidePage.entries.lastIndex &&
            preferences.edit().putBoolean(COMPLETED_V1, true).commit()

    private companion object {
        const val COMPLETED_V1 = "completed-v1"
    }
}

internal enum class GuidePage(
    val title: Int,
    val introduction: Int,
    val icon: Int,
    val firstIcon: Int,
    val firstTitle: Int,
    val firstBody: Int,
    val secondIcon: Int,
    val secondTitle: Int,
    val secondBody: Int,
) {
    CATALOGUE(
        R.string.guide_catalogue_title,
        R.string.guide_catalogue_intro,
        R.drawable.i_grid_view,
        R.drawable.i_watch,
        R.string.guide_catalogue_compat_title,
        R.string.guide_catalogue_compat_body,
        R.drawable.i_file_download,
        R.string.guide_catalogue_browse_title,
        R.string.guide_catalogue_browse_body,
    ),
    PUSH(
        R.string.guide_push_title,
        R.string.guide_push_intro,
        R.drawable.i_watch_check,
        R.drawable.i_apps_search,
        R.string.guide_push_quota_title,
        R.string.guide_push_quota_body,
        R.drawable.i_delete_sweep,
        R.string.guide_push_manage_title,
        R.string.guide_push_manage_body,
    ),
    CONNECTION(
        R.string.guide_connect_title,
        R.string.guide_connect_intro,
        R.drawable.i_refresh,
        R.drawable.i_watch_check,
        R.string.guide_connect_push_title,
        R.string.guide_connect_push_body,
        R.drawable.i_tune,
        R.string.guide_connect_adb_title,
        R.string.guide_connect_adb_body,
    ),
    INSTALL(
        R.string.guide_install_title,
        R.string.guide_install_intro,
        R.drawable.i_file_upload,
        R.drawable.i_palette,
        R.string.guide_install_customize_title,
        R.string.guide_install_customize_body,
        R.drawable.i_key,
        R.string.guide_install_reinstall_title,
        R.string.guide_install_reinstall_body,
    ),
    DATA(
        R.string.guide_data_title,
        R.string.guide_data_intro,
        R.drawable.i_auto_awesome,
        R.drawable.i_directions_walk,
        R.string.guide_data_sources_title,
        R.string.guide_data_sources_body,
        R.drawable.i_schedule,
        R.string.guide_data_stale_title,
        R.string.guide_data_stale_body,
    ),
}

/** A full-screen sequential gate, not a dismissible overlay or pager. */
@Composable
internal fun FirstRunGuide(completion: GuideCompletion, onComplete: () -> Unit) {
    var index by rememberSaveable { mutableIntStateOf(0) }
    val pages = GuidePage.entries
    val current = index.coerceIn(0, pages.lastIndex)
    var saveFailed by remember { mutableStateOf(false) }

    // Back may revise an answer/read an earlier page, but never bypass the guide.
    BackHandler {
        if (current > 0) {
            index = current - 1
            saveFailed = false
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        GuideHeader(current, pages.size)
        AnimatedContent(
            targetState = current,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            transitionSpec = {
                fadeIn(tween(180)).togetherWith(fadeOut(tween(110)))
            },
            label = "first-run-guide",
        ) { step ->
            Box(
                Modifier.fillMaxSize(),
                contentAlignment = Alignment.TopCenter,
            ) {
                GuideContent(
                    page = pages[step],
                    modifier = Modifier.widthIn(max = 580.dp).fillMaxSize(),
                )
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        ) {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    modifier = Modifier.widthIn(max = 580.dp).fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (saveFailed) {
                        Text(
                            text = stringResource(R.string.guide_save_failed),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = {
                                index = current - 1
                                saveFailed = false
                            },
                            enabled = current > 0,
                        ) {
                            Text(stringResource(R.string.back))
                        }
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = {
                                if (current < pages.lastIndex) {
                                    index = current + 1
                                    saveFailed = false
                                } else if (completion.finish(current)) {
                                    onComplete()
                                } else {
                                    saveFailed = true
                                }
                            },
                        ) {
                            Text(
                                stringResource(
                                    if (current == pages.lastIndex) R.string.guide_finish
                                    else R.string.guide_continue
                                )
                            )
                            Glyph(
                                if (current == pages.lastIndex) R.drawable.i_check
                                else R.drawable.i_arrow_forward,
                                mod = Modifier.padding(start = 8.dp).size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideHeader(step: Int, count: Int) {
    Column(
        modifier = Modifier.widthIn(max = 580.dp).fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.guide_label),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                stringResource(R.string.guide_step, step + 1, count),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            repeat(count) { i ->
                Surface(
                    modifier = Modifier.weight(if (i == step) 1.6f else 1f).height(7.dp),
                    shape = RoundedCornerShape(50),
                    color = when {
                        i == step -> MaterialTheme.colorScheme.primary
                        i < step -> MaterialTheme.colorScheme.tertiary
                        else -> MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                ) {}
            }
        }
    }
}

@Composable
private fun GuideContent(page: GuidePage, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp).padding(top = 6.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        GuideIllustration(page)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(page.title),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                stringResource(page.introduction),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            GuideCard(
                icon = page.firstIcon,
                title = page.firstTitle,
                body = page.firstBody,
                shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp, bottomStart = 9.dp, bottomEnd = 9.dp),
            )
            GuideCard(
                icon = page.secondIcon,
                title = page.secondTitle,
                body = page.secondBody,
                shape = RoundedCornerShape(topStart = 9.dp, topEnd = 9.dp, bottomStart = 26.dp, bottomEnd = 26.dp),
            )
        }
        if (page == GuidePage.DATA) GuideNotifications()
    }
}

@Composable
private fun GuideIllustration(page: GuidePage) {
    Surface(
        modifier = Modifier.fillMaxWidth().height(116.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(32.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxHeight(),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(20.dp),
            ) {
                Glyph(
                    page.firstIcon,
                    mod = Modifier.padding(14.dp).size(26.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(28.dp),
            ) {
                Glyph(
                    page.icon,
                    mod = Modifier.padding(20.dp).size(44.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer,
                shape = RoundedCornerShape(50),
            ) {
                Glyph(
                    page.secondIcon,
                    mod = Modifier.padding(14.dp).size(26.dp),
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
        }
    }
}

@Composable
private fun GuideCard(icon: Int, title: Int, body: Int, shape: RoundedCornerShape) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = shape,
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(14.dp),
            ) {
                Glyph(
                    icon,
                    mod = Modifier.padding(10.dp).size(22.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    stringResource(body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun GuideNotifications() {
    if (Build.VERSION.SDK_INT < 33) return
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val request = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { allowed -> granted = allowed }

    if (!granted) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                stringResource(R.string.guide_notifications_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = { request.launch(Manifest.permission.POST_NOTIFICATIONS) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.guide_notifications_enable))
            }
        }
    }
}
