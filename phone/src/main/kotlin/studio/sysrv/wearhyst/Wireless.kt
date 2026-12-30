// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import android.content.Context
import com.google.android.gms.wearable.Node
import dev.kerneldroid.wearbox.adb.*
import dev.kerneldroid.wearbox.pairing.AdbPairingClient
import studio.sysrv.wearos.toolkit.WatchProfile
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

val Watch.wireless get() = !profile.pushApiAvailable

class Wireless(context: Context) {
    private val identity by lazy {
        val key = Vault(context, "adb").identity()
        AdbIdentity(key.privateKey, key.certificates.first(), "Wearhyst@phone")
    }
    private val discovery = AdbDiscovery(context.applicationContext)
    private val generation = AtomicLong()
    @Volatile private var client: AdbConnection? = null
    private var device = ""
    internal var confirmedGuid:String?=null
        private set
    @Volatile private var knownStandalone:Set<String> = emptySet()
    internal fun setKnownStandalone(packages:Set<String>){knownStandalone=packages.filter(InstalledInventory::valid).toSet()}
    val alive get() = client?.isConnected == true
    internal fun currentTransport(token:Long)=generation.get()==token
    private val allowed = Regex("studio[.]sysrv[.]wearhyst[.]local[.][a-z0-9_]+")
    fun close() {
        generation.incrementAndGet()
        confirmedGuid=null
        val previous = client
        client = null
        previous?.close()
    }

    suspend fun pair(host: String, port: Int, code: String): String? {
        WirelessEndpoint(host,port)
        require(code.matches(Regex("[0-9]{6}")))
        val result = AdbPairingClient(identity).pair(host, port, code)
        check(result.success) { "ADB pairing authentication failed" }
        return result.peerDeviceGuid
    }

    internal suspend fun findEndpoint(guid: String, expectedHost: String? = null) =
        discovery.find(guid, expectedHost)
    internal suspend fun discoverEndpoint(query:AdbLookup)=discovery.search(query)

    private fun shell(cmd:String,timeout:Long=15000):ShellResult {
        val connection=requireNotNull(client)
        check(connection.isConnected)
        return AdbShell(connection).shell(cmd,timeout)
    }
    private fun command(cmd:String,timeout:Long=15000):String {
        val result=shell(cmd,timeout)
        check(result.succeeded)
        return result.output.trim()
    }

    internal fun connect(
        endpoint: WirelessEndpoint,
        expectedDevice: String? = null,
        expectedGuid: String? = null,
        onLost: (Long) -> Unit = {}
    ): Watch {
        close()
        val epoch = generation.get()
        client = AdbConnection.connect(identity,endpoint.host,endpoint.port) {
            // The reader may finish after an intentional close or a newer connection.
            if (generation.get() == epoch) onLost(epoch)
        }
        try {
            check("feature:android.hardware.type.watch" in command("pm list features").lines())
            val sdk = command("getprop ro.build.version.sdk").toInt()
            require(sdk >= 34)
            val serial = command("getprop ro.serialno").also {
                require(it.isNotBlank() && it!="unknown" && it.length <= 128)
            }
            if (expectedDevice != null) require(serial == expectedDevice) { "Watch identity changed" }
            val guid = command("getprop persist.adb.wifi.guid")
            if (expectedGuid != null) {
                // Some OEMs hide this property. In that case an already verified serial
                // is required, or the user must connect manually to the shown port.
                require(guid == expectedGuid || guid == expectedGuid.removePrefix("adb-") ||
                    (guid.isBlank() && expectedDevice != null)) { "Paired watch identity changed" }
            }
            confirmedGuid=guid.takeIf{it.matches(Regex("[A-Za-z0-9_-]{1,100}"))}
            device = serial
            val model = command("getprop ro.product.model").take(64)
            return refresh(Watch(localNode(serial, model),WatchProfile(sdk),0,emptyList()))
        } catch(e: Exception) {
            close()
            throw e
        }
    }

    /** Lightweight liveness query, not a package refresh; no commands on unknown identities. */
    fun heartbeat(w:Watch) {
        require(w.wireless && w.node.id == device)
        check(command("getprop ro.serialno",8_000L) == device)
    }

