// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import android.content.Context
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
import com.google.android.gms.wearable.Node
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import studio.sysrv.awa.Design
import studio.sysrv.awa.providerChoices
import studio.sysrv.wearos.toolkit.WatchProfile

/**
 * Tests real row semantics and phone auto-persistence on the actual signed catalogue. A
 * disconnected watch cannot trigger deployment from the editor.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w393dp-h850dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
class PaletteEditorUiTest {
    @get:Rule val compose = createComposeRule()
    private val stores = mutableListOf<ViewModelStore>()
    private val app
        get() = RuntimeEnvironment.getApplication()

    private fun model(): Home {
        val store = ViewModelStore().also { stores.add(it) }
        return ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory.getInstance(app))[
            Home::class.java]
    }

    @Before
    fun clearPrefs() {
        app.getSharedPreferences("preferences", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun cleanup() {
        stores.forEach(ViewModelStore::clear)
        clearPrefs()
    }

    private val watch =
        Watch(
            object : Node {
                override fun getId() = "offline-qa"

                override fun getDisplayName() = "Offline QA"

                override fun isNearby() = false
            },
            WatchProfile(36, pushApiAvailable = true),
            1,
            emptyList(),
        )

    private fun open(id: String): Pair<Home, Design> {
        val h = model()
        val face = runBlocking {
            h.activate(Library(app).open {}, watch)
            h.faces.single { it.id == id }.also { checkNotNull(h.preview(it.id)) }
        }
        compose.setContent {
            MaterialExpressiveTheme { Surface { Editor(h, face, watch) {} } }
        }
        compose.waitForIdle()
        return h to face
    }

    /** Optional diagnostic screenshots from real Compose semantics, not mockups. */
    private fun capture(name: String) {
        val dir = System.getenv("SCREEN_DIR")?.let(::File) ?: return
        dir.mkdirs()
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test
    fun offlineNativeRowSelectsAndColorEditCommitsOnlyOnSave() {
        val (h, face) = open("daylight")
        val palette = requireNotNull(face.palette)
        val builtIn = palette.presets.first { it.id != palette.defaultId }
        val tag = "palette-native-" + builtIn.id
        compose.onNodeWithTag(tag).performScrollTo().performClick().assertIsSelected()
        compose.runOnIdle { assertEquals(builtIn.id, h.options(face).selectedPreset) }
        capture("palette-editor-selected")
        compose.onNodeWithTag("$tag-edit").performScrollTo().performClick()
        compose.onNodeWithTag("palette-hex").performTextReplacement("13579B")
        capture("palette-editor-color")
        compose.onNodeWithTag("palette-apply-color").assertIsDisplayed().performClick()
        compose.runOnIdle {
            val saved = h.options(face)
            assertEquals("#13579B", saved.presetColors.getValue(builtIn.id).first())
            assertEquals(builtIn.id, saved.selectedPreset)
            assertEquals(saved, model().options(face))
        }
        compose.onNodeWithTag("$tag-edit").performScrollTo().performClick()
        compose.onNodeWithTag("palette-hex").performTextReplacement("02468A")
        compose.onNodeWithText(app.getString(R.string.cancel)).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals("#13579B", h.options(face).presetColors.getValue(builtIn.id).first())
        }
        compose.onNodeWithTag("palette-install").assertIsNotEnabled()
    }

    @Test
    fun authoredRowSelectsWithoutOfferingFakeColorEditing() {
        val (h, face) = open("turnpoint")
        val group = face.listPalettes.single { it.id == "palette" }
        val chosen = group.presets.first { it.id != group.defaultId }
        val tag = "palette-authored-" + group.id + "-" + chosen.id
        compose.onNodeWithTag(tag).performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithTag("$tag-edit").assertDoesNotExist()
        compose.runOnIdle { assertEquals(chosen.id, h.options(face).listSelections[group.id]) }
        compose.onNodeWithTag("palette-install").assertIsNotEnabled()
    }

    @Test
    fun dataSourcesHaveTheirOwnPageAndKeepPaletteChoice() {
        val (h, face) = open("daylight")
        val preset = requireNotNull(face.palette).presets.first { !it.removable }
        val row = "palette-native-" + preset.id
        compose.onNodeWithTag(row).performScrollTo().performClick().assertIsSelected()
        val before = h.options(face)
        compose.onNodeWithTag("editor-slots-page").performClick()
        capture("editor-data-sources")
        val slot = face.slotSpecs.first()
        compose.onNodeWithTag("editor-slot-" + slot.id).performScrollTo().performClick()
        val provider =
            face.providerChoices(slot.id, 4, watch.profile.runtimeCapabilities).first {
                it != studio.sysrv.awa.AS_DESIGNED
            }
        compose.onNodeWithTag("editor-slot-provider-" + provider).performScrollTo().performClick()
        compose.onNodeWithTag("editor-palette-page").performClick()
        compose.onNodeWithTag(row).performScrollTo().assertIsSelected()
        compose.runOnIdle {
            assertEquals(before.selectedPreset, h.options(face).selectedPreset)
            assertEquals(provider, h.options(face).icons[slot.id])
        }
        compose.onNodeWithTag("palette-install").assertIsNotEnabled()
    }
}
