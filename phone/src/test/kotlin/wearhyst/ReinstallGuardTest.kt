// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import org.junit.Assert.*
import org.junit.Test

class ReinstallGuardTest {
    private val old=PackageState("/data/app/old/base.apk","a".repeat(64))
    private val fresh=PackageState("/data/app/new/base.apk","b".repeat(64))
    private val pkg="studio.sysrv.wearhyst.local.face"
    private val token=ReinstallToken(pkg,0,"watch",1,old,fresh.sha256)
    private inner class Remote:ReinstallRemote {
        var same=true
        var state:PackageState?=old
        var uninstallOk=true
        var installOk=true
        var disappearOnUninstallFailure=false
        var disconnectOnUninstall=false
        var throwOnInstall=false
        var wrongOnInstall=false
        val calls=mutableListOf<String>()
        override fun sameSession(token:ReinstallToken)=same
        override fun packageState(pkg:String)=state.also{assertEquals(this@ReinstallGuardTest.pkg,pkg)}
        override fun uninstall(pkg:String):Boolean {
            assertEquals(this@ReinstallGuardTest.pkg,pkg)
            calls+="uninstall"
            if(uninstallOk||disappearOnUninstallFailure)state=null
            if(disconnectOnUninstall)same=false
            return uninstallOk
        }
        override fun install():Boolean{
            calls+="install"
            if(throwOnInstall)throw IllegalStateException()
            if(installOk)state=if(wrongOnInstall)old else fresh
            return installOk
        }
    }
    @Test fun exactPlatformConflictOnly() {
        assertTrue(signerConflict(1,"Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: signatures do not match]",""))
        assertTrue(signerConflict(1,"","Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]"))
        assertFalse(signerConflict(0,"Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]",""))
        assertFalse(signerConflict(-1,"Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]",""))
        assertFalse(signerConflict(1,"Failure [INSTALL_FAILED_VERSION_DOWNGRADE]",""))
        assertFalse(signerConflict(1,"untrusted message INSTALL_FAILED_UPDATE_INCOMPATIBLE",""))
    }
    @Test fun verifiedReplacementUsesOneExactPackage(){
        val r=Remote()
        assertEquals(ReinstallOutcome.INSTALLED,replaceConfirmed(token,fresh.sha256,r))
        assertEquals(listOf("uninstall","install"),r.calls)
    }
    @Test fun changedOldBaseCannotBeRemoved(){
        val r=Remote();r.state=old.copy(path="/data/app/reinstalled/base.apk")
        assertEquals(ReinstallOutcome.UNCHANGED,replaceConfirmed(token,fresh.sha256,r));assertTrue(r.calls.isEmpty())
    }
    @Test fun changedOldHashCannotBeRemoved(){
        val r=Remote();r.state=old.copy(sha256="c".repeat(64))
        assertEquals(ReinstallOutcome.UNCHANGED,replaceConfirmed(token,fresh.sha256,r));assertTrue(r.calls.isEmpty())
    }
    @Test fun changedOrMissingPreparedBytesNeverUninstall(){
        val r=Remote()
        assertEquals(ReinstallOutcome.UNCHANGED,replaceConfirmed(token,"c".repeat(64),r));assertTrue(r.calls.isEmpty())
    }
    @Test fun staleSessionNeverUninstall(){
        val r=Remote();r.same=false
        assertEquals(ReinstallOutcome.UNCHANGED,replaceConfirmed(token,fresh.sha256,r));assertTrue(r.calls.isEmpty())
    }
    @Test fun refusedUninstallNeverInstalls(){
        val r=Remote();r.uninstallOk=false
        assertEquals(ReinstallOutcome.UNCHANGED,replaceConfirmed(token,fresh.sha256,r));assertEquals(listOf("uninstall"),r.calls)
    }
    @Test fun externalRemovalAfterRefusalNeverInstalls(){
        val r=Remote();r.uninstallOk=false;r.disappearOnUninstallFailure=true
        assertEquals(ReinstallOutcome.REMOVED_INSTALL_FAILED,replaceConfirmed(token,fresh.sha256,r));assertEquals(listOf("uninstall"),r.calls)
    }
    @Test fun droppedConnectionAfterUninstallIsUnknownAndNoReplay(){
        val r=Remote();r.disconnectOnUninstall=true
        assertEquals(ReinstallOutcome.UNKNOWN,replaceConfirmed(token,fresh.sha256,r));assertEquals(listOf("uninstall"),r.calls)
    }
    @Test fun failedInstallAfterRemovalIsExplicit(){
        val r=Remote();r.installOk=false
        assertEquals(ReinstallOutcome.REMOVED_INSTALL_FAILED,replaceConfirmed(token,fresh.sha256,r));assertEquals(listOf("uninstall","install"),r.calls)
    }
    @Test fun exceptionAfterRemovalIsNotFakeSuccess(){
        val r=Remote();r.throwOnInstall=true
        assertEquals(ReinstallOutcome.REMOVED_INSTALL_FAILED,replaceConfirmed(token,fresh.sha256,r))
    }
    @Test fun unexpectedInstalledBytesAreNotSuccess(){
        val r=Remote();r.wrongOnInstall=true
        assertEquals(ReinstallOutcome.UNKNOWN,replaceConfirmed(token,fresh.sha256,r))
    }
    @Test fun freshResetRestoresOnlyExactBackupAfterConfirmedRemoval() {
        var state:PackageState?=null
        var attempts=0
        val result=restorePaletteApkIfAbsent(ReinstallOutcome.REMOVED_INSTALL_FAILED,true,token,{true},{state}){
            attempts++;state=old.copy(path="/data/app/restored/base.apk");true
        }
        assertEquals(ReinstallOutcome.RESTORED_APK,result)
        assertEquals(1,attempts)
    }
    @Test fun freshResetDoesNotRestoreAfterExternalRemovalOrAmbiguousOutcome() {
        assertEquals(ReinstallOutcome.REMOVED_INSTALL_FAILED,
            restorePaletteApkIfAbsent(ReinstallOutcome.REMOVED_INSTALL_FAILED,false,token,{true},{null}){error("unexpected restore")})
        assertEquals(ReinstallOutcome.UNKNOWN,
            restorePaletteApkIfAbsent(ReinstallOutcome.UNKNOWN,true,token,{true},{null}){error("unexpected restore")})
    }
    @Test fun freshResetDoesNotOverwriteUnexpectedPackageOrCrossSession() {
        assertEquals(ReinstallOutcome.UNKNOWN,
            restorePaletteApkIfAbsent(ReinstallOutcome.REMOVED_INSTALL_FAILED,true,token,{true},{fresh}){error("unexpected restore")})
        assertEquals(ReinstallOutcome.UNKNOWN,
            restorePaletteApkIfAbsent(ReinstallOutcome.REMOVED_INSTALL_FAILED,true,token,{false},{null}){error("unexpected restore")})
    }
    @Test fun freshResetReportsWrongBackupAndRestoreFailureHonestly() {
        var state:PackageState?=null
        assertEquals(ReinstallOutcome.UNKNOWN,
            restorePaletteApkIfAbsent(ReinstallOutcome.REMOVED_INSTALL_FAILED,true,token,{true},{state}){
                state=fresh;true
            })
        assertEquals(ReinstallOutcome.REMOVED_INSTALL_FAILED,
            restorePaletteApkIfAbsent(ReinstallOutcome.REMOVED_INSTALL_FAILED,true,token,{true},{null}){false})
    }
    @Test fun identicalApkCannotClaimFreshInstallWhenUninstallThrows() {
        val sameApk=token.copy(newSha256=old.sha256)
        var installCalls=0
        val remote=object:ReinstallRemote {
            override fun sameSession(token:ReinstallToken)=true
            override fun packageState(pkg:String)=old
            override fun uninstall(pkg:String):Boolean=error("platform refused")
            override fun install():Boolean{installCalls++;return true}
        }
        assertEquals(ReinstallOutcome.UNCHANGED,replaceConfirmed(sameApk,old.sha256,remote))
        assertEquals(0,installCalls)
    }
}