    private fun currentUser():Int = command("am get-current-user").toInt().also { require(it>=0) }
    private fun inventory(user:Int):List<String> {
        val known=knownStandalone
        val namespaces=(known.map{it.substringBeforeLast('.')}+"studio.sysrv.wearhyst").distinct()
        return namespaces.flatMap{prefix->
            require(InstalledInventory.valid(prefix)||prefix.matches(Regex("[A-Za-z][A-Za-z0-9_]*")))
            InstalledInventory.parse(command("pm list packages --user $user $prefix"),known)
        }.distinct().sorted()
    }
    fun refresh(w: Watch): Watch {
        heartbeat(w)
        val installed=inventory(currentUser())
        return w.copy(installed=installed,observed=emptyList(),operation=null)
    }
    private fun packageState(user:Int,pkg:String):PackageState? {
        require(allowed.matches(pkg))
        if(pkg !in inventory(user))return null
        val paths=command("pm path --user $user $pkg").lineSequence().map{it.trim()}
            .filter{it.startsWith("package:")}.map{it.removePrefix("package:")}.toList()
        val path=paths.singleOrNull() ?: error("Cannot verify exact base APK")
        require(path.matches(Regex("/data/app/[A-Za-z0-9_~./=+\\-]+/base[.]apk")) &&
            path.split('/').none{it==".."||it=="."}) { "Unverified APK path" }
        return PackageState(path,remoteDigest(path))
    }
    internal fun installationUser(w:Watch):Int {
        heartbeat(w);return currentUser()
    }
    internal fun installedDigest(w:Watch,pkg:String,expectedUser:Int):String? {
        heartbeat(w)
        val user=currentUser()
        check(user==expectedUser)
        val before=packageState(user,pkg)?.sha256
        heartbeat(w)
        check(currentUser()==user)
        return before
    }
    private fun remoteDigest(path:String):String {
        // Callers supply only a verified package path or generated UUID temp path.
        val digest=command("sha256sum $path").substringBefore(' ').lowercase()
        require(digest.matches(Regex("[a-f0-9]{64}")))
        return digest
    }
    private fun <T> staged(w:Watch,apk:File,sha:String,progress:(Float)->Unit,run:(String)->T):T {
        heartbeat(w)
        check(apkDigest(apk)==sha)
        val connection=requireNotNull(client)
        val path="/data/local/tmp/wearhyst-${UUID.randomUUID()}.apk"
        try {
            var count=0L
            val size=apk.length()
            val stream=object:java.io.FileInputStream(apk){
                override fun read(b:ByteArray):Int {
                    val n=super.read(b)
                    if(n>0){count+=n;progress(count.toFloat()/size)}
                    return n
                }
            }
            stream.use{AdbSync(connection).push(path,it,size)}
            check(client===connection && remoteDigest(path)==sha)
            heartbeat(w)
            return run(path)
        }finally {
            if(client===connection && connection.isConnected)runCatching{command("rm -f $path")}
        }
    }
    private fun installSucceeded(result:ShellResult)=result.succeeded &&
        result.output.lineSequence().any{it.trim()=="Success"}

    internal fun install(w:Watch,apk:File,pkg:String,expectedUser:Int,progress:(Float)->Unit):InstallResult {
        require(allowed.matches(pkg))
        heartbeat(w)
        val user=currentUser()
        check(user==expectedUser)
        val transport=generation.get()
        val sha=apkDigest(apk)
        return staged(w,apk,sha,progress){path->
            check(currentUser()==user && currentTransport(transport))
            val result=shell("pm install -r --user $user $path",120000)
            // Matching-signature updates preserve package data. Only this exact
            // platform conflict creates a destructive confirmation candidate.
            if(installSucceeded(result)){
                check(currentUser()==user && packageState(user,pkg)?.sha256==sha)
                InstallResult.Installed
            }else if(signerConflict(result.exitCode,result.output,result.errorOutput)){
                heartbeat(w);check(currentUser()==user && currentTransport(transport))
                val old=packageState(user,pkg)?:error("Conflicting package missing")
                InstallResult.Conflict(ReinstallToken(pkg,user,w.node.id,transport,old,sha))
            }else error("Install failed")
        }
    }

    internal fun reinstall(w:Watch,apk:File,token:ReinstallToken,progress:(Float)->Unit):ReinstallOutcome {
        require(allowed.matches(token.pkg) && token.serial==w.node.id)
        val sameSession={
            currentTransport(token.transport) && alive && run {
                heartbeat(w);currentUser()==token.user
            }
        }
        if(!runCatching{sameSession()}.getOrDefault(false))return ReinstallOutcome.UNCHANGED
        if(apkDigest(apk)!=token.newSha256)return ReinstallOutcome.UNCHANGED
        return staged(w,apk,token.newSha256,progress){path->
            replaceConfirmed(token,remoteDigest(path),object:ReinstallRemote {
                override fun sameSession(token:ReinstallToken)=sameSession()
                override fun packageState(pkg:String)=this@Wireless.packageState(token.user,pkg)
                override fun uninstall(pkg:String):Boolean {
                    require(pkg==token.pkg)
                    // Repeat both content proofs immediately before the destructive request.
                    check(packageState(token.user,pkg)==token.old)
                    check(remoteDigest(path)==token.newSha256 && sameSession())
                    val result=shell("pm uninstall --user ${token.user} $pkg",60000)
                    return installSucceeded(result)
                }
                override fun install():Boolean {
                    // Recheck staged digest immediately before sending the install request.
                    if(remoteDigest(path)!=token.newSha256)return false
                    return installSucceeded(shell("pm install -r --user ${token.user} $path",120000))
                }
            })
        }
    }
    /** Capture the exact currently installed face before a fresh-style build. */
    internal fun paletteResetSnapshot(w:Watch,pkg:String):PaletteResetAdbSnapshot {
        require(allowed.matches(pkg))
        heartbeat(w)
        val user=currentUser()
        val transport=generation.get()
        val old=packageState(user,pkg)?:error("Watch face no longer installed")
        check(currentUser()==user && currentTransport(transport))
        return PaletteResetAdbSnapshot(pkg,user,w.node.id,transport,old)
    }

