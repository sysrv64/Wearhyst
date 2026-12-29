// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package studio.sysrv.wearhyst

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import studio.sysrv.awa.Design
import studio.sysrv.awa.packageFor
import studio.sysrv.awa.target
import studio.sysrv.wearos.toolkit.Fidelity

@Composable
internal fun CatalogueSearchField(
    query: String,
    onQuery: (String) -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = query,
        onValueChange = { onQuery(it.take(120)) },
        modifier = modifier.fillMaxWidth().testTag("catalogue-search"),
        singleLine = true,
        placeholder = { Text(s(R.string.catalogue_search)) },
        leadingIcon = { Glyph(R.drawable.i_apps_search) },
        trailingIcon =
            if (query.isNotEmpty()) {
                {
                    IconButton(onClick = { onQuery("") }) {
                        Glyph(R.drawable.i_close, R.string.catalogue_clear_search)
                    }
                }
            } else null,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        shape = RoundedCornerShape(28.dp),
        colors =
            OutlinedTextFieldDefaults.colors(
                focusedContainerColor = colors.surfaceContainerLow,
                unfocusedContainerColor = colors.surfaceContainerLow,
                unfocusedBorderColor = colors.outlineVariant,
            ),
    )
}

/**
 * A preview is identified as the signed original artwork; selected colors are shown as swatches and
 * never claimed to be a device-rendered customized face.
 */
@Composable
internal fun FaceDetails(
    h: Home,
    face: Design,
    w: Watch?,
    canOpenEditor: Boolean,
    install: () -> Unit,
    select: () -> Unit,
    edit: () -> Unit,
    connect: () -> Unit,
) {
    val target = w?.let { face.target(it.profile) }
    val installed = w?.contains(face) == true
    val manageable = w?.let { face.packageFor(it.profile) in it.installed } == true
    Column(
        Modifier.fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
            .padding(bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FaceImage(h, face, Modifier.widthIn(max = 244.dp).fillMaxWidth(.70f))
        Text(face.entry.name, style = type.headlineMedium, fontWeight = FontWeight.SemiBold)
        Text(s(R.string.preview), color = colors.onSurfaceVariant, style = type.labelMedium)
        face.summary?.takeIf(String::isNotBlank)?.let { description ->
            Text(
                description,
                style = type.bodyMedium,
                color = colors.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = colors.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Glyph(if (face.analog) R.drawable.i_schedule else R.drawable.i_timer)
                    Text(
                        s(if (face.analog) R.string.analog else R.string.digital),
                        Modifier.weight(1f),
                        style = type.titleMedium,
                    )
                    Text(
                        target?.let { "WFF ${it.wff}" }
                            ?: if (w == null) "WFF ${face.entry.declaredWff}"
                            else s(R.string.unavailable),
                        style = type.labelLarge,
                        color = colors.primary,
                    )
                }
                if (installed) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Glyph(R.drawable.i_watch_check, tint = colors.primary)
                        Text(
                            s(
                                if (h.connected) R.string.installed
                                else R.string.inventory_last_seen
                            ),
                            style = type.bodyMedium,
                            color = colors.primary,
                        )
                    }
                }
                val paletteCount =
                    (face.palette?.presets?.size ?: 0) +
                        face.listPalettes.filter { it.isPalette }.sumOf { it.presets.size }
                Text(
                    stringResource(R.string.face_detail_options, paletteCount, face.slotSpecs.size),
                    style = type.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
                if (w == null)
                    Text(
                        s(R.string.catalogue_unverified_watch),
                        style = type.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                if (target?.fidelity == Fidelity.DEGRADED) {
                    Text(
                        s(R.string.changes),
                        style = type.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
        if (w == null) {
            Button(
                connect,
                Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("face-detail-connect"),
                enabled = canOpenEditor && h.work == null,
            ) {
                Glyph(R.drawable.i_watch)
                Spacer(Modifier.width(8.dp))
                Text(s(R.string.connect))
            }
            return@Column
        }
        FacePaletteSelectionSummary(h, face, w)
        Button(
            onClick = install,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("face-detail-install"),
            enabled = canOpenEditor && h.connected && h.work == null && target != null,
        ) {
            Glyph(if (manageable) R.drawable.i_refresh else R.drawable.i_watch_check)
            Spacer(Modifier.width(8.dp))
            Text(s(if (manageable) R.string.reinstall_title else R.string.next))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(
                onClick = edit,
                modifier = Modifier.weight(1f).heightIn(min = 50.dp).testTag("face-detail-editor"),
                enabled = canOpenEditor && target != null,
            ) {
                Glyph(R.drawable.i_tune)
                Spacer(Modifier.width(6.dp))
                Text(s(R.string.edit))
            }
            OutlinedButton(
                onClick = select,
                modifier = Modifier.weight(1f).heightIn(min = 50.dp),
                enabled = canOpenEditor && target != null,
            ) {
                Glyph(R.drawable.i_add)
                Spacer(Modifier.width(6.dp))
                Text(s(R.string.select))
            }
        }
        if (!h.connected)
            Text(
                s(R.string.offline_browse),
                style = type.bodySmall,
                color = colors.onSurfaceVariant,
            )
    }
}

/** Connection controls are independent of the verified catalogue data. */
@Composable
internal fun WatchConnectionPanel(h: Home, dismiss: () -> Unit) {
    Mini(s(R.string.settings_connection), dismiss) {
        Text(
            s(R.string.catalogue_connect_hint),
            Modifier.padding(horizontal = 10.dp),
            style = type.bodyMedium,
            color = colors.onSurfaceVariant,
        )
        if (h.nodes.isNotEmpty()) {
            Group(s(R.string.choose))
            h.nodes.forEach { node ->
                Option(node.displayName, R.drawable.i_watch) {
                    dismiss()
                    h.connect(node)
                }
            }
        }
        Option(s(R.string.settings_google), R.drawable.i_watch) {
            dismiss()
            h.connect()
        }
        Option(s(R.string.wireless), R.drawable.i_sync_problem) {
            dismiss()
            h.showAdb = true
        }
        TextButton(dismiss, Modifier.align(Alignment.End)) { Text(s(R.string.cancel)) }
    }
}
