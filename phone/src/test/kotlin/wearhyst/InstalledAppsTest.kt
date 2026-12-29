// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import com.google.android.gms.wearable.Node
import org.junit.Assert.*
import org.junit.Test
import studio.sysrv.wearos.toolkit.WatchProfile

class InstalledAppsTest {
    private val node = object: Node {
        override fun getId() = "watch"
        override fun getDisplayName() = "Watch"
        override fun isNearby() = true
    }
    private val current = "studio.sysrv.wearhyst.local.sling"
    private val old = "studio.sysrv.wearhyst.local.retired"
    private val push = "studio.sysrv.wearhyst.watchfacepush.sling"
    @Test fun searchMatchesNamesAndExactPackageTokensWithoutDuplication() {
        val names = mapOf(current to "Sling", old to "Old face", push to "Sling")
        val all = listOf(current, old, push, old)
        val label: (String) -> String = { names[it] ?: it }
        assertEquals(listOf(old,current,push), filterInstalledPackages(all, "", label))
        assertEquals(listOf(current,push), filterInstalledPackages(all, " SLING ", label))
        assertEquals(listOf(current), filterInstalledPackages(all, "sling local", label))
        assertEquals(listOf(old), filterInstalledPackages(all, "OLD  face", label))
        assertTrue(filterInstalledPackages(all, "no match", label).isEmpty())
    }
    @Test fun removalRequiresCurrentOwnershipAndSupportedRoute() {
        val w = Watch(node, WatchProfile(36,pushApiAvailable=true), 1, listOf(current,old), 1, listOf(push))
        assertFalse(canUninstallInstalled(w,current,true,true))
        assertTrue(canUninstallInstalled(w.copy(protocol=2),current,true,true))
        assertFalse(canUninstallInstalled(w.copy(protocol=2),push,true,true))
        assertFalse(canUninstallInstalled(w.copy(protocol=2),current,false,true))
        assertFalse(canUninstallInstalled(w.copy(protocol=2),current,true,false))
        assertTrue(canUninstallInstalled(w.copy(installed=listOf(current)),current,true,true))
        assertTrue(canUninstallInstalled(w.copy(profile=WatchProfile(35,pushApiAvailable=false)),old,true,true))
    }
    @Test fun backRoutingPreservesNestedSettingsHierarchy() {
        assertEquals(SettingsSection.INSTALLED_APPS,SettingsSection.INSTALLED_APP_INFO.parent)
        assertEquals(SettingsSection.CONNECTION,SettingsSection.INSTALLED_APPS.parent)
        assertEquals(SettingsSection.ROOT,SettingsSection.CONNECTION.parent)
    }
}
