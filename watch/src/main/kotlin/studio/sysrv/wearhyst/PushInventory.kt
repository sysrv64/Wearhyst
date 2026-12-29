// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import kotlinx.coroutines.CancellationException
import java.security.MessageDigest

/** Platform ownership, never local phone cache, defines manageable slots. */
internal data class PushSlot(val slotId:String,val packageName:String,val versionCode:Long)
internal data class PushStatus(val free:Int,val slots:List<PushSlot>) {
    init {
        require(free>=0)
        require(slots.map{it.slotId}.distinct().size==slots.size)
    }
}

/** Exact staged archive digest check. Reset alone adds this protocol field;
 * ordinary protocol-2 update traffic remains byte-for-byte compatible. */
internal fun resetDigestMatches(expected:String,actual:ByteArray):Boolean {
    if(!expected.matches(Regex("[a-f0-9]{64}")) || actual.size!=32)return false
    val bytes=expected.chunked(2).map{it.toInt(16).toByte()}.toByteArray()
    return MessageDigest.isEqual(bytes,actual)
}

internal enum class PushResetOutcome { INSTALLED, UNCHANGED, REMOVED_INSTALL_FAILED, UNKNOWN }

/** Re-read platform state before each potentially destructive call.
 * Do not delete a newly installed replacement occupying a formerly observed slot.
 */
internal class PushInventory(
    private val list:suspend ()->PushStatus,
    private val remove:suspend (String)->Unit,
    private val settle:suspend (Long)->Unit
) {
    suspend fun status()=list()

    suspend fun removeOne(pkg:String):PushStatus {
        require(pkg.isNotBlank() && pkg.length<=255 && '|' !in pkg)
        val before=list()
        // Idempotent retry after a lost response: absent means already removed.
        val current=before.slots.filter{it.packageName==pkg}
        require(current.size<=1){"Ambiguous installed package"}
        if(current.isEmpty())return before
        return removeTargets(current)
    }

    suspend fun removeAll(expected:Set<String>):PushStatus {
        val before=list()
        require(expected==before.slots.map{it.packageName}.toSet()){"Installed slots changed"}
        return removeTargets(before.slots)
    }

    /**
     * The caller must stage and validate the new APK before invoking this.
     * No deletion if the owned slot changed or is ambiguous. Add only after
     * the specific removal completed and the package is confirmed absent.
     * Push provides no supported old-APK/style rollback operation.
     */
    suspend fun resetOwned(expected:PushSlot,install:suspend ()->PushSlot):PushResetOutcome {
        var attempted=false
        var removed=false
        return try {
            val before=list()
            if(before.slots.filter{it.packageName==expected.packageName}!=listOf(expected))
                return PushResetOutcome.UNCHANGED
            // Re-read immediately before the mutation even though callers
            // serialize their own channels; platform/user changes may race.
            if(list().slots.filter{it.packageName==expected.packageName}!=listOf(expected))
                return PushResetOutcome.UNCHANGED
            attempted=true
            remove(expected.slotId)
            val after=awaitRemoval(expected)
            if(after.slots.any{it.packageName==expected.packageName})return PushResetOutcome.UNKNOWN
            removed=true
            if(after.free<=0)return PushResetOutcome.REMOVED_INSTALL_FAILED
            val installed=install()
            if(installed.packageName!=expected.packageName)return PushResetOutcome.UNKNOWN
            var verified=list()
            for(wait in listOf(150L,350L,700L,1200L)) {
                if(verified.slots.filter{it.packageName==expected.packageName}==listOf(installed))
                    return PushResetOutcome.INSTALLED
                settle(wait)
                verified=list()
            }
            if(verified.slots.filter{it.packageName==expected.packageName}==listOf(installed))
                PushResetOutcome.INSTALLED else PushResetOutcome.UNKNOWN
        } catch(e:CancellationException){throw e}
        catch(_:Exception) {
            if(!attempted)PushResetOutcome.UNCHANGED
            else try {
                val current=list().slots.filter{it.packageName==expected.packageName}
                if(current.isEmpty())PushResetOutcome.REMOVED_INSTALL_FAILED
                else if(!removed && current==listOf(expected))PushResetOutcome.UNCHANGED
                else PushResetOutcome.UNKNOWN
            }catch(e:CancellationException){throw e}
            catch(_:Exception){PushResetOutcome.UNKNOWN}
        }
    }

    private suspend fun removeTargets(targets:List<PushSlot>):PushStatus {
        var state=list()
        for(target in targets) {
            val live=state.slots.firstOrNull{it.slotId==target.slotId}
            if(live==null) {
                check(state.slots.none{it.packageName==target.packageName}){"Installed slot changed"}
                continue
            }
            check(live==target){"Installed slot changed"}
            remove(target.slotId)
            state=awaitRemoval(target)
        }
        check(state.slots.none{candidate->targets.any{it.packageName==candidate.packageName}}){"Removal not confirmed"}
        return state
    }

    private suspend fun awaitRemoval(target:PushSlot):PushStatus {
        var state=list()
        for(wait in listOf(150L,350L,700L,1200L)) {
            if(state.slots.none{it.slotId==target.slotId && it.packageName==target.packageName})return state
            settle(wait)
            state=list()
        }
        check(state.slots.none{it.slotId==target.slotId && it.packageName==target.packageName}){"Removal not confirmed"}
        return state
    }
}
