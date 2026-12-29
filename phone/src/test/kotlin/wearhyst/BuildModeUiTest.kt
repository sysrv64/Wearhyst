// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import android.content.Context
import android.graphics.Bitmap
import java.io.File
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import org.junit.After
import org.junit.Assert.*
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
class BuildModeUiTest {
    @get:Rule val compose = createComposeRule()
    private val store = ViewModelStore()

    @After
    fun cleanup() {
        store.clear()
        RuntimeEnvironment.getApplication()
            .getSharedPreferences("preferences", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun economyAndSmoothMotionAreIndependentAdjacentSwitches() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("preferences", Context.MODE_PRIVATE).edit().clear().commit()
        val h = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory.getInstance(app))[
            Home::class.java]
        compose.setContent {
            MaterialExpressiveTheme {
                Surface {
                    SettingsPages(h, null, rememberScrollState(), SettingsSection.APPEARANCE) {}
                }
            }
        }
        val smooth = compose.onNodeWithText(app.getString(R.string.smooth_motion_title))
        val economy = compose.onNodeWithText(app.getString(R.string.economy_build_title))
        smooth.performScrollTo().assertIsOff().assertIsEnabled().performClick()
        compose.runOnIdle { assertTrue(h.effectiveSmoothMotion) }
        economy.performScrollTo().assertIsOff().assertIsEnabled().performClick()
        compose.runOnIdle {
            assertTrue(h.economyBuild)
            assertTrue(h.smoothMotion)
            assertFalse(h.effectiveSmoothMotion)
        }
        economy.assertIsOn()
        smooth.performScrollTo().assertIsOn().assertIsNotEnabled()
        compose.onNodeWithText(app.getString(R.string.smooth_motion_economy_summary))
            .performScrollTo().assertIsDisplayed()
        System.getenv("SCREEN_DIR")?.let { dir ->
            val folder = File(dir).apply { mkdirs() }
            compose.waitForIdle()
            File(folder, "economy-build-settings.png").outputStream().use {
                check(
                    compose.onRoot().captureToImage().asAndroidBitmap()
                        .compress(Bitmap.CompressFormat.PNG, 100, it)
                )
            }
        }
        economy.performScrollTo().performClick()
        economy.assertIsOff()
        smooth.performScrollTo().assertIsOn().assertIsEnabled()
        compose.runOnIdle { assertTrue(h.effectiveSmoothMotion) }
    }
}
