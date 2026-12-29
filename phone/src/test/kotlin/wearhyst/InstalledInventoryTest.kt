package studio.sysrv.wearhyst

import org.junit.Assert.*
import org.junit.Test

class InstalledInventoryTest {
    private val current="studio.sysrv.wearhyst.local.sling"
    private val old="studio.sysrv.wearhyst.local.retired_face"
    private val push="studio.sysrv.wearhyst.watchfacepush.sling"
    private val direct="studio.sysrv.quartet.sling"
    @Test fun noHistoryNeededAndAllRoutesRecognized(){
        val output=listOf(current,old,push,direct,"studio.sysrv.wearhyst","studio.sysrv.quartet.other",
            "studio.sysrv.wearhyst.local.sling;rm","studio.sysrv.wearhyst.local.sling.extra",current)
            .joinToString("\n") {"package:$it"}
        assertEquals(listOf(current,old,push,direct).sorted(),InstalledInventory.parse(output,setOf(direct)))
    }
    @Test fun onlyConfirmedAndStillInstalledMayBeRemoved(){
        assertEquals(listOf(current),InstalledInventory.eligibleRemoval(setOf(current,old),setOf(current,push)))
        assertTrue(InstalledInventory.eligibleRemoval(setOf(old),setOf(push)).isEmpty())
    }
    @Test fun standaloneRequiresAuthenticatedCatalogueIdentity(){
        assertFalse(InstalledInventory.owns(direct,emptySet()))
        assertTrue(InstalledInventory.owns(direct,setOf(direct)))
        assertFalse(InstalledInventory.owns("com.android.settings",setOf(direct)))
    }
    @Test fun malformedNeverBecomesShellArgument(){
        for(pkg in listOf("a.b;whoami","a.b\npackage:c.d","a..b","a.b/../c","foo","a.1")){
            assertFalse(pkg,InstalledInventory.valid(pkg))
        }
    }
}
