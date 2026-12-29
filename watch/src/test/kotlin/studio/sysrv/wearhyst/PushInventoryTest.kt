// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PushInventoryTest {
    private val a=PushSlot("slot-a","studio.sysrv.wearhyst.watchfacepush.folio",1)
    private val b=PushSlot("slot-b","studio.wearquartet.downlink",9)
    private class Fake(initial:List<PushSlot>) {
        var slots=initial
        var calls=0
        val removed=mutableListOf<String>()
        var beforeList:(Int)->Unit={}
        var onRemove:(String)->Unit={id->slots=slots.filter{it.slotId!=id}}
        val api=PushInventory(
            list={beforeList(++calls);PushStatus(3-slots.size,slots.toList())},
            remove={id->removed.add(id);onRemove(id)},
            settle={}
        )
    }
    @Test fun singleLeavesOtherOwnedFace():Unit=runBlocking {
        val f=Fake(listOf(a,b))
        assertEquals(listOf(b),f.api.removeOne(a.packageName).slots)
        assertEquals(listOf(a.slotId),f.removed)
    }
    @Test fun absentIsIdempotent():Unit=runBlocking {
        val f=Fake(listOf(b))
        assertEquals(listOf(b),f.api.removeOne(a.packageName).slots)
        assertTrue(f.removed.isEmpty())
    }
    @Test fun historicalPackageNamesAreManaged():Unit=runBlocking {
        val f=Fake(listOf(b))
        assertEquals(listOf(b),f.api.status().slots)
        assertTrue(f.api.removeOne(b.packageName).slots.isEmpty())
    }
    @Test fun staleBulkRefused():Unit=runBlocking {
        val f=Fake(listOf(a,b))
        try { f.api.removeAll(setOf(a.packageName));fail() } catch(_:IllegalArgumentException){}
        assertTrue(f.removed.isEmpty())
    }
    @Test fun replacementInSameSlotNotDeleted():Unit=runBlocking {
        val f=Fake(listOf(a))
        f.beforeList={if(it==2)f.slots=listOf(b.copy(slotId=a.slotId))}
        try { f.api.removeOne(a.packageName);fail() } catch(_:IllegalStateException){}
        assertTrue(f.removed.isEmpty())
    }
    @Test fun newVersionNotDeleted():Unit=runBlocking {
        val f=Fake(listOf(a))
        f.beforeList={if(it==2)f.slots=listOf(a.copy(versionCode=2))}
        try { f.api.removeOne(a.packageName);fail() } catch(_:IllegalStateException){}
        assertTrue(f.removed.isEmpty())
    }
    @Test fun eventuallyConsistentInventory():Unit=runBlocking {
        val f=Fake(listOf(a))
        f.onRemove={}
        f.beforeList={if(it==5)f.slots=emptyList()}
        assertTrue(f.api.removeOne(a.packageName).slots.isEmpty())
        assertEquals(5,f.calls)
    }
    @Test fun nonRemovalNeverInventsSuccess():Unit=runBlocking {
        val f=Fake(listOf(a))
        f.onRemove={}
        try { f.api.removeOne(a.packageName);fail() } catch(_:IllegalStateException){}
        assertEquals(7,f.calls)
        assertEquals(listOf(a),f.slots)
    }
    @Test fun partialBulkFailurePreservesRemaining():Unit=runBlocking {
        val f=Fake(listOf(a,b))
        f.onRemove={id->if(id==b.slotId)error("platform failure") else f.slots=f.slots.filter{it.slotId!=id}}
        try { f.api.removeAll(setOf(a.packageName,b.packageName));fail() } catch(_:IllegalStateException){}
        assertEquals(listOf(a.slotId,b.slotId),f.removed)
        assertEquals(listOf(b),f.api.status().slots)
    }
    @Test fun duplicatePackageAmbiguous():Unit=runBlocking {
        val f=Fake(listOf(a,a.copy(slotId=b.slotId)))
        try { f.api.removeOne(a.packageName);fail() } catch(_:IllegalArgumentException){}
        assertTrue(f.removed.isEmpty())
    }
    @Test fun freshResetOnlyRemovesConfirmedSlotAndAddsAfterAbsence():Unit=runBlocking {
        val f=Fake(listOf(a,b));val replacement=a.copy(slotId="fresh")
        var installed=0
        val result=f.api.resetOwned(a){
            assertEquals(listOf(b),f.slots)
            installed++
            f.slots=f.slots+replacement
            replacement
        }
        assertEquals(PushResetOutcome.INSTALLED,result)
        assertEquals(listOf(a.slotId),f.removed)
        assertEquals(1,installed)
        assertEquals(listOf(b,replacement),f.slots)
    }
    @Test fun freshResetRejectsStaleOrChangedSlotBeforeRemoving():Unit=runBlocking {
        val f=Fake(listOf(a))
        f.beforeList={if(it==2)f.slots=listOf(a.copy(versionCode=2))}
        assertEquals(PushResetOutcome.UNCHANGED,f.api.resetOwned(a){error("must not add")})
        assertTrue(f.removed.isEmpty())
    }
    @Test fun freshResetRejectsAmbiguousPackage():Unit=runBlocking {
        val f=Fake(listOf(a,a.copy(slotId="other")))
        assertEquals(PushResetOutcome.UNCHANGED,f.api.resetOwned(a){error("must not add")})
        assertTrue(f.removed.isEmpty())
    }
    @Test fun freshResetNeverAddsAfterRefusedRemoval():Unit=runBlocking {
        val f=Fake(listOf(a));f.onRemove={error("refused")}
        assertEquals(PushResetOutcome.UNCHANGED,f.api.resetOwned(a){error("must not add")})
        assertEquals(listOf(a),f.slots)
    }
    @Test fun freshResetReportsFailureAfterRemoval():Unit=runBlocking {
        val f=Fake(listOf(a))
        assertEquals(PushResetOutcome.REMOVED_INSTALL_FAILED,f.api.resetOwned(a){error("validator expired")})
        assertTrue(f.slots.isEmpty())
        assertEquals(listOf(a.slotId),f.removed)
    }
    @Test fun freshResetDoesNotDeleteNewExternalPackage():Unit=runBlocking {
        val f=Fake(listOf(a));f.onRemove={f.slots=listOf(a.copy(slotId="external",versionCode=2))}
        assertEquals(PushResetOutcome.UNKNOWN,f.api.resetOwned(a){error("must not add")})
        assertEquals(1,f.removed.size)
        assertEquals("external",f.slots.single().slotId)
    }
    @Test fun freshResetDoesNotClaimSuccessWithoutObservedNewSlot():Unit=runBlocking {
        val f=Fake(listOf(a))
        assertEquals(PushResetOutcome.UNKNOWN,f.api.resetOwned(a){a.copy(slotId="missing")})
        assertTrue(f.slots.isEmpty())
    }
    @Test fun resetPayloadDigestRejectsCorruptedOrMalformedArchiveClaim() {
        val bytes="staged signed watch face".toByteArray()
        val digest=java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        val expected=digest.joinToString(""){"%02x".format(it)}
        assertTrue(resetDigestMatches(expected,digest))
        assertFalse(resetDigestMatches(expected,digest.clone().apply{this[0]=(this[0].toInt() xor 1).toByte()}))
        assertFalse(resetDigestMatches("0".repeat(63),digest))
        assertFalse(resetDigestMatches(expected,ByteArray(31)))
        assertFalse(resetDigestMatches("Z".repeat(64),digest))
    }
}
