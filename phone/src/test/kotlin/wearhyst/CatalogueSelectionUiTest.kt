// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Tests the actual catalogue title/dock composables, not surrogate animations. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[36],qualifiers="en-rUS-w393dp-h850dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalMaterial3Api::class,ExperimentalMaterial3ExpressiveApi::class)
class CatalogueSelectionUiTest {
    @get:Rule val compose=createComposeRule()

    @Test fun selectionAndClearKeepChromeBoundsAndRouteActualActions() {
        val app=RuntimeEnvironment.getApplication()
        val count=mutableIntStateOf(0)
        val online=mutableStateOf(true)
        val paused=mutableStateOf(false)
        var actionCalls=0
        var tabCalls=0
        compose.setContent {
            MaterialExpressiveTheme {
                // Match the real Main layout: full-window catalogue with a
                // bottom-aligned dock overlay, rather than a wrapping test host.
                Box(Modifier.fillMaxSize()) {
                    CatalogueSelectionTitle(count.intValue)
                    CatalogueSelectionDock(count.intValue>0,online.value,0,
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                        onTab={tabCalls++},onClear={count.intValue=0},onAction={actionCalls++},paused=paused.value)
                }
            }
        }
        compose.onNodeWithText("Wearhyst").assertIsDisplayed()
        val originalTitle=compose.onNodeWithTag("catalogue-title").fetchSemanticsNode().boundsInRoot
        val originalDock=compose.onNodeWithTag("catalogue-dock").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithContentDescription(app.getString(R.string.settings)).performClick()
        compose.runOnIdle { assertEquals(1,tabCalls);count.intValue=1 }
        compose.mainClock.advanceTimeBy(350)
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.selection,1)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.next)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1,actionCalls);count.intValue=2;online.value=false }
        compose.mainClock.advanceTimeBy(350)
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.selection,2)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.retry)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(2,actionCalls);online.value=true;paused.value=true }
        compose.mainClock.advanceTimeBy(350)
        compose.waitForIdle()
        compose.onNodeWithContentDescription(app.getString(R.string.resume_install)).assertIsDisplayed().performClick()
        assertEquals(originalTitle,compose.onNodeWithTag("catalogue-title").fetchSemanticsNode().boundsInRoot)
        assertEquals(originalDock,compose.onNodeWithTag("catalogue-dock").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithContentDescription(app.getString(R.string.clear)).performClick()
        compose.mainClock.advanceTimeBy(350)
        compose.waitForIdle()
        compose.onNodeWithText("Wearhyst").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0,count.intValue);assertEquals(3,actionCalls) }
        assertEquals(originalDock,compose.onNodeWithTag("catalogue-dock").fetchSemanticsNode().boundsInRoot)
    }
}
