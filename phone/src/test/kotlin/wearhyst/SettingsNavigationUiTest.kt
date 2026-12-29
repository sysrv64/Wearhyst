// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import android.graphics.Bitmap
import java.io.File
import kotlinx.coroutines.runBlocking
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.google.android.gms.wearable.Node
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import studio.sysrv.wearos.toolkit.WatchProfile

/**
 * A merged semantics assertion catches a click handler even if it lives on the
 * Surface surrounding the watch title. The real Connection row must still work.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[36],qualifiers="en-rUS-w393dp-h850dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalMaterial3Api::class,ExperimentalMaterial3ExpressiveApi::class)
class SettingsNavigationUiTest {
    @get:Rule val compose=createComposeRule()
    private val store=ViewModelStore()
    @After fun release(){store.clear()}

    @Test fun greenWatchSummaryIsNotAnotherConnectionPageButton() {
        val app=RuntimeEnvironment.getApplication()
        val model=ViewModelProvider(store,ViewModelProvider.AndroidViewModelFactory.getInstance(app))[Home::class.java]
        val name="Galaxy Watch QA"
        val watch=Watch(object:Node{
            override fun getId()="qa-watch"
            override fun getDisplayName()=name
            override fun isNearby()=true
        },WatchProfile(36,pushApiAvailable=true),1,emptyList())
        val section=mutableStateOf(SettingsSection.ROOT)
        var actionCount=0
        compose.setContent {
            MaterialExpressiveTheme {
                Surface {
                    SettingsPages(model,watch,rememberScrollState(),section.value) {
                        actionCount++
                        section.value=it
                    }
                }
            }
        }
        compose.onNodeWithText(name).assertIsDisplayed().assertHasNoClickAction()
            .performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(SettingsSection.ROOT,section.value)
            assertEquals(0,actionCount)
        }
        compose.onNodeWithText(app.getString(R.string.settings_connection)).assertHasClickAction().performClick()
        compose.runOnIdle {
            assertEquals(SettingsSection.CONNECTION,section.value)
            assertEquals(1,actionCount)
        }
    }

    private fun capture(name:String) {
        val dir=System.getenv("SCREEN_DIR")?.let(::File) ?:return
        dir.mkdirs()
        compose.waitForIdle()
        val bitmap=compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir,"$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
    }

    @Test fun installedAppsAreNestedSearchableAndOfflineReadOnly() {
        val app=RuntimeEnvironment.getApplication()
        val model=ViewModelProvider(store,ViewModelProvider.AndroidViewModelFactory.getInstance(app))[Home::class.java]
        val sling="studio.sysrv.wearhyst.local.sling"
        val orbit="studio.sysrv.wearhyst.local.orbit"
        val watch=Watch(object:Node{
            override fun getId()="qa-watch"
            override fun getDisplayName()="Watch QA"
            override fun isNearby()=true
        },WatchProfile(36,pushApiAvailable=true),1,listOf(sling),2,listOf(orbit))
        runBlocking {
            model.activate(Library(app).open{},watch)
            listOf("sling","orbit").forEach { model.preview(it) }
        }
        val section=mutableStateOf(SettingsSection.CONNECTION)
        compose.setContent {
            MaterialExpressiveTheme(colorScheme=darkColorScheme()) {
                Surface {
                    SettingsPages(model,watch,rememberScrollState(),section.value) { section.value=it }
                }
            }
        }
        compose.onNodeWithText(app.getString(R.string.installed_uninstall_all)).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(sling).assertDoesNotExist()
        capture("manager-on-watch")
        compose.onNodeWithText(app.getString(R.string.installed_apps)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(SettingsSection.INSTALLED_APPS,section.value) }
        capture("manager-installed-apps")
        compose.onNode(hasSetTextAction()).performClick().performTextInput("orbit")
        capture("manager-apps-search")
        compose.onNodeWithText(sling).assertDoesNotExist()
        compose.onNodeWithText(orbit).performClick()
        compose.runOnIdle { assertEquals(SettingsSection.INSTALLED_APP_INFO,section.value) }
        compose.onNodeWithText(app.getString(R.string.installed_uninstall)).assertIsNotEnabled()
        capture("manager-app-info")
        compose.onNodeWithContentDescription(app.getString(R.string.back)).performClick()
        compose.runOnIdle { assertEquals(SettingsSection.INSTALLED_APPS,section.value) }
        compose.onNodeWithText(sling).assertDoesNotExist()
        compose.onNodeWithContentDescription(app.getString(R.string.back)).performClick()
        compose.runOnIdle { assertEquals(SettingsSection.CONNECTION,section.value) }
    }
}
