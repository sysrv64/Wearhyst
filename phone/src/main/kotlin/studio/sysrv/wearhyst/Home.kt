// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import android.app.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.PowerManager
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.*
import androidx.lifecycle.*
import com.google.android.gms.wearable.Node
import com.google.android.wearable.watchface.validator.client.DwfValidatorFactory
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import studio.sysrv.awa.*
import studio.sysrv.wearos.toolkit.*
import java.io.File
import java.security.MessageDigest

data class Work(val title:Int,val fraction:Float=-1f,val name:String="")
data class Plan(val watch:Watch,val designs:List<Design>,val replace:String="")
internal data class PendingReinstall(val watch:Watch,val design:Design,val apk:File,val token:ReinstallToken,
    val epoch:Long,val expires:Long,val mode:BuildMode)
internal data class ReinstallReport(val name:String,val result:ReinstallOutcome)
const val repo="sysrv64/wearos-catalogue"

class Home(val app:Application):AndroidViewModel(app) {
    private val prefs=app.getSharedPreferences("preferences",Context.MODE_PRIVATE)
    private val library=Library(app)
    private val link=Link(app)
    private val adb=Wireless(app)
    private val session = ConnectionSession(prefs.getLong("catalogue.navigation-epoch",0))
    internal var connection by mutableStateOf(ConnectionStatus.OFFLINE)
        private set
    val connected get() = connection == ConnectionStatus.ONLINE
    private var foreground = false
    private var started = false
    private var monitor:Job? = null
    private var observer:Job? = null
    private var reachableNodes:Set<String>?=null
    private var probe:Job? = null
    private val transportMutex = Mutex()
    var showAdb by mutableStateOf(false)
    // This is the selected dialog tab, not proof of an active connection.
    var paired by mutableStateOf(prefs.getBoolean("paired",false))
    var host by mutableStateOf(prefs.getString("ip","").orEmpty())
    var connectPort by mutableStateOf(prefs.getInt("adb.port",0).takeIf{it>0}?.toString().orEmpty())
    private var adbGuid = prefs.getString("adb.guid",null)
    private var adbEndpoint = runCatching {
        WirelessEndpoint(prefs.getString("adb.host","").orEmpty(),prefs.getInt("adb.port",0))
    }.getOrNull()
    private var adbSerial = prefs.getString("adb.serial",null)
    private var discoveredAdbEndpoint:WirelessEndpoint?=null
    private var discoveredAdbGuid:String?=null
    private val rememberedMode get() = prefs.getString("watch.mode",null)
    private fun syncState(){connection=session.status}
    private fun beginSession():Long=session.begin().also{
        LivePhone.get(app).onWaymarkWatchLost()
        syncState()
    }
    private fun markConnected(epoch:Long,status:Watch) {
        if(!session.current(epoch))return
        if(status.wireless && !adb.alive){
            markLost(epoch)
            return
        }
        val changed=watch!=status || !connected
        if(!session.online(epoch))return
        syncState()
        watch=status.copy(operation=null)
        if(allDesigns.isNotEmpty()) {
            val compatible=allDesigns.filter{it.target(status.profile)!=null}
            if(faces!=compatible) {
                faces=compatible
                selected=selected.intersect(compatible.map{it.id}.toSet())
            }
        }
        error=0; errorDetail=null
        if(changed) {
            scheduleResume()
            LivePhone.get(app).onConfirmedWatch(status)
        }
        if(!changed)return
        app.getSystemService(NotificationManager::class.java).cancel(52)
        prefs.edit().putString("watch.mode",if(status.wireless)"adb" else "google")
            .putString("watch.id",status.node.id)
            .putString("watch.model",status.node.displayName)
            .putInt("watch.sdk",status.profile.sdk)
            .putInt("watch.free",status.free)
            .putStringSet("watch.installed",status.installed.toSet())
            .putStringSet("watch.observed",status.observed.toSet()).putInt("watch.protocol",status.protocol).apply()
    }
    private fun markLost(epoch:Long) {
        if(!session.current(epoch))return
        val notify=session.lost(epoch)
        LivePhone.get(app).onWaymarkWatchLost()
        syncState()
        // Keep the last confirmed watch and catalogue; only stale operations stop.
        plan=null
        cancelReinstall()
        error=if(watch==null)R.string.no_watch else R.string.connection_lost
        errorDetail=null
        if(notify)notice(R.string.connection_lost)
    }

    private fun lastWatch():Watch? {
        val mode=rememberedMode ?: return null
        val id=prefs.getString("watch.id",null) ?: return null
        val name=prefs.getString("watch.model",null) ?: return null
        val sdk=prefs.getInt("watch.sdk",0)
        if(sdk<34 || (mode!="adb" && mode!="google"))return null
        if(mode=="adb" && adbSerial!=id)return null
        if(mode=="google" && sdk<36)return null
        return Watch(localNode(id,name),WatchProfile(sdk,pushApiAvailable=mode=="google"),
            prefs.getInt("watch.free",0),prefs.getStringSet("watch.installed",emptySet()).orEmpty().sorted(),
            prefs.getInt("watch.protocol",1),prefs.getStringSet("watch.observed",emptySet()).orEmpty().sorted())
    }

    fun start() {
        if (started) return
        started = true
        app.cacheDir.listFiles()?.filter {
            it.isFile && it.name.startsWith("awa-deploy-") && it.name.endsWith(".apk")
        }?.forEach { it.delete() }
        loadCatalogue()
    }