    /**
     * The new APK is built and signer-validated by Home before this method.
     * Both new and old APK bytes are staged and hashed before uninstall; if
     * the old file cannot be backed up, leave the installed face unchanged.
     */
    internal fun resetPalette(w:Watch,apk:File,snapshot:PaletteResetAdbSnapshot,expectedSha:String,progress:(Float)->Unit):ReinstallOutcome {
        if(apkDigest(apk)!=expectedSha)return ReinstallOutcome.UNCHANGED
        val token=snapshot.token(expectedSha)
        require(allowed.matches(token.pkg) && token.serial==w.node.id)
        val sameSession={
            currentTransport(token.transport) && alive && run {
                heartbeat(w);currentUser()==token.user
            }
        }
        if(!runCatching{sameSession()}.getOrDefault(false))return ReinstallOutcome.UNCHANGED
        return staged(w,apk,token.newSha256,progress){path->
            val backup="/data/local/tmp/wearhyst-backup-${UUID.randomUUID()}.apk"
            try {
                // Never save arbitrary package data or copy an unverified path.
                if(!sameSession() || packageState(token.user,token.pkg)!=token.old)
                    return@staged ReinstallOutcome.UNCHANGED
                try {
                    command("umask 077; cp -- ${token.old.path} $backup",60000)
                    check(remoteDigest(backup)==token.old.sha256)
                    // A replacement between copying and the mutation is caught
                    // by the same exact path+hash check in replaceConfirmed.
                } catch(_:Exception) {
                    return@staged ReinstallOutcome.UNCHANGED
                }
                var removedByUs=false
                val outcome=replaceConfirmed(token,remoteDigest(path),object:ReinstallRemote {
                    override fun sameSession(token:ReinstallToken)=sameSession()
                    override fun packageState(pkg:String)=this@Wireless.packageState(token.user,pkg)
                    override fun uninstall(pkg:String):Boolean {
                        require(pkg==token.pkg)
                        check(packageState(token.user,pkg)==token.old)
                        check(remoteDigest(backup)==token.old.sha256 && remoteDigest(path)==token.newSha256 && sameSession())
                        return installSucceeded(shell("pm uninstall --user ${token.user} $pkg",60000)).also {removedByUs=it}
                    }
                    override fun install():Boolean {
                        if(!sameSession() || remoteDigest(path)!=token.newSha256)return false
                        return installSucceeded(shell("pm install --user ${token.user} $path",120000))
                    }
                })
                restorePaletteApkIfAbsent(outcome,removedByUs,token,sameSession,
                    {packageState(token.user,token.pkg)}) {
                    check(sameSession() && packageState(token.user,token.pkg)==null && remoteDigest(backup)==token.old.sha256)
                    installSucceeded(shell("pm install --user ${token.user} $backup",120000))
                }
            } finally {
                // Clean only the generated backup for this exact connection.
                if(currentTransport(token.transport) && alive)runCatching{command("rm -f $backup")}
            }
        }
    }
    fun remove(w:Watch,requested:Set<String>):Watch {
        heartbeat(w)
        require(requested.isNotEmpty() && requested.all{InstalledInventory.owns(it,knownStandalone)})
        val user=currentUser()
        val current=inventory(user).toSet()
        val targets=InstalledInventory.eligibleRemoval(requested,current)
        for(pkg in targets){
            heartbeat(w)
            check(currentUser()==user) { "Watch user changed" }
            // A failed uninstall is not a lost connection. Reconcile from the watch
            // after partial successes; never uninstall an unconfirmed new package.
            try { command("pm uninstall --user $user $pkg",60000) }
            catch(e:Exception){if(!alive)throw e}
        }
        heartbeat(w)
        check(currentUser()==user) { "Watch user changed" }
        val after=inventory(user)
        val remaining=requested.intersect(after.toSet()).sorted()
        return w.copy(installed=after,observed=emptyList(),operation=RemovalOutcome(
            remaining.isEmpty(),requested.size,remaining.size,remaining,
            if(remaining.isEmpty())"ok" else "platform_refused"))
    }

}

internal fun localNode(id: String, name: String): Node = object : Node {
    override fun getId() = id
    override fun getDisplayName() = name
    override fun isNearby() = false
}
