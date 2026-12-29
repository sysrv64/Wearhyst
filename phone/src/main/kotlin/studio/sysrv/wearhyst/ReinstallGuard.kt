// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import java.io.File
import java.security.MessageDigest

internal data class PackageState(val path:String,val sha256:String)
internal data class ReinstallToken(val pkg:String,val user:Int,val serial:String,val transport:Long,
    val old:PackageState,val newSha256:String)

internal sealed interface InstallResult {
    data object Installed:InstallResult
    data class Conflict(val token:ReinstallToken):InstallResult
}

internal enum class ReinstallOutcome { INSTALLED, UNCHANGED, REMOVED_INSTALL_FAILED, UNKNOWN, RESTORED_APK }

internal data class PaletteResetAdbSnapshot(val pkg:String,val user:Int,val serial:String,val transport:Long,
                                            val old:PackageState) {
    fun token(newSha256:String)=ReinstallToken(pkg,user,serial,transport,old,newSha256)
}

/** Restoring is safe only when our confirmed removal succeeded and the
 * exact package is still absent on the same authenticated watch/user.
 * It restores the APK, never deleted instance configuration or data. */
internal fun restorePaletteApkIfAbsent(
    outcome:ReinstallOutcome,removedByUs:Boolean,token:ReinstallToken,
    sameSession:()->Boolean,current:()->PackageState?,installBackup:()->Boolean
):ReinstallOutcome {
    if(outcome!=ReinstallOutcome.REMOVED_INSTALL_FAILED || !removedByUs)return outcome
    return try {
        if(!sameSession() || current()!=null || !sameSession())return ReinstallOutcome.UNKNOWN
        if(!installBackup()) {
            if(sameSession() && current()==null)ReinstallOutcome.REMOVED_INSTALL_FAILED else ReinstallOutcome.UNKNOWN
        }else if(sameSession() && current()?.sha256==token.old.sha256)ReinstallOutcome.RESTORED_APK
        else ReinstallOutcome.UNKNOWN
    }catch(_:Exception){ReinstallOutcome.UNKNOWN}
}

/** Exact pm failure status; no locale-dependent prose or generic failures trigger uninstall. */
internal fun signerConflict(exitCode:Int,out:String,err:String):Boolean =
    exitCode>0 && (out+"\n"+err).lineSequence().any {
        it.trim().matches(Regex("Failure \\[INSTALL_FAILED_UPDATE_INCOMPATIBLE(?:: [^\\r\\n]*)?\\]"))
    }

internal fun apkDigest(apk:File):String {
    require(apk.isFile && apk.length() in 1..(64L shl 20))
    val digest=MessageDigest.getInstance("SHA-256")
    apk.inputStream().use { input ->
        val bytes=ByteArray(64*1024)
        while(true){val n=input.read(bytes);if(n<0)break;digest.update(bytes,0,n)}
    }
    return digest.digest().joinToString(""){"%02x".format(it)}
}

/** A single explicitly confirmed delete/install transaction. All facts are
 * re-read after staging the new bytes; no silent retry and no unrelated IDs. */
internal interface ReinstallRemote {
    fun sameSession(token:ReinstallToken):Boolean
    fun packageState(pkg:String):PackageState?
    fun uninstall(pkg:String):Boolean
    fun install():Boolean
}

internal fun replaceConfirmed(token:ReinstallToken, stagedSha256:String, remote:ReinstallRemote):ReinstallOutcome {
    if(stagedSha256!=token.newSha256)return ReinstallOutcome.UNCHANGED
    var attempted=false
    var installAttempted=false
    return try {
        if(!remote.sameSession(token)||remote.packageState(token.pkg)!=token.old||!remote.sameSession(token))
            return ReinstallOutcome.UNCHANGED
        attempted=true
        val removed=remote.uninstall(token.pkg)
        if(!remote.sameSession(token))return ReinstallOutcome.UNKNOWN
        val remaining=remote.packageState(token.pkg)
        if(remaining!=null)return if(remaining==token.old)ReinstallOutcome.UNCHANGED else ReinstallOutcome.UNKNOWN
        // If uninstall reported failure but the package disappeared externally,
        // do not automatically install when its absence is not attributable to us.
        if(!removed)return ReinstallOutcome.REMOVED_INSTALL_FAILED
        if(!remote.sameSession(token))return ReinstallOutcome.UNKNOWN
        installAttempted=true
        if(!remote.install()) {
            if(!remote.sameSession(token))ReinstallOutcome.UNKNOWN
            else if(remote.packageState(token.pkg)==null)ReinstallOutcome.REMOVED_INSTALL_FAILED
            else ReinstallOutcome.UNKNOWN
        } else if(remote.sameSession(token) && remote.packageState(token.pkg)?.sha256==token.newSha256)
            ReinstallOutcome.INSTALLED
        else ReinstallOutcome.UNKNOWN
    }catch(_:Exception){
        if(!attempted)ReinstallOutcome.UNCHANGED
        else try {
            if(!remote.sameSession(token))ReinstallOutcome.UNKNOWN
            else {
                val state=remote.packageState(token.pkg)
                when {
                    state==null -> ReinstallOutcome.REMOVED_INSTALL_FAILED
                    // Fresh-style reset can reinstall byte-identical APKs.
                    // A matching digest is not proof if uninstall failed and
                    // we never observed absence before attempting install.
                    installAttempted && state.sha256==token.newSha256 -> ReinstallOutcome.INSTALLED
                    !installAttempted && state==token.old -> ReinstallOutcome.UNCHANGED
                    else -> ReinstallOutcome.UNKNOWN
                }
            }
        }catch(_:Exception){ReinstallOutcome.UNKNOWN}
    }
}
