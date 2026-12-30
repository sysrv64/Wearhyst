// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import android.app.Application
import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.google.android.gms.wearable.Node
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import studio.sysrv.wearos.toolkit.WatchProfile

/** Verify the actual Android preference entry point, not just the pure anchor resolver. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[36])
class CatalogueNavigationPersistenceTest {
    private lateinit var app:Application
    private val stores=mutableListOf<ViewModelStore>()

    @Before fun prepare() {
        app=RuntimeEnvironment.getApplication()
        app.getSharedPreferences("preferences",Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun home():Home {
        val store=ViewModelStore().also{stores.add(it)}
        return ViewModelProvider(store,ViewModelProvider.AndroidViewModelFactory.getInstance(app))[Home::class.java]
    }

    @After fun close() {
        stores.forEach(ViewModelStore::clear)
        app.getSharedPreferences("preferences",Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun filterAndEachViewportPersistAcrossNewViewModels() {
        val first=home()
        val all=CatalogueViewport(catalogueFaceKey("crosslight"),14,21)
        val analog=CatalogueViewport(catalogueFaceKey("capstan"),3,99)
        first.selectCatalogueFilter(CatalogueFilter.ANALOG)
        first.saveCatalogueViewport(CatalogueFilter.ALL,all)
        first.saveCatalogueViewport(CatalogueFilter.ANALOG,analog)
        val reopened=home()
        assertEquals(CatalogueFilter.ANALOG,reopened.catalogueFilter)
        assertEquals(all,reopened.catalogueViewport(CatalogueFilter.ALL))
        assertEquals(analog,reopened.catalogueViewport(CatalogueFilter.ANALOG))
        assertEquals(CatalogueViewport(),reopened.catalogueViewport(CatalogueFilter.DIGITAL))
        assertEquals(CatalogueViewport(),reopened.catalogueViewport(CatalogueFilter.INSTALLED))
    }

    @Test fun explicitDisconnectResetsTransientPagesWithoutLosingCataloguePosition() {
        val h=home()
        h.watch=Watch(object:Node{
            override fun getId()="qa-watch"
            override fun getDisplayName()="Test watch"
            override fun isNearby()=true
        },WatchProfile(36,pushApiAvailable=true),1,emptyList())
        val position=CatalogueViewport(catalogueFaceKey("raster"),9,37)
        h.selectCatalogueFilter(CatalogueFilter.DIGITAL)
        h.saveCatalogueViewport(CatalogueFilter.DIGITAL,position)
        val before=h.navigationEpoch
        h.disconnect()
        assertNull(h.watch)
        assertEquals(before+1,h.navigationEpoch)
        val reopened=home()
        assertEquals(before+1,reopened.navigationEpoch)
        assertEquals(CatalogueFilter.DIGITAL,reopened.catalogueFilter)
        assertEquals(position,reopened.catalogueViewport(CatalogueFilter.DIGITAL))
    }

    @Test fun malformedOrUnsupportedStoredNavigationValuesAreSafe() {
        app.getSharedPreferences("preferences",Context.MODE_PRIVATE).edit()
            .putString("catalogue.filter","future-filter")
            .putInt("catalogue.viewport.ALL.index",Int.MAX_VALUE)
            .putInt("catalogue.viewport.ALL.offset",-20)
            .putString("catalogue.viewport.ALL.key","x".repeat(800)).commit()
        val reopened=home()
        assertEquals(CatalogueFilter.ALL,reopened.catalogueFilter)
        assertEquals(CatalogueViewport(null,4096,0),reopened.catalogueViewport(CatalogueFilter.ALL))
    }
    @Test fun authenticatedCatalogueIsBrowsableWithoutWatchAndAfterDisconnect() {
        // This integration case deliberately uses a verified local fixture;
        // a no-bundle build must not make a network request in unit tests.
        org.junit.Assume.assumeTrue(app.assets.list("")?.contains("catalogue.whc") == true)
        val h = home()
        kotlinx.coroutines.runBlocking {
            val file = Library(app).open {}
            val count = file.faces.size
            h.activate(file, null)
            assertTrue(h.catalogueReady)
            assertEquals(WatchScreen.CATALOGUE, h.watchScreen)
            assertNull(h.watch)
            assertFalse(h.connected)
            assertEquals(count, h.faces.size)
            assertNotNull(h.preview(h.faces.first().id))

            val profile = WatchProfile(36, pushApiAvailable = true)
            val watch = Watch(object : Node {
                override fun getId() = "watch-fixture"
                override fun getDisplayName() = "Fixture"
                override fun isNearby() = false
            }, profile, 1, emptyList())
            h.activate(file, watch)
            h.disconnect()
            assertNull(h.watch)
            assertFalse(h.connected)
            assertEquals(WatchScreen.CATALOGUE, h.watchScreen)
            assertEquals(count, h.faces.size)
        }
    }

    @Test fun styleAndTypeRestoreIndependentlyWithTheirOwnAnchors() {
        val initial=home()
        val styles = listOf(styleFixture("industrial", "capstan"), styleFixture("classic", "detent"), styleFixture("scientific", "nodal"))
        initial.setCatalogueStyles(styles)
        val classic=CatalogueViewport(catalogueFaceKey("detent"),2,18)
        val industrial=CatalogueViewport(catalogueFaceKey("capstan"),3,21)
        initial.selectCatalogueFilter(CatalogueFilter.ANALOG)
        initial.selectCatalogueStyle(CatalogueStyle.saved("industrial"))
        initial.saveCatalogueViewport(CatalogueFilter.ANALOG,industrial,CatalogueStyle.saved("industrial"))
        initial.saveCatalogueViewport(CatalogueFilter.ANALOG,classic,CatalogueStyle.saved("classic"))
        val restored=home()
        restored.setCatalogueStyles(styles)
        assertEquals(CatalogueFilter.ANALOG,restored.catalogueFilter)
        assertEquals(CatalogueStyle.saved("industrial"),restored.catalogueStyle)
        assertEquals(industrial,restored.catalogueViewport(CatalogueFilter.ANALOG,CatalogueStyle.saved("industrial")))
        assertEquals(classic,restored.catalogueViewport(CatalogueFilter.ANALOG,CatalogueStyle.saved("classic")))
        assertEquals(CatalogueViewport(),restored.catalogueViewport(CatalogueFilter.ANALOG))
        restored.selectCatalogueStyle(CatalogueStyle.saved("scientific"))
        val empty=catalogueItemKeys(emptyList(),emptyList())
        restored.saveCatalogueViewport(CatalogueFilter.ANALOG,CatalogueViewport().resolve(empty),CatalogueStyle.saved("scientific"))
        restored.selectCatalogueStyle(CatalogueStyle.saved("industrial"))
        val industrialKeys=catalogueItemKeys(emptyList(),listOf("hopper","capstan","pluck"))
        assertEquals(CatalogueViewport(catalogueFaceKey("capstan"),3,21),
            restored.catalogueViewport(CatalogueFilter.ANALOG,CatalogueStyle.saved("industrial")).resolve(industrialKeys))
        restored.selectCatalogueStyle(CatalogueStyle.ALL)
        assertEquals(CatalogueFilter.ANALOG,restored.catalogueFilter)
    }
}
