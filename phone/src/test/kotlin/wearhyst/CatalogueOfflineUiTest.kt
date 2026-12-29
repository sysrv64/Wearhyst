// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import android.graphics.Bitmap
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Actual verified-catalogue entry point: no invented Watch or profile. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w393dp-h850dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
class CatalogueOfflineUiTest {
    @get:Rule val compose = createComposeRule()
    private val store = ViewModelStore()

    @After
    fun close() {
        store.clear()
    }

    private fun capture(name: String, node: SemanticsNodeInteraction = compose.onRoot()) {
        val folder = System.getenv("SCREEN_DIR")?.let(::File) ?: return
        folder.mkdirs()
        compose.waitForIdle()
        File(folder, "$name.png").outputStream().use {
            check(
                node.captureToImage()
                    .asAndroidBitmap()
                    .compress(Bitmap.CompressFormat.PNG, 100, it)
            )
        }
    }

    @Test
    fun catalogueAndDetailsAreAvailableBeforeFirstWatch() {
        val app = RuntimeEnvironment.getApplication()
        val h =
            ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))[
                Home::class.java]
        val face = runBlocking {
            h.activate(Library(app).open {}, null)
            h.faces.single { it.id == "daylight" }
        }
        assertNull(h.watch)
        assertFalse(h.connected)
        assertTrue(h.catalogueReady)
        h.selectCatalogueFilter(CatalogueFilter.ALL)
        h.selectCatalogueStyle(CatalogueStyle.ALL)
        compose.setContent {
            MaterialExpressiveTheme { Surface { Main(h, null) } }
        }
        compose.onNodeWithText(app.getString(R.string.catalogue_no_watch)).assertIsDisplayed()
        capture("catalogue-before-first-watch")
        compose.onNodeWithContentDescription(app.getString(R.string.filter)).performClick()
        compose.onNodeWithTag("filter-ALL").assertIsSelected()
        capture("catalogue-filters", compose.onNodeWithTag("catalogue-filter-choices", useUnmergedTree = true))
        compose.onNodeWithTag("filter-ALL").performClick()
        compose.onNodeWithTag("catalogue-filter-choices").assertDoesNotExist()
        compose.onNodeWithTag("catalogue-grid").performScrollToKey(catalogueFaceKey(face.id))
        compose
            .onNode(hasText(face.entry.name) and hasClickAction() and hasAnyAncestor(hasTestTag("catalogue-grid")))
            .assertIsDisplayed()
            .performClick()
        compose
            .onNodeWithText(app.getString(R.string.catalogue_unverified_watch))
            .assertIsDisplayed()
        compose.onNodeWithTag("face-detail-connect").assertIsEnabled()
        capture("catalogue-offline-detail", compose.onNodeWithTag("face-detail-connect", useUnmergedTree = true).onParent())
        compose.onNodeWithTag("face-detail-install").assertDoesNotExist()
        compose.onNodeWithTag("face-detail-editor").assertDoesNotExist()
        compose.runOnIdle { assertTrue(h.selected.isEmpty()) }
    }
}
