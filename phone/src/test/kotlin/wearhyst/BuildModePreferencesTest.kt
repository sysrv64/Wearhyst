// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import android.app.Application
import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Exercise the real app's preference entry point and operation guard. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BuildModePreferencesTest {
    private lateinit var app: Application
    private val stores = mutableListOf<ViewModelStore>()
    private val prefs get() = app.getSharedPreferences("preferences", Context.MODE_PRIVATE)

    @Before
    fun setup() {
        app = RuntimeEnvironment.getApplication()
        prefs.edit().clear().commit()
    }

    @After
    fun cleanup() {
        stores.forEach(ViewModelStore::clear)
        prefs.edit().clear().commit()
    }

    private fun home(): Home {
        val store = ViewModelStore().also(stores::add)
        // The singleton factory can retain a previous Robolectric application's
        // context across methods in a reused sandbox. Bind this fixture directly.
        val model = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))[
            Home::class.java]
        assertSame(app, model.app)
        return model
    }

    @Test
    fun defaultOffAndIndependentSavedMotionRoundTrip() {
        val initial = home()
        assertFalse(initial.economyBuild)
        assertFalse(initial.smoothMotion)
        assertFalse(initial.effectiveSmoothMotion)

        initial.updateSmoothMotion(true)
        assertTrue(initial.effectiveSmoothMotion)
        initial.updateEconomyBuild(true)
        assertTrue(initial.economyBuild)
        assertTrue(initial.smoothMotion)
        assertFalse(initial.effectiveSmoothMotion)

        val reopened = home()
        assertTrue(reopened.economyBuild)
        assertTrue(reopened.smoothMotion)
        assertFalse(reopened.effectiveSmoothMotion)
        reopened.updateSmoothMotion(false) // disabled while Economy is selected
        assertTrue(reopened.smoothMotion)
        reopened.updateEconomyBuild(false)
        assertFalse(reopened.economyBuild)
        assertTrue(reopened.effectiveSmoothMotion)
        assertTrue(home().smoothMotion)
        assertFalse(home().economyBuild)
    }

    @Test
    fun oldPreferenceAndMalformedEconomyValueFailSafely() {
        assertTrue(
            prefs.edit().putBoolean("smooth.motion", true).putString("build.economy", "bad").commit()
        )
        assertEquals(true, prefs.all["smooth.motion"])
        assertEquals("bad", prefs.all["build.economy"])
        assertEquals(BuildMode(smoothMotion = true), BuildMode.load(prefs))
        val h = home()
        assertTrue(h.smoothMotion)
        assertFalse(h.economyBuild)
        assertTrue(h.effectiveSmoothMotion)
        h.updateEconomyBuild(true)
        assertTrue(home().economyBuild)
    }

    @Test
    fun modeCannotChangeDuringBuildOrTransportWork() {
        val h = home()
        h.work = Work(R.string.build)
        h.updateEconomyBuild(true)
        h.updateSmoothMotion(true)
        assertFalse(h.economyBuild)
        assertFalse(h.smoothMotion)
        h.work = null
        h.updateEconomyBuild(true)
        assertTrue(h.economyBuild)
    }
}
