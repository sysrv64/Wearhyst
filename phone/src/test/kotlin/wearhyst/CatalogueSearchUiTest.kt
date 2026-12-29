// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w393dp-h850dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
class CatalogueSearchUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun typedQueryAndClearUseTheRealSearchField() {
        val query = mutableStateOf("")
        val app = RuntimeEnvironment.getApplication()
        compose.setContent {
            MaterialExpressiveTheme {
                CatalogueSearchField(query.value, { query.value = it }, {})
            }
        }
        compose.onNodeWithTag("catalogue-search").performTextInput("Inlay")
        compose.runOnIdle { assertEquals("Inlay", query.value) }
        compose
            .onNodeWithContentDescription(app.getString(R.string.catalogue_clear_search))
            .performClick()
        compose.runOnIdle { assertEquals("", query.value) }
        compose
            .onNodeWithContentDescription(app.getString(R.string.catalogue_clear_search))
            .assertDoesNotExist()
    }
}
