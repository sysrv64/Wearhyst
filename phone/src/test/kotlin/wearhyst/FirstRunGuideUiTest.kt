// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import android.content.Context
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import android.graphics.Bitmap
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GuideCompletionTest {
    @Test
    fun onlyFinalPagePersistsCompletion() {
        val context = RuntimeEnvironment.getApplication()
        val preferences = context.getSharedPreferences("first-run-guide", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        val guide = GuideCompletion(context)

        assertFalse(guide.completed)
        for (page in -1 until GuidePage.entries.lastIndex) {
            assertFalse(guide.finish(page))
            assertFalse(GuideCompletion(context).completed)
        }
        assertFalse(guide.finish(GuidePage.entries.size))
        assertTrue(guide.finish(GuidePage.entries.lastIndex))
        assertTrue(GuideCompletion(context).completed)
    }
}

/** Opens MainActivity exactly as a new user would, not a detached tutorial. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w393dp-h850dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FirstRunGuideUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun guideCannotBeDismissedAndCompletesOnlyOnLastPage() {
        val context = compose.activity
        val guide = GuideCompletion(context)
        val back = context.getString(R.string.back)
        val next = context.getString(R.string.guide_continue)
        val finish = context.getString(R.string.guide_finish)

        fun assertPage(page: GuidePage) {
            compose.onNodeWithText(context.getString(page.title)).assertIsDisplayed()
            val output = System.getenv("WEARHYST_GUIDE_SCREEN_DIR")
            if (output != null && page in setOf(GuidePage.PUSH, GuidePage.DATA)) {
                val dir = File(output).also { it.mkdirs() }
                File(dir, "guide-${page.name.lowercase(java.util.Locale.ROOT)}.png").outputStream().use {
                    check(compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it))
                }
            }
        }

        assertFalse(guide.completed)
        assertPage(GuidePage.CATALOGUE)
        compose.onNodeWithText(back).assertIsNotEnabled()
        compose.onNodeWithText(finish).assertDoesNotExist()

        compose.runOnIdle { context.onBackPressedDispatcher.onBackPressed() }
        assertPage(GuidePage.CATALOGUE)
        assertFalse(guide.completed)

        compose.onNodeWithText(next).performClick()
        assertPage(GuidePage.PUSH)
        compose.runOnIdle { context.onBackPressedDispatcher.onBackPressed() }
        assertPage(GuidePage.CATALOGUE)
        assertFalse(guide.completed)

        for (page in GuidePage.entries.drop(1)) {
            compose.onNodeWithText(next).performClick()
            assertPage(page)
            assertFalse(guide.completed)
            if (page != GuidePage.DATA) compose.onNodeWithText(finish).assertDoesNotExist()
        }
        compose.onNodeWithText(finish).performClick()
        compose.runOnIdle { assertTrue(GuideCompletion(context).completed) }
    }
}
