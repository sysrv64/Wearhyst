// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
package studio.sysrv.wearhyst

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch

internal val CatalogueFilter.label: Int get()=when(this) {
    CatalogueFilter.ALL -> R.string.all
    CatalogueFilter.DIGITAL -> R.string.digital
    CatalogueFilter.ANALOG -> R.string.analog
    CatalogueFilter.INSTALLED -> R.string.installed
}

private val CatalogueFilter.icon: Int get()=when(this) {
    CatalogueFilter.ALL -> R.drawable.i_grid_view
    CatalogueFilter.DIGITAL -> R.drawable.i_timer
    CatalogueFilter.ANALOG -> R.drawable.i_schedule
    CatalogueFilter.INSTALLED -> R.drawable.i_watch_check
}

/** Like the adaptive Properties presentation: rounded modal sheet on phones,
 * rounded central dialog on wider layouts. No change until a row is selected. */
@Composable internal fun CatalogueFilterDialog(
    selected:CatalogueFilter,onDismiss:()->Unit,onSelect:(CatalogueFilter)->Unit
) {
    if(LocalConfiguration.current.screenWidthDp>=600) {
        BasicAlertDialog(onDismissRequest=onDismiss,
            properties=DialogProperties(usePlatformDefaultWidth=false),
            modifier=Modifier.padding(24.dp).widthIn(max=420.dp)) {
            Surface(shape=RoundedCornerShape(32.dp),color=colors.surfaceContainerHigh) {
                CatalogueFilterChoices(selected,onSelect,
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp))
            }
        }
    } else {
        val state=rememberBottomSheetState(initialValue=SheetValue.Hidden,
            enabledValues=setOf(SheetValue.Hidden,SheetValue.Expanded))
        val scope=rememberCoroutineScope()
        var selecting by remember { mutableStateOf(false) }
        ModalBottomSheet(onDismissRequest=onDismiss,sheetState=state,
            shape=RoundedCornerShape(topStart=32.dp,topEnd=32.dp),
            containerColor=colors.surfaceContainerHigh) {
            CatalogueFilterChoices(selected,{ choice ->
                if(!selecting) {
                    selecting=true
                    scope.launch {
                        state.hide()
                        onSelect(choice)
                    }
                }
            },Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start=20.dp,end=20.dp,bottom=20.dp))
        }
    }
}

@Composable internal fun CatalogueFilterChoices(
    selected:CatalogueFilter,onSelect:(CatalogueFilter)->Unit,modifier:Modifier=Modifier
) {
    Column(modifier.testTag("catalogue-filter-choices"),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text(s(R.string.filter),style=type.titleLarge,fontWeight=FontWeight.SemiBold)
        Column(Modifier.fillMaxWidth().selectableGroup(),verticalArrangement=Arrangement.spacedBy(3.dp)) {
            CatalogueFilter.entries.forEachIndexed{index,choice->
                val active=selected==choice
                val top=if(index==0)24.dp else 5.dp
                val bottom=if(index==CatalogueFilter.entries.lastIndex)24.dp else 5.dp
                val shape=RoundedCornerShape(topStart=top,topEnd=top,bottomStart=bottom,bottomEnd=bottom)
                val fill by animateColorAsState(if(active)colors.primaryContainer else colors.surfaceContainer,
                    tween(150),label="filter-row")
                Surface(shape=shape,color=fill,contentColor=if(active)colors.onPrimaryContainer else colors.onSurface,
                    modifier=Modifier.fillMaxWidth().clip(shape).selectable(selected=active,
                        role=Role.RadioButton,onClick={onSelect(choice)}).testTag("filter-${choice.name}")) {
                    Row(Modifier.defaultMinSize(minHeight=56.dp).padding(horizontal=16.dp,vertical=12.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                        Glyph(choice.icon,null,Modifier.size(22.dp))
                        Text(s(choice.label),Modifier.weight(1f),style=type.bodyLarge)
                        RadioButton(selected=active,onClick=null)
                    }
                }
            }
        }
    }
}

/** Non-sticky horizontal row directly in the catalogue header. ALL is the
 * neutral style; selecting another chip combines it with the type filter. */
@Composable internal fun CatalogueStyleChips(
    selected:CatalogueStyle,scroll:ScrollState,onSelect:(CatalogueStyle)->Unit,
    modifier:Modifier=Modifier,
    chips: List<CatalogueStyleChip>,
) {
    val locale = LocalConfiguration.current.locales[0] ?: java.util.Locale.ROOT
    Row(modifier.fillMaxWidth().horizontalScroll(scroll).testTag("catalogue-style-chips"),
        horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
        chips.forEach { chip ->
            val style = chip.style
            val active=selected==style
            val reveal=remember(style){BringIntoViewRequester()}
            LaunchedEffect(active){
                if(active){
                    withFrameNanos{}
                    reveal.bringIntoView()
                }
            }
            FilterChip(selected=active,onClick={onSelect(if(active)CatalogueStyle.ALL else style)},
                label={Text(chip.definition?.label(locale) ?: s(R.string.style_all), maxLines=1)},
                shapes=FilterChipDefaults.shapes(),
                modifier=Modifier.bringIntoViewRequester(reveal).testTag("style-${style.name}"))
        }
    }
}