    /**
     * Catalogue browsing is not a watch connection. First launch can open the
     * cached/optional bundled catalogue, or download a signed release, without
     * inventing a WatchProfile or starting an installation/pairing operation.
     */
    fun loadCatalogue() = launch(R.string.loading, R.string.invalid_catalog) {
        clearError()
        val last = watch ?: lastWatch()
        val restoring = last != null && watch == null
        val epoch = if (restoring) beginSession() else session.generation
        try {
            val file = io { library.open { work = Work(R.string.loading, it) } }
            activate(file, last, keepSelection = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (restoring) markLost(epoch)
            throw e
        }
        // A saved watch remains a last confirmed identity, never an online
        // claim. Foreground recovery will authenticate the same watch again.
        if (restoring) markLost(epoch)
        refreshKey()
        checkUpdate()
    }

    val canDiscoverSavedPort get()=adbGuid!=null

    /** One user-requested DNS-SD discovery; results only fill fields, never pair or connect. */
    fun discoverAdbPort(connecting:Boolean,onPairPort:(String)->Unit) = launch(R.string.adb_find_port,R.string.adb_port_not_found) {
        val enteredHost=host.takeIf{WirelessEndpoint.localIpv4(it)}
        val guid=if(connecting && (enteredHost==null || enteredHost==adbEndpoint?.host || adbEndpoint==null))adbGuid else null
        if(guid==null && enteredHost==null)throw java.io.IOException("Watch IP required")
        val query=AdbLookup(if(connecting)AdbService.CONNECT else AdbService.PAIR,guid,
            if(guid!=null && (enteredHost==adbEndpoint?.host || enteredHost==null))null else enteredHost)
        val result=io{adb.discoverEndpoint(query)}
        if(result==null){
            notice(R.string.adb_port_not_found);return@launch
        }
        host=result.host
        if(connecting){
            discoveredAdbEndpoint=result;discoveredAdbGuid=guid
            connectPort=result.port.toString()
        } else onPairPort(result.port.toString())
    }

    fun pair(port:Int,code:String)=launch(R.string.pair,R.string.pair_failed) {
        val guid=io { adb.pair(host,port,code) }
        discoveredAdbEndpoint=null;discoveredAdbGuid=null
        adbGuid=guid
        prefs.edit().putBoolean("paired",true).putString("ip",host)
            .putString("adb.guid",guid).apply()
        if(adbEndpoint?.host != host || guid!=null){
            adbEndpoint=null;adbSerial=null;connectPort=""
            prefs.edit().remove("adb.host").remove("adb.port").remove("adb.serial").apply()
        }
        paired=true
        clearError()
        // The pairing server's port is not the ADB connection port. Only resolve
        // the connect service belonging to the GUID returned by the PAKE exchange.
        val endpoint=guid?.let{io{adb.findEndpoint(it,host)}}
        if(endpoint!=null){
            connectPort=endpoint.port.toString()
            val epoch=beginSession()
            try {
                val w=connectAdb(endpoint,epoch,null,guid)
                open(w,epoch)
                showAdb=!connected
            }catch(e:CancellationException){throw e}
            catch(_:Exception){markLost(epoch);notice(R.string.paired_connect_manually)}
        } else notice(R.string.paired_connect_manually)
    }

    fun wireless(port:Int)=launch(R.string.connecting,R.string.connect_failed) {
        val endpoint=WirelessEndpoint(host,port)
        val epoch=beginSession()
        try {
            val verifiedDiscovery=endpoint==discoveredAdbEndpoint && discoveredAdbGuid!=null && discoveredAdbGuid==adbGuid
            val expected=adbSerial.takeIf{adbEndpoint?.host==endpoint.host || verifiedDiscovery}
            val expectedGuid=adbGuid.takeIf{verifiedDiscovery}
            if(expected==null && expectedGuid==null && prefs.getString("ip",null)!=endpoint.host){
                adbGuid=null;prefs.edit().remove("adb.guid").apply()
            }
            val w=connectAdb(endpoint,epoch,expected,expectedGuid)
            open(w,epoch)
            showAdb=!connected
        } catch(e:CancellationException){throw e}
        catch(e:Exception){markLost(epoch);throw e}
    }

    private suspend fun connectAdb(endpoint:WirelessEndpoint,epoch:Long,expected:String?,guid:String?):Watch {
        val status=io {transportMutex.withLock {
            adb.connect(endpoint,expected,guid) { transportToken ->
                viewModelScope.launch {
                    if(session.current(epoch) && adb.currentTransport(transportToken)){
                        if(work==null && foreground){
                            val pending=probe
                            val saved=adbEndpoint
                            if(pending?.isCompleted==false){
                                markLost(epoch)
                                viewModelScope.launch {
                                    pending.join()
                                    if(session.current(epoch)&&!connected&&work==null&&foreground)
                                        checkConnection(reconnect=true)
                                }
                            } else if(saved!=null && watch!=null){
                                // Try one silent reconnect to the saved endpoint before
                                // surfacing a disconnect notification on transient Wi-Fi drops.
                                val silent=try{
                                    connectAdb(saved,epoch,expected?:watch?.node?.id,adbGuid)
                                }catch(e:CancellationException){throw e}
                                catch(_:Exception){null}
                                if(silent!=null && session.current(epoch)){
                                    markConnected(epoch,silent)
                                }else{
                                    markLost(epoch)
                                    if(session.current(epoch)&&!connected&&work==null&&foreground)
                                        checkConnection(reconnect=true)
                                }
                            } else {
                                markLost(epoch)
                                checkConnection(reconnect=true)
                            }
                        } else {
                            markLost(epoch)
                        }
                    }
                }
            }
        }}
        check(session.current(epoch))
        adbEndpoint=endpoint;adbSerial=status.node.id
        adbGuid=adb.confirmedGuid ?: adbGuid
        host=endpoint.host;connectPort=endpoint.port.toString()
        prefs.edit().putBoolean("paired",true).putString("ip",host)
            .putString("adb.host",host).putInt("adb.port",endpoint.port)
            .putString("adb.serial",status.node.id).putString("adb.guid",adbGuid).apply()
        paired=true
        return status
    }

    private suspend fun refresh(w:Watch)=if(w.wireless)io{transportMutex.withLock{adb.refresh(w)}} else link.query(w.node)
    private suspend fun checkAlive(w:Watch){if(w.wireless)io{transportMutex.withLock{adb.heartbeat(w)}}}

    fun disconnect(){
        if(work!=null)return
        LivePhone.get(app).onWaymarkWatchLost()
        session.forget();syncState()
        val previous=probe
        previous?.cancel()
        cancelReinstall()
        cancelBatch()
        watch=null;faces=allDesigns;selected=emptySet();plan=null
        error=if(catalogueReady)0 else R.string.no_watch;errorDetail=null;nodes=emptyList()
        navigationEpoch=session.navigationEpoch
        prefs.edit().putLong("catalogue.navigation-epoch",navigationEpoch).remove("watch.mode").remove("watch.id").remove("watch.model").remove("watch.sdk")
            .remove("watch.free").remove("watch.installed").remove("watch.observed").remove("watch.protocol").apply()
        probe=viewModelScope.launch {
            withContext(NonCancellable) {
                previous?.join()
                io {transportMutex.withLock{adb.close()}}
            }
        }
    }

    /** Explicit retry always targets the last confirmed watch, never a random node. */
    fun retryConnection() {
        if(work!=null)return
        if(watch==null){connect();return}
        session.resetRetryBudget(session.generation)
        probe?.cancel()
        checkConnection(reconnect=true,force=true)
    }

    private fun checkConnection(reconnect:Boolean=false,force:Boolean=false,standby:Boolean=false,heartbeatOnly:Boolean=false) {
        val current=watch?:return
        val epoch=session.generation
        if(work!=null || !foreground)return
        if(probe?.isCompleted==false){
            if(!force)return
            // Await the cancelling probe before changing the transport.
            val previous=probe
            probe=viewModelScope.launch{previous?.join();runReconnect(current,epoch,true,false,heartbeatOnly)}
        }else probe=viewModelScope.launch{runReconnect(current,epoch,reconnect,standby,heartbeatOnly)}
    }

    /** Confirm route, epoch and foreground ownership before and after every transport call. */
    private fun mayProbe(current:Watch,epoch:Long):Boolean =
        session.current(epoch) && foreground && work==null &&
            watch?.node?.id==current.node.id && watch?.wireless==current.wireless

    private suspend fun runReconnect(current:Watch,epoch:Long,reconnect:Boolean,standby:Boolean,heartbeatOnly:Boolean=false) {
        if(!mayProbe(current,epoch))return
        if(connected){
            var alive=false
            for(attempt in 1..2){
                try {
                    if(heartbeatOnly && current.wireless){
                        checkAlive(current)
                        if(mayProbe(current,epoch))alive=true
                    }else{
                        val fresh=refresh(current)
                        if(mayProbe(current,epoch))markConnected(epoch,fresh)
                        if(connected)alive=true
                    }
                    break
                }catch(e:CancellationException){throw e}
                catch(_:Exception){
                    if(attempt<2 && mayProbe(current,epoch))delay(1_500L)
                }
            }
            if(alive)return
            markLost(epoch)
        }
        if(!reconnect && !connected)return
        if(!mayProbe(current,epoch))return
        // Do not re-enter the reconnecting presentation on an exhausted capability
        // event. The dormant foreground probe below can still find a returned watch.
        if(!standby && !session.hasRetryBudget(epoch)){markLost(epoch);return}
        session.reconnecting(epoch);syncState()
        var singleProbe=standby
        while(true){
            val delayMillis=if(standby) {
                if(!singleProbe)break
                singleProbe=false
                0L
            } else session.nextRetryDelay(epoch)?:break
            delay(delayMillis)
            if(!mayProbe(current,epoch))return
            try {
                val fresh=if(current.wireless){
                    // Try the last confirmed endpoint first for fast recovery before
                    // spending time on DNS-SD discovery.
                    val saved=adbEndpoint
                    var fresh:Watch?=null
                    if(saved!=null){
                        try {
                            fresh=connectAdb(saved,epoch,current.node.id,adbGuid)
                        } catch(e:CancellationException){throw e}
                        catch(_:Exception){/* fall back to bounded DNS-SD discovery */}
                    }
                    if(fresh==null && mayProbe(current,epoch)){
                        val discovered=adbGuid?.let{io{adb.findEndpoint(it)}} ?: saved?.let{last->
                            // Legacy pairing records may have no GUID. Query only the
                            // remembered IP; connectAdb still requires the known serial.
                            if(adbGuid==null)io{adb.discoverEndpoint(AdbLookup(AdbService.CONNECT,null,last.host))}else null
                        }
                        if(!mayProbe(current,epoch))return
                        if(discovered!=null && discovered!=saved){
                            try {
                                fresh=connectAdb(discovered,epoch,current.node.id,adbGuid)
                            } catch(e:CancellationException){throw e}
                            catch(_:Exception){/* bounded retry continues */}
                        }
                    }
                    fresh ?: continue
                } else {
                    // The capability hint itself is not proof. Authenticate the
                    // original node using the normal RPC; never pick a different watch.
                    val node=link.rememberedNode(current.node.id) ?: continue
                    if(!mayProbe(current,epoch))return
                    link.query(node)
                }
                if(mayProbe(current,epoch)){
                    markConnected(epoch,fresh)
                    if(connected){checkUpdate();return}
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){/* bounded retries, no repeated loss notification */}
        }
        if(mayProbe(current,epoch))markLost(epoch)
    }

    private val vault=Vault(app)
    private var store:CollectionFile?=null
    private val previews=android.util.LruCache<String,ImageBitmap>(24)
    var work by mutableStateOf<Work?>(null)
    var error by mutableIntStateOf(0)
    var errorDetail by mutableStateOf<String?>(null)
    var failedRelease by mutableStateOf<Release?>(null)
    private fun clearError() { error = 0; errorDetail = null; failedRelease = null }
    fun dismissError() { clearError() }
    private fun reportFailure(fallbackRes: Int, e: Exception, showOnScreen: Boolean = true): UiError {
        val ui = classifyFailure(fallbackRes, e)
        val logText = if (ui.detail.isNullOrBlank()) app.getString(ui.titleRes)
            else "${app.getString(ui.titleRes)} | ${ui.detail}"
        android.util.Log.w("Wearhyst", logText, e)
        notice(ui.titleRes, ui.detail)
        if (showOnScreen) {
            error = ui.titleRes
            errorDetail = ui.detail
        }
        return ui
    }
    var watch by mutableStateOf<Watch?>(null)
    var nodes by mutableStateOf<List<Node>>(emptyList())
    var faces by mutableStateOf<List<Design>>(emptyList())
    private var allDesigns:List<Design> = emptyList()
    internal fun packageDesign(pkg:String)=allDesigns.firstOrNull{pkg in InstalledInventory.nameCandidates(it)}
    fun packageLabel(pkg:String)=packageDesign(pkg)?.entry?.name ?: pkg
    var removalOutcome by mutableStateOf<RemovalOutcome?>(null)
    var revision by mutableLongStateOf(0)
    // Explicit route changes reset transient settings/editor navigation, but the
    // stored catalogue filter and individual scroll anchors remain intact.
    internal var navigationEpoch by mutableLongStateOf(session.navigationEpoch)
        private set
    internal val catalogueReady get() = revision > 0L
    internal val watchScreen get() = session.navigation(catalogueReady || watch != null).screen
    internal var catalogueFilter by mutableStateOf(CatalogueFilter.saved(prefs.getString("catalogue.filter",null)))
        private set
    internal fun selectCatalogueFilter(filter:CatalogueFilter) {
        if(filter==catalogueFilter)return
        catalogueFilter=filter
        prefs.edit().putString("catalogue.filter",filter.name).apply()
    }
    // All style names and membership come from the authenticated WHC. Never
    // infer style from an ID, or hide a future entry from the neutral filter.
    internal var catalogueStyles by mutableStateOf(catalogueStyleChips(emptyList()))
        private set
    internal var catalogueStyle by mutableStateOf(CatalogueStyle.saved(prefs.getString("catalogue.style", null)))
        private set

    internal fun matchesCatalogueStyle(style: CatalogueStyle, faceId: String): Boolean =
        catalogueStyles.firstOrNull { it.style == style }?.includes(faceId) ?: true

    internal fun setCatalogueStyles(styles: List<SignedCatalogueStyle>) {
        catalogueStyles = catalogueStyleChips(styles)
        catalogueStyle = resolveCatalogueStyle(
            CatalogueStyle.saved(prefs.getString("catalogue.style", null)),
            catalogueStyles,
        )
    }

    internal fun selectCatalogueStyle(style: CatalogueStyle) {
        if (style == catalogueStyle || catalogueStyles.none { it.style == style }) return
        catalogueStyle = style
        prefs.edit().putString("catalogue.style", style.name).apply()
    }
    internal fun catalogueViewport(filter:CatalogueFilter,style:CatalogueStyle=CatalogueStyle.ALL):CatalogueViewport {
        val prefix=catalogueViewportPrefix(filter,style)
        return CatalogueViewport(prefs.getString(prefix+"key",null),
            prefs.getInt(prefix+"index",0),prefs.getInt(prefix+"offset",0)).sanitized()
    }
    internal fun saveCatalogueViewport(filter:CatalogueFilter,position:CatalogueViewport,style:CatalogueStyle=CatalogueStyle.ALL) {
        val clean=position.sanitized()
        if(catalogueViewport(filter,style)==clean)return
        val prefix=catalogueViewportPrefix(filter,style)
        prefs.edit().putString(prefix+"key",clean.key).putInt(prefix+"index",clean.index)
            .putInt(prefix+"offset",clean.offset).apply()
    }
    var release by mutableStateOf<Release?>(null)
    private var selectedState by mutableStateOf(setOf<String>())
    var selected:Set<String>
        get()=selectedState
        set(value){
            if(value!=selectedState && !batchMutating) {
                if(work!=null && resumeBatch?.paused==false)return
                cancelBatch()
            }
            selectedState=value
        }
    private var batchMutating=false
    private data class BatchEntry(val design:Design,val options:Options)
    private data class Prepared(val apk:File,val sha:String,val mode:BuildMode)
    private class ResumeBatch(val plan:Plan,val revision:Long,val generation:Long,val mode:BuildMode,
        val entries:List<BatchEntry>) {
        var index by mutableIntStateOf(0)
        var prepared:Prepared?=null
        var dispatched=false
        var baseline:String?=null
        var auto=false
        var paused by mutableStateOf(false)
        var adbUser:Int?=null
        var signer:ByteArray?=null
        val remaining get()=remainingResumeIds(entries.map{it.design.id},index)
        fun close(){prepared?.apk?.delete();prepared=null}
    }
    private var resumeBatch by mutableStateOf<ResumeBatch?>(null)
    internal val installationPaused get()=resumeBatch?.paused==true
    internal val installationProgress get()=resumeBatch?.let{it.index to it.entries.size}
    private fun cancelBatch(){val batch=resumeBatch;resumeBatch=null;batch?.close()}
    private fun batchMatches(b:ResumeBatch):Boolean {
        val current=watch ?: return false
        return ResumeScope(b.generation,b.plan.watch.node.id,b.plan.watch.wireless,b.revision,b.mode)==
            ResumeScope(session.generation,current.node.id,current.wireless,revision,buildMode) &&
            current.profile==b.plan.watch.profile &&
            selected==b.remaining && b.entries.drop(b.index).all { item ->
                val f=item.design
                faces.any{it.id==f.id && it.entry.watchfaceSha256==f.entry.watchfaceSha256} &&
                    f.normalizedOptions(options(f),requireNotNull(f.target(current.profile)).wff,current.profile.runtimeCapabilities)==item.options
            }
    }
    private fun scheduleResume(){
        val batch=resumeBatch ?: return
        if(!batch.paused || !batch.auto || !foreground || !connected || work!=null)return
        viewModelScope.launch {
            if(resumeBatch!==batch || !batch.paused || work!=null || !connected || !foreground)return@launch
            if(!batchMatches(batch)){cancelBatch();return@launch}
            launch(R.string.build,R.string.push_error){runBatch(batch,manual=false)}
        }
    }

    internal var pendingReinstall by mutableStateOf<PendingReinstall?>(null)
        private set
    internal var reinstallReport by mutableStateOf<ReinstallReport?>(null)
    private var buildMode by mutableStateOf(BuildMode.load(prefs))
    val smoothMotion get() = buildMode.smoothMotion
    val economyBuild get() = buildMode.economyBuild
    val effectiveSmoothMotion get() = buildMode.effectiveSmoothMotion

    fun updateSmoothMotion(value: Boolean) {
        if (economyBuild) return
        updateBuildMode(buildMode.copy(smoothMotion = value))
    }

    fun updateEconomyBuild(value: Boolean) =
        updateBuildMode(buildMode.copy(economyBuild = value))

    private fun updateBuildMode(mode: BuildMode) {
        // Disable mode changes during an operation, including destructive reinstall.
        if (work != null || mode == buildMode) return
        val discarded = resumeBatch != null || pendingReinstall != null
        cancelBatch()
        cancelReinstall()
        buildMode = mode
        mode.persist(prefs)
        if (discarded) notice(R.string.build_mode_changed)
    }
    var plan by mutableStateOf<Plan?>(null)
    var fingerprint by mutableStateOf("")
    var theme by mutableIntStateOf(prefs.getInt("theme",0))
    var dynamic by mutableStateOf(prefs.getBoolean("dynamic",true))
    var completed by mutableIntStateOf(0)
    private var lastCheck=0L
    private var updateCheck:Job?=null
    var checkingUpdate by mutableStateOf(false)
        private set
    fun appearance(value:Int,dyn:Boolean) {
        theme=value;dynamic=dyn
        prefs.edit().putInt("theme",theme).putBoolean("dynamic",dynamic).apply()
    }
    fun notice(id:Int, detail:String?=null) {
        val msg = if (detail.isNullOrBlank()) app.getString(id)
            else "${app.getString(id)}\n${app.getString(R.string.error_detail_label, detail)}"
        val nm=app.getSystemService(NotificationManager::class.java)
        if(!nm.areNotificationsEnabled()) {
            Toast.makeText(app,msg,Toast.LENGTH_LONG).show();return
        }
        nm.createNotificationChannel(NotificationChannel("issues",app.getString(R.string.errors),NotificationManager.IMPORTANCE_DEFAULT))
        try {
            nm.notify(if(id==R.string.connection_lost)52 else 51,Notification.Builder(app,"issues").setSmallIcon(R.drawable.mark)
                .setContentTitle("Wearhyst").setContentText(msg).setStyle(Notification.BigTextStyle().bigText(msg))
                .setLocalOnly(true).setAutoCancel(true).build())
        }catch(_:SecurityException){Toast.makeText(app,msg,Toast.LENGTH_LONG).show()}
    }
    private fun launch(title:Int,failure:Int,operation:suspend ()->Unit) {
        if(work!=null)return
        work=Work(title)
        val previousProbe=probe
        previousProbe?.cancel()
        viewModelScope.launch {
            try {
                previousProbe?.join()
                operation()
            } catch(e:CancellationException) {throw e}
            catch(e:Exception) {
                if(!isActive)return@launch
                reportFailure(failure, e, showOnScreen = watch == null || failure == R.string.invalid_catalog)
            } finally {
                work=null
                if(foreground && watch!=null && !connected)checkConnection(reconnect=true)
                else scheduleResume()
            }
        }
    }
    private suspend fun <T> io(block:suspend ()->T):T=withContext(Dispatchers.IO){block()}
    internal suspend fun activate(file: CollectionFile, status: Watch?, keepSelection: Boolean = false) {
        val visible = if (status == null) file.faces else file.faces.filter { it.target(status.profile) != null }
        // An unsupported watch or an empty compatible subset is a genuine
        // empty catalogue view, not an invalid authenticated catalogue.
        try {
            io {
                val warm = visible.take(12).map { design -> design to decode(file, design.id) }
                if (store !== file) store?.close()
                previews.evictAll()
                warm.forEach { (face, bitmap) -> previews.put("${file.revision}-${face.id}", bitmap) }
            }
        } catch (e: Exception) {
            if (store !== file) file.close()
            throw e
        }
        store = file
        revision = file.revision
        faces = visible
        allDesigns = file.faces
        setCatalogueStyles(file.styles)
        link.setCataloguePackages(allDesigns.flatMap { InstalledInventory.nameCandidates(it) }.toSet())
        adb.setKnownStandalone(allDesigns.map { it.entry.packageId }.toSet())
        watch = status
        selected = if (keepSelection && status != null) selected.intersect(visible.map { it.id }.toSet()) else emptySet()
        clearError()
    }
    fun connect(target:Node?=null) = launch(R.string.connecting,R.string.no_watch) {
        val epoch=beginSession()
        nodes=emptyList();clearError()
        try {
            io{transportMutex.withLock{adb.close()}}
            val available=if(target==null)link.nodes() else listOf(target)
            if(available.size>1){nodes=available;markLost(epoch);return@launch}
            if(available.isEmpty()){markLost(epoch);error=R.string.no_watch;errorDetail=null;return@launch}
            val status=try{link.query(available.single())}
            catch(e:CancellationException){throw e}
            catch(e:Exception){
                markLost(epoch)
                val detail = formatErrorDetail(e)
                android.util.Log.w("Wearhyst", "Watch bridge query failed: $detail", e)
                error=R.string.bridge_unavailable;errorDetail=detail
                notice(error, detail)
                return@launch
            }
            open(status,epoch)
        } catch(e:CancellationException){throw e}
        catch(e:Exception){markLost(epoch);throw e}
    }

    private suspend fun open(status:Watch,epoch:Long) {
        work=Work(R.string.loading,0f)
        try {
            val sameWatch = watch?.node?.id == status.node.id
            if (store == null) {
                val file = io { library.open { work = Work(R.string.loading, it) } }
                activate(file, status, keepSelection = sameWatch)
            } else {
                // Pairing a watch while browsing an already verified catalogue
                // needs no second download or cache replacement.
                watch = status
                faces = allDesigns.filter { it.target(status.profile) != null }
                selected = if (sameWatch) selected.intersect(faces.map { it.id }.toSet()) else emptySet()
            }
            // Catalogue verification can take time. Check the transport after it finishes.
            val fresh=try{refresh(status)}
            catch(e:CancellationException){throw e}
            catch(_:Exception){markLost(epoch);return}
            markConnected(epoch,fresh)
        } catch(e:CancellationException){throw e}
        catch(e:Exception) {markLost(epoch);reportFailure(R.string.invalid_catalog, e, showOnScreen = true);return}
        refreshKey()
        checkUpdate()
    }

    fun resume() {
        if(foreground)return
        foreground=true
        session.resetRetryBudget(session.generation)
        observer=viewModelScope.launch {
            try {link.observe { ids ->
                viewModelScope.launch {
                    val previous=reachableNodes
                    reachableNodes=ids
                    if(foreground && watch?.wireless==false){
                        val id=watch?.node?.id
                        val epoch=session.generation
                        val returned=rememberedCapabilityReturned(previous,ids,id)
                        if(!connected && returned){
                            session.resetRetryBudget(epoch)
                            val pending=probe
                            if(pending?.isCompleted==false){
                                // The return hint can race a periodic probe. Do not
                                // overlap it, but don't lose the genuine return either.
                                pending.join()
                                if(session.current(epoch)&&foreground&&!connected&&watch?.node?.id==id)
                                    checkConnection(reconnect=true)
                            }else checkConnection(reconnect=true)
                        } else if(connected && id!=null && previous!=null && (id in previous) && (id !in ids)){
                            // Debounce brief capability blips before probing the bridge.
                            viewModelScope.launch {
                                delay(2_000L)
                                if(session.current(epoch) && foreground && connected && watch?.node?.id==id && reachableNodes?.contains(id)!=true)
                                    checkConnection(reconnect=true)
                            }
                        } else if(connected && id!=null && previous==null){
                            // Requery actual inventory/bridge only on an identity-
                            // relevant reachability event, not unrelated nodes.
                            checkConnection(reconnect=true)
                        }
                    }
                }
            }}catch(e:CancellationException){throw e}catch(_:Exception){ /* foreground probe is fallback */ }
        }
        monitor=viewModelScope.launch {
            // Re-entry may race cancellation of a probe from the previous foreground.
            checkConnection(reconnect=true,force=true)
            while(isActive){
                // No background polling. Online ADB needs a lightweight heartbeat; after
                // the bounded reconnect burst, probe once every 15s while visible.
                // This also handles a returned watch whose capability event was missed.
                delay(foregroundProbeDelay(watch?.wireless==true,connected))
                when(session.foregroundProbe(session.generation,foreground,watch!=null,work!=null,probe?.isCompleted==false)) {
                    ForegroundProbe.HEARTBEAT -> checkConnection(reconnect=true,heartbeatOnly=true)
                    ForegroundProbe.RECOVERY -> checkConnection(reconnect=true,standby=true)
                    ForegroundProbe.NONE -> Unit
                }
            }
        }
    }

    fun pause() {
        foreground=false
        observer?.cancel();observer=null;reachableNodes=null
        monitor?.cancel();monitor=null
        // A probe only; do not stop user-requested install/build or emit a false loss
        // on brief foreground switches while reconnecting.
        probe?.cancel()
    }
    fun requestCatalogueCheck()=checkUpdate(force=true)
    private fun checkUpdate(force:Boolean=false) {
        if(updateCheck?.isActive==true)return
        if(!force && System.currentTimeMillis()-lastCheck<3600000)return
        lastCheck=System.currentTimeMillis()
        checkingUpdate=true
        updateCheck=viewModelScope.launch {
            try {
                release=io {library.latest(repo,revision)}
                if(force && release==null)Toast.makeText(app,R.string.catalogue_current,Toast.LENGTH_SHORT).show()
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                if(force) {
                    reportFailure(R.string.update_error, e, showOnScreen = true)
                } else {
                    val ui = classifyFailure(R.string.update_error, e)
                    android.util.Log.w("Wearhyst", "Catalogue update check failed: ${ui.detail}", e)
                }
            }
            finally {checkingUpdate=false}
        }
    }
    fun update(r:Release)=launch(R.string.loading,R.string.invalid_catalog) {
        clearError()
        release=null
        val status = watch
        val fresh = try {
            io { library.stage(r) { work = Work(R.string.loading, it) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failedRelease = r
            throw e
        }
        try {
            activate(fresh, status, keepSelection = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failedRelease = r
            throw e
        }
        if (status != null && connected) try {
            markConnected(session.generation, refresh(status))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            markLost(session.generation)
        }
    }
    private fun decode(file:CollectionFile,id:String):ImageBitmap {
        val b=file.catalog.loadPreview(id,file)
        val opts=BitmapFactory.Options().apply {
            if(app.getSystemService(ActivityManager::class.java).isLowRamDevice)inSampleSize=2
        }
        return requireNotNull(BitmapFactory.decodeByteArray(b,0,b.size,opts)).asImageBitmap()
    }
    fun cachedPreview(id:String)=previews.get("$revision-$id")
    suspend fun preview(id:String):ImageBitmap? {
        val file=store?:return null
        return try {io {
            cachedPreview(id)?:decode(file,id).also{previews.put("${file.revision}-$id",it)}
        }} catch(e:CancellationException){throw e}
        catch(_:Exception){
            // A replaced catalogue may close the outgoing store while the old
            // card is leaving composition; do not report a stale read as corrupt.
            if(file.revision==revision)notice(R.string.invalid_catalog)
            null
        }
    }
    fun options(f:Design):Options = EditorPreferences.load(f) { key ->
        // A legacy or corrupted preference of another value type must not
        // prevent the catalogue/editor from opening.
        runCatching { prefs.getString(key,null) }.getOrNull()
    }
    fun save(f:Design,opt:Options) {
        val edit=prefs.edit()
        EditorPreferences.changes(f,opt,prefs.all.keys).forEach { (key,value) ->
            if(value==null)edit.remove(key) else edit.putString(key,value)
        }
        edit.apply()
    }
    fun prepare() {
        val pending=resumeBatch
        if(pending!=null && pending.paused && connected){
            if(batchMatches(pending)){
                launch(R.string.build,R.string.push_error){runBatch(pending,manual=true)}
                return
            }
            cancelBatch()
        }
        if(!connected){retryConnection();return}
        launch(R.string.connecting,R.string.no_watch) {
        val old=watch?:return@launch
        val w=try{refresh(old)}catch(e:CancellationException){throw e}
            catch(e:Exception){markLost(session.generation);throw e}
        markConnected(session.generation,w)
        if(!connected)return@launch
        val designs=selected.map {id->faces.first {it.id==id}}
        if(w.wireless){
            val selection=Plan(w,designs)
            if(designs.any{it.target(w.profile)?.fidelity==Fidelity.DEGRADED})plan=selection else install(selection)
            return@launch
        }
        val extra=designs.count{it.pkg !in w.installed}-w.free
        when {
            extra<=0 -> install(Plan(w,designs))
            extra==1 && designs.size==1 && w.installed.isNotEmpty() -> plan=Plan(w,designs)
            else -> notice(R.string.no_slots)
        }
    }
    }
    fun confirm(p:Plan) {
        if(!connected || watch?.node?.id!=p.watch.node.id){plan=null;retryConnection();return}
        launch(R.string.build,R.string.push_error){plan=null;install(p)}
    }
    @Suppress("DEPRECATION")
    private fun validateBuiltApk(apk:File,pkg:String,certificate:ByteArray):String {
        val pm=app.packageManager
        val flags=PackageManager.GET_SIGNING_CERTIFICATES
        val info=if(android.os.Build.VERSION.SDK_INT>=33)
            pm.getPackageArchiveInfo(apk.absolutePath,PackageManager.PackageInfoFlags.of(flags.toLong()))
        else pm.getPackageArchiveInfo(apk.absolutePath,flags)
        check(info?.packageName==pkg){"Prepared APK package does not match"}
        val signer=info?.signingInfo?.apkContentsSigners?.singleOrNull()
        check(signer!=null && MessageDigest.isEqual(signer.toByteArray(),certificate)){"Prepared APK signer does not match"}
        return apkDigest(apk)
    }
    internal fun cancelReinstall() {
        val pending=pendingReinstall ?: return
        pendingReinstall=null
        pending.apk.delete()
    }
    internal fun confirmReinstall(pending:PendingReinstall) {
        if(work!=null || pendingReinstall!==pending)return
        if(!connected || watch?.node?.id!=pending.watch.node.id || !session.current(pending.epoch) ||
            pending.mode!=buildMode ||
            SystemClock.elapsedRealtime()>pending.expires){
            cancelReinstall();reinstallReport=ReinstallReport(pending.design.entry.name,ReinstallOutcome.UNCHANGED);return
        }
        pendingReinstall=null
        launch(R.string.reinstall_title,R.string.push_error){
            var result=ReinstallOutcome.UNCHANGED
            try {
                val current=watch ?: error("Watch unavailable")
                check(current.wireless && current.node.id==pending.token.serial && session.current(pending.epoch))
                val identity=io{vault.identity()}
                io{validateBuiltApk(pending.apk,pending.token.pkg,identity.certificates.first().encoded)}
                result=io{transportMutex.withLock{adb.reinstall(current,pending.apk,pending.token){
                    work=Work(R.string.sending,it*.6f,pending.design.entry.name)
                }}}
                if(result==ReinstallOutcome.INSTALLED){selected=selected-pending.design.id}
            }catch(e:CancellationException){throw e}
            catch(_:Exception){/* no deletion before validated staging; actual transaction reports its own result */}
            finally{
                pending.apk.delete()
                reinstallReport=ReinstallReport(pending.design.entry.name,result)
                if(currentCoroutineContext().isActive)try{markConnected(session.generation,refresh(pending.watch))}
                catch(e:CancellationException){throw e}
                catch(_:Exception){markLost(session.generation)}
            }
        }
    }
    /**
     * Explicit fresh-style install, separate from a normal update. The caller
     * has warned the user that native style/settings are deleted. This button
     * must never be replayed by reconnect or ordinary batch installation.
     */
    internal fun resetPalette(f:Design,expected:Watch) {
        if(work!=null)return
        val epoch=session.generation
        val chosen=f.target(expected.profile)?:run{
            reinstallReport=ReinstallReport(f.entry.name,ReinstallOutcome.UNCHANGED);return
        }
        val pkg=f.packageFor(expected.profile)
        if(!connected || watch?.node?.id!=expected.node.id || pkg !in expected.installed ||
            faces.none{it.id==f.id && it.entry.watchfaceSha256==f.entry.watchfaceSha256}){
            reinstallReport=ReinstallReport(f.entry.name,ReinstallOutcome.UNCHANGED);return
        }
        val expectedSlot=if(expected.wireless)null else expected.ownedSlots.singleOrNull{it.packageName==pkg}
        if(!expected.wireless && (expected.protocol<3 || expectedSlot==null)){
            reinstallReport=ReinstallReport(f.entry.name,ReinstallOutcome.UNCHANGED);return
        }
        // Capture just the confirmed local draft; changes to other faces or
        // ordinary selections do not become part of this transaction.
        val opts=f.normalizedOptions(options(f),chosen.wff,expected.profile.runtimeCapabilities)
        val mode = buildMode
        launch(R.string.editor_fresh_install,R.string.push_error) {
            var outcome=ReinstallOutcome.UNCHANGED
            val apk=File.createTempFile("awa-deploy-", ".apk",app.cacheDir)
            try {
                fun stillCurrent():Boolean = session.current(epoch) && connected &&
                    watch?.node?.id==expected.node.id && watch?.wireless==expected.wireless && mode==buildMode
                check(stillCurrent())
                val current=refresh(expected)
                check(stillCurrent() && current.node.id==expected.node.id && pkg in current.installed &&
                    current.profile==expected.profile)
                if(expectedSlot!=null)check(current.protocol>=3 &&
                    current.ownedSlots.singleOrNull{it.packageName==pkg}==expectedSlot && pkg !in current.observed)
                val adbSnapshot=if(current.wireless)io{
                    transportMutex.withLock{adb.paletteResetSnapshot(current,pkg)}
                }else null
                val identity=io{vault.identity()}
                val hardware=Device(Runtime.getRuntime().availableProcessors(),
                    app.getSystemService(ActivityManager::class.java).isLowRamDevice){
                    app.getSystemService(PowerManager::class.java).currentThermalStatus>=PowerManager.THERMAL_STATUS_MODERATE
                }
                work=Work(R.string.build,0f,f.entry.name)
                val builtSha=io{
                    apk.delete()
                    val job=currentCoroutineContext().job
                    Awa(hardware).build(requireNotNull(store),f,opts,current.profile,identity,apk,BuildProgress {phase,n,total->
                        val part=n.toFloat()/total.coerceAtLeast(1)
                        val value=when(phase) {
                            BuildPhase.LOAD -> .05f*part
                            BuildPhase.LOWER -> .05f+.10f*part
                            BuildPhase.OPTIMIZE -> .15f+.22f*part
                            BuildPhase.LINK_AND_SIGN -> .37f+.13f*part
                            BuildPhase.COMPLETE -> .5f
                        }
                        work=Work(R.string.build,value,f.entry.name)
                    },Cancellation{!job.isActive},smoothMotion=mode.effectiveSmoothMotion,economyBuild=mode.economyBuild)
                    validateBuiltApk(apk,pkg,identity.certificates.first().encoded)
                }
                // All validation occurs before entering the destructive route.
                val validationToken=if(!current.wireless)io{
                    work=Work(R.string.validate,.55f,f.entry.name)
                    val validated=DwfValidatorFactory.create().validate(apk,app.packageName)
                    check(validated.failures().isEmpty())
                    validated.validationToken().also{check(it.isNotBlank())}
                }else null
                check(stillCurrent())
                check(io{apkDigest(apk)}==builtSha)
                val verified=refresh(current)
                check(stillCurrent() && verified.profile==current.profile && pkg in verified.installed)
                if(expectedSlot!=null)check(verified.protocol>=3 &&
                    verified.ownedSlots.singleOrNull{it.packageName==pkg}==expectedSlot && pkg !in verified.observed)
                // Once dispatch begins a network or process loss is UNKNOWN,
                // never falsely claim that removal did not happen or retry it.
                outcome=ReinstallOutcome.UNKNOWN
                work=Work(R.string.editor_fresh_install,.6f,f.entry.name)
                outcome=if(adbSnapshot!=null)io {
                    transportMutex.withLock{adb.resetPalette(verified,apk,adbSnapshot,builtSha){part->
                        work=Work(R.string.sending,.6f+part*.37f,f.entry.name)
                    }}
                }else io {
                    link.resetPalette(verified.node,apk,requireNotNull(expectedSlot),requireNotNull(validationToken),builtSha){part->
                        work=Work(R.string.sending,.6f+part*.37f,f.entry.name)
                    }
                }
                if(outcome==ReinstallOutcome.INSTALLED)selected=selected-f.id
            }catch(e:CancellationException){throw e}
            catch(_:Exception){/* outcome reflects whether destructive dispatch began */}
            finally{
                apk.delete()
                if(currentCoroutineContext().isActive && session.current(epoch))try{
                    val refreshed=refresh(expected)
                    if(outcome==ReinstallOutcome.INSTALLED && pkg !in refreshed.installed)outcome=ReinstallOutcome.UNKNOWN
                    markConnected(epoch,refreshed)
                }catch(e:CancellationException){throw e}
                catch(_:Exception){
                    if(outcome==ReinstallOutcome.INSTALLED)outcome=ReinstallOutcome.UNKNOWN
                    markLost(epoch)
                }
                reinstallReport=ReinstallReport(f.entry.name,outcome)
            }
        }
    }

    private suspend fun install(p:Plan) {
        cancelBatch()
        val entries=p.designs.map { f->BatchEntry(f,
            f.normalizedOptions(options(f),requireNotNull(f.target(p.watch.profile)).wff,p.watch.profile.runtimeCapabilities)) }
        val batch=ResumeBatch(p,revision,session.generation,buildMode,entries)
        resumeBatch=batch
        runBatch(batch,manual=false)
    }

    private suspend fun runBatch(batch:ResumeBatch,manual:Boolean) {
        val p=batch.plan
        val hardware=Device(Runtime.getRuntime().availableProcessors(),app.getSystemService(ActivityManager::class.java).isLowRamDevice){
            app.getSystemService(PowerManager::class.java).currentThermalStatus>=PowerManager.THERMAL_STATUS_MODERATE
        }
        var failed=R.string.key_error
        var done=0
        batch.paused=false
        batch.auto=false
        try {
            val identity=io{vault.identity()}
            val certificate=identity.certificates.first().encoded
            if(batch.signer==null)batch.signer=certificate
            if(!MessageDigest.isEqual(requireNotNull(batch.signer),certificate)){cancelBatch();error("Signing identity changed")}
            if(p.watch.wireless){
                val user=io{transportMutex.withLock{adb.installationUser(p.watch)}}
                if(batch.adbUser==null)batch.adbUser=user
                if(batch.adbUser!=user){cancelBatch();error("Watch user changed")}
            }
            while(batch.index<batch.entries.size) {
                check(resumeBatch===batch && batchMatches(batch))
                check(connected)
                val i=batch.index
                val item=batch.entries[i]
                val f=item.design
                val pkg=f.packageFor(p.watch.profile)
                val name="${f.entry.name}  ·  ${i+1}/${batch.entries.size}"
                val cached=batch.prepared
                val prepared=if(cached!=null) {
                    check(cached.mode==batch.mode && cached.apk.isFile && cached.apk.length() in 1..(64L shl 20))
                    check(resumeFileMatches(cached.apk.length(),cached.sha,io{validateBuiltApk(cached.apk,pkg,certificate)}))
                    cached
                }else {
                    failed=R.string.build_error
                    val apk=File.createTempFile("awa-deploy-", ".apk", app.cacheDir)
                    try {
                        val sha=io {
                            apk.delete()
                            val job=currentCoroutineContext().job
                            Awa(hardware).build(requireNotNull(store),f,item.options,p.watch.profile,identity,apk,BuildProgress {phase,n,total->
                                val part=n.toFloat()/total.coerceAtLeast(1)
                                val value=when(phase) {
                                    BuildPhase.LOAD -> .08f*part
                                    BuildPhase.LOWER -> .08f+.12f*part
                                    BuildPhase.OPTIMIZE -> .20f+.24f*part
                                    BuildPhase.LINK_AND_SIGN -> .44f+.1f*part
                                    BuildPhase.COMPLETE -> .54f
                                }
                                work=Work(R.string.build,value,name)
                            },Cancellation{!job.isActive},smoothMotion=batch.mode.effectiveSmoothMotion,economyBuild=batch.mode.economyBuild)
                            check(apk.length() in 1..(64L shl 20))
                            validateBuiltApk(apk,pkg,certificate)
                        }
                        Prepared(apk,sha,batch.mode).also{batch.prepared=it}
                    }catch(e:Exception){apk.delete();throw e}
                }
                check(resumeBatch===batch && batchMatches(batch) && connected)
                failed=R.string.push_error
                val decision=if(batch.dispatched && p.watch.wireless){
                    val observed=io{transportMutex.withLock{adb.installedDigest(p.watch,pkg,requireNotNull(batch.adbUser))}}
                    resumeDecision(true,true,prepared.sha,observed,batch.baseline)
                } else resumeDecision(batch.dispatched,p.watch.wireless,prepared.sha,null)
                if(decision==ResumeDecision.MANUAL && p.watch.wireless){
                    cancelBatch()
                    notice(R.string.resume_changed)
                    return
                }
                if(decision==ResumeDecision.MANUAL && !manual) {
                    batch.paused=true
                    notice(R.string.resume_uncertain)
                    return
                }
                if(decision!=ResumeDecision.CONFIRMED) {
                    if(p.watch.wireless) {
                        batch.baseline=io{transportMutex.withLock{adb.installedDigest(p.watch,pkg,requireNotNull(batch.adbUser))}}
                        batch.dispatched=true
                        val result=io{transportMutex.withLock{adb.install(p.watch,prepared.apk,pkg,requireNotNull(batch.adbUser)){work=Work(R.string.sending,.55f+it*.40f,name)}}}
                        if(result is InstallResult.Conflict) {
                            check(connected && result.token.serial==p.watch.node.id)
                            pendingReinstall=PendingReinstall(p.watch,f,prepared.apk,result.token,session.generation,SystemClock.elapsedRealtime()+300_000L,batch.mode)
                            batch.prepared=null
                            cancelBatch()
                            return
                        }
                    }else {
                        failed=R.string.validate_error
                        work=Work(R.string.validate,.56f,name)
                        val token=io {
                            val result=DwfValidatorFactory.create().validate(prepared.apk,app.packageName)
                            check(result.failures().isEmpty())
                            result.validationToken().also{check(it.isNotBlank())}
                        }
                        failed=R.string.push_error
                        work=Work(R.string.sending,.7f,name)
                        val actual=link.query(p.watch.node)
                        check(f.pkg !in actual.observed){"Face is not owned by this Push installation"}
                        val replace=when {
                            f.pkg in actual.installed -> f.pkg
                            p.replace.isNotEmpty() -> p.replace.also{check(it in actual.installed)}
                            else -> "".also{check(actual.free>0)}
                        }
                        check(connected && batchMatches(batch))
                        batch.dispatched=true
                        io {link.push(p.watch.node,prepared.apk,f.pkg,replace,token){work=Work(R.string.sending,.70f+it*.28f,name)}}
                        // The companion's acknowledgement names this package after
                        // successful add/update. Never resend it merely because a
                        // subsequent inventory refresh fails.
                    }
                }
                batch.prepared=null
                prepared.apk.delete()
                batch.dispatched=false
                batch.baseline=null
                batch.index++
                done++
                batchMutating=true
                try{selected=selected-f.id}finally{batchMutating=false}
                work=Work(R.string.sending,1f,name)
                markConnected(batch.generation,refresh(p.watch))
            }
            cancelBatch()
        } catch(e:CancellationException){cancelBatch();throw e}
        catch(e:Exception) {
            if(!session.current(batch.generation) || watch?.node?.id!=p.watch.node.id || watch?.wireless!=p.watch.wireless){cancelBatch();return}
            val live=try{markConnected(batch.generation,refresh(p.watch));connected}
                catch(c:CancellationException){throw c}
                catch(_:Exception){markLost(session.generation);false}
            if(batch.index>=batch.entries.size){cancelBatch();return}
            if(resumeBatch===batch && batch.index<batch.entries.size && batchMatches(batch) && p.replace.isEmpty() &&
                (!live || batch.dispatched)) {
                batch.paused=true
                // Push cannot prove a lost acknowledgement even when the ID is
                // present. Retain verified local bytes for a deliberate retry.
                batch.auto=!live && (!batch.dispatched || p.watch.wireless)
                notice(if(batch.auto)R.string.resume_paused else R.string.resume_uncertain)
            }else {
                cancelBatch()
                android.util.Log.w("Wearhyst", "Install batch failed", e)
                notice(failed, formatErrorDetail(e))
            }
        } finally {
            if(done>0 && resumeBatch!==batch)completed=batch.index
            if(currentCoroutineContext().isActive && session.current(batch.generation) && connected) {
                try{markConnected(session.generation,refresh(p.watch))}
                catch(e:CancellationException){throw e}
                catch(_:Exception){markLost(session.generation)}
            }
        }
    }

    fun remove(w:Watch,packages:Set<String> = w.installed.toSet()) {
        if(!connected || watch?.node?.id!=w.node.id){retryConnection();return}
        require(packages.isNotEmpty() && packages.all{it in w.installed})
        launch(R.string.removing,R.string.push_error){
            val epoch=session.generation
            try {
                val actual=refresh(w)
                markConnected(epoch,actual)
                val requested=packages.intersect(actual.installed.toSet())
                if(requested.isEmpty()){
                    val observed=packages.intersect(actual.observed.toSet()).sorted()
                    removalOutcome=RemovalOutcome(observed.isEmpty(),packages.size,observed.size,observed,
                        if(observed.isEmpty())"ok" else "not_owned")
                    return@launch
                }
                val result=if(w.wireless)io{transportMutex.withLock{adb.remove(actual,requested)}}
                else if(actual.protocol>=2 && requested.size==1) link.query(actual.node,requested.toList(),one=true)
                else if(requested==actual.installed.toSet())link.query(actual.node,requested.sorted())
                else {
                    removalOutcome=RemovalOutcome(false,packages.size,requested.size,requested.sorted(),"inventory_changed_or_unconfirmed")
                    return@launch
                }
                markConnected(epoch,result)
                val remaining=packages.intersect(result.visibleInstalled().toSet()).sorted()
                removalOutcome=result.operation ?: RemovalOutcome(remaining.isEmpty(),packages.size,remaining.size,remaining,
                    if(remaining.isEmpty())"ok" else "platform_refused")
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                // A rejected uninstall does not mean the connection is gone.
                try {
                    val fresh=refresh(w)
                    markConnected(epoch,fresh)
                    val remaining=packages.intersect(fresh.visibleInstalled().toSet()).sorted()
                    removalOutcome=RemovalOutcome(remaining.isEmpty(),packages.size,remaining.size,remaining,
                        if(remaining.isEmpty())"ok" else "platform_refused")
                } catch(c:CancellationException){throw c}
                catch(_:Exception){markLost(epoch);throw e}
            }
        }
    }
    private suspend fun refreshKey() {
        try { fingerprint=io {
            MessageDigest.getInstance("SHA-256").digest(vault.identity().certificates.first().encoded)
                .joinToString(":"){"%02X".format(it)}
        }} catch(e:Exception){
            android.util.Log.w("Wearhyst", "Failed to read signing key", e)
            notice(R.string.key_error, formatErrorDetail(e))
        }
    }
    fun keyFile(uri:Uri,export:Boolean,pass:CharArray)=launch(R.string.key,R.string.key_error){
        try {
            io {
                if(export) {
                    val bytes=vault.export(pass)
                    requireNotNull(app.contentResolver.openOutputStream(uri,"wt")).use {it.write(bytes)}
                } else {
                    val data=requireNotNull(app.contentResolver.openInputStream(uri)).use {
                        val out=java.io.ByteArrayOutputStream()
                        val buf=ByteArray(4096)
                        while(true){val n=it.read(buf);if(n<0)break;require(out.size()+n<=65536);out.write(buf,0,n)}
                        out.toByteArray()
                    }
                    vault.restore(pass,data)
                }
            }
            refreshKey()
            Toast.makeText(app,R.string.saved,Toast.LENGTH_SHORT).show()
        } finally {pass.fill(' ')}
    }
    override fun onCleared(){LivePhone.get(app).onWaymarkWatchLost();cancelBatch();cancelReinstall();session.disconnect();observer?.cancel();monitor?.cancel();probe?.cancel();adb.close();store?.close()}
}
