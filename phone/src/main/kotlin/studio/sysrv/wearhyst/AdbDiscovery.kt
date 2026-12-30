// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import java.net.Inet4Address
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Bounded foreground DNS-SD for an explicitly supplied IP or paired GUID.
 * It does not send TCP probes, guess ports or initiate pairing. */
internal class AdbDiscovery(context: Context) {
    private val manager = context.getSystemService(NsdManager::class.java)
    private val wifi = context.getSystemService(WifiManager::class.java)

    suspend fun find(guid:String,expectedHost:String?=null):WirelessEndpoint? =
        search(AdbLookup(AdbService.CONNECT,guid,expectedHost))

    @Suppress("DEPRECATION")
    suspend fun search(query:AdbLookup):WirelessEndpoint? {
        val nsd=manager ?: return null
        val candidates=Channel<NsdServiceInfo>(16)
        val resolved=linkedSetOf<WirelessEndpoint>()
        val seen=mutableSetOf<String>()
        var requested=false
        // Older Android versions need a short multicast lock even in foreground.
        val multicast=if(Build.VERSION.SDK_INT<=33) runCatching {
            wifi?.createMulticastLock("Wearhyst:adb-discovery")?.apply{
                setReferenceCounted(false);acquire()
            }
        }.getOrNull() else null
        val listener=object:NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(type:String,code:Int){candidates.close()}
            override fun onStopDiscoveryFailed(type:String,code:Int)=Unit
            override fun onDiscoveryStarted(type:String)=Unit
            override fun onDiscoveryStopped(type:String){candidates.close()}
            override fun onServiceLost(service:NsdServiceInfo)=Unit
            override fun onServiceFound(service:NsdServiceInfo){
                if(query.acceptsName(service.serviceName))candidates.trySend(service)
            }
        }
        try {
            nsd.discoverServices(query.service.type,NsdManager.PROTOCOL_DNS_SD,listener)
            requested=true
            // Observe briefly after a unique GUID match so duplicate same-host
            // advertisements are still caught without stalling the full 5.5s window.
            withTimeoutOrNull(5_500L){
                while(true){
                    val service=if(resolved.size==1 && query.guid!=null){
                        withTimeoutOrNull(350L){candidates.receiveCatching().getOrNull()} ?: break
                    } else {
                        candidates.receiveCatching().getOrNull() ?: break
                    }
                    val key=service.serviceName + if(Build.VERSION.SDK_INT>=33) ":${service.network}" else ""
                    if(!seen.add(key))continue
                    val result=withTimeoutOrNull(2_000L){resolve(service)}?:continue
                    val addresses=if(Build.VERSION.SDK_INT>=34)result.hostAddresses else listOfNotNull(result.host)
                    val ipv4=addresses.filterIsInstance<Inet4Address>().mapNotNull{it.hostAddress}
                    resolved+=query.endpoints(result.serviceName,ipv4,result.port)
                    if(resolved.size>1)break
                }
            }
            return query.unique(resolved)
        }catch(e:CancellationException){throw e}
        catch(_:Exception){return null}
        finally{
            candidates.cancel()
            if(requested)runCatching{nsd.stopServiceDiscovery(listener)}
            runCatching{multicast?.release()}
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(service:NsdServiceInfo):NsdServiceInfo? =
        suspendCancellableCoroutine { continuation ->
            val nsd=manager
            if(nsd==null){continuation.resume(null);return@suspendCancellableCoroutine}
            val completed=AtomicBoolean(false)
            val listener=object:NsdManager.ResolveListener{
                override fun onResolveFailed(info:NsdServiceInfo,code:Int){
                    if(completed.compareAndSet(false,true)&&continuation.isActive)continuation.resume(null)
                }
                override fun onServiceResolved(info:NsdServiceInfo){
                    if(completed.compareAndSet(false,true)&&continuation.isActive)continuation.resume(info)
                }
            }
            try{
                nsd.resolveService(service,listener)
                if(Build.VERSION.SDK_INT>=34)continuation.invokeOnCancellation {
                    if(completed.compareAndSet(false,true))runCatching{nsd.stopServiceResolution(listener)}
                }
            }catch(_:Exception){
                if(completed.compareAndSet(false,true)&&continuation.isActive)continuation.resume(null)
            }
        }
}
