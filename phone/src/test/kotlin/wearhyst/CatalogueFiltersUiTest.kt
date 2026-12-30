// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[36],qualifiers="en-rUS-w393dp-h850dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
class CatalogueFiltersUiTest {
    @get:Rule val compose=createComposeRule()

    @Test fun choicesAndChipsExposeSelectionAndDoNotResetEachOther() {
        val type=mutableStateOf(CatalogueFilter.ALL)
        val style=mutableStateOf(CatalogueStyle.ALL)
        compose.setContent {
            MaterialExpressiveTheme {
                Column {
                    CatalogueFilterChoices(type.value,{type.value=it})
                    CatalogueStyleChips(style.value, rememberScrollState(), { style.value = it },
                        chips = catalogueStyleChips(listOf(styleFixture("industrial", "future-face"))))
                }
            }
        }
        compose.onNodeWithTag("filter-ALL").assertIsSelected()
        compose.onNodeWithTag("filter-ANALOG").performClick().assertIsSelected()
        compose.onNodeWithTag("filter-ALL").assertIsNotSelected()
        compose.onNodeWithTag("style-INDUSTRIAL").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithTag("style-ALL").assertIsNotSelected()
        compose.onNodeWithTag("filter-ANALOG").assertIsSelected()
        compose.onNodeWithTag("style-INDUSTRIAL").performClick().assertIsNotSelected()
        compose.runOnIdle {
            assertEquals(CatalogueStyle.ALL,style.value)
            assertEquals(CatalogueFilter.ANALOG,type.value)
        }
    }
}
