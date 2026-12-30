// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

/** Main-thread session epoch: late results from a previous route are not current. */
internal enum class ConnectionStatus { OFFLINE, CONNECTING, ONLINE, RECONNECTING }

/** A foreground heartbeat is distinct from a low-frequency recovery probe. */
internal enum class ForegroundProbe { NONE, HEARTBEAT, RECOVERY }

/** Transport state is deliberately not a navigation destination. */
internal enum class WatchScreen { GATE, CATALOGUE }
internal data class WatchNavigation(val screen: WatchScreen, val epoch: Long)

/** Only the previously authenticated node becoming reachable can restart a burst. */
internal fun rememberedCapabilityReturned(previous:Set<String>?, now:Set<String>, expectedId:String?):Boolean =
    expectedId!=null && expectedId in now && previous?.contains(expectedId)!=true

internal fun foregroundProbeDelay(wireless: Boolean, connected: Boolean): Long =
    if (!connected) 15_000L else if (wireless) 30_000L else 60_000L

internal class ConnectionSession(initialNavigationEpoch: Long = 0) {
    var navigationEpoch: Long = initialNavigationEpoch.coerceAtLeast(0)
        private set
    var generation: Long = 0
        private set
    var status = ConnectionStatus.OFFLINE
        private set
    private var wasOnline = false
    private var sentLoss = false
    private var retryIndex = 0

    fun begin(): Long {
        generation++
        wasOnline = false
        sentLoss = false
        retryIndex = 0
        status = ConnectionStatus.CONNECTING
        return generation
    }

    fun current(epoch: Long) = epoch == generation

    fun online(epoch: Long): Boolean {
        if (!current(epoch)) return false
        wasOnline = true
        sentLoss = false
        retryIndex = 0
        status = ConnectionStatus.ONLINE
        return true
    }

    /** True exactly once per loss of a previously confirmed connection. */
    fun lost(epoch: Long): Boolean {
        if (!current(epoch)) return false
        status = ConnectionStatus.OFFLINE
        if (!wasOnline || sentLoss) return false
        sentLoss = true
        return true
    }

    fun reconnecting(epoch: Long): Boolean {
        if (!current(epoch)) return false
        status = ConnectionStatus.RECONNECTING
        return true
    }

    fun nextRetryDelay(epoch:Long):Long? {
        if(!current(epoch) || status==ConnectionStatus.ONLINE)return null
        val delay=retryDelaysMillis.getOrNull(retryIndex) ?: return null
        retryIndex++
        return delay
    }

    fun hasRetryBudget(epoch: Long) = current(epoch) && retryIndex < retryDelaysMillis.size

    /**
     * A failed burst must not disable recovery forever. Allow a single periodic
     * probe while the UI is foreground, only for the previously confirmed route.
     * It never replenishes the burst budget or overlaps building/installing.
     */
    fun foregroundProbe(epoch: Long, foreground: Boolean, hasWatch: Boolean, busy: Boolean, probeActive: Boolean): ForegroundProbe {
        if (!current(epoch) || !foreground || !hasWatch || busy || probeActive) return ForegroundProbe.NONE
        return when (status) {
            ConnectionStatus.ONLINE -> ForegroundProbe.HEARTBEAT
            ConnectionStatus.OFFLINE -> ForegroundProbe.RECOVERY
            ConnectionStatus.CONNECTING, ConnectionStatus.RECONNECTING -> ForegroundProbe.NONE
        }
    }

    /** User retry, foreground re-entry, or a new reachable capability event. */
    fun resetRetryBudget(epoch:Long){
        if(current(epoch))retryIndex=0
    }

    fun navigation(hasLastConfirmedWatch: Boolean): WatchNavigation =
        WatchNavigation(if(hasLastConfirmedWatch) WatchScreen.CATALOGUE else WatchScreen.GATE,navigationEpoch)

    /** Forgetting is the only operation that resets transient screen navigation. */
    fun forget() {
        disconnect()
        navigationEpoch=if(navigationEpoch==Long.MAX_VALUE)0 else navigationEpoch+1
    }

    fun disconnect() {
        generation++
        wasOnline = false
        sentLoss = false
        retryIndex = 0
        status = ConnectionStatus.OFFLINE
    }
}

/** Up to four automatic attempts after a genuine loss with faster initial retry. */
internal val retryDelaysMillis = listOf(500L, 1_500L, 3_000L, 6_000L)

internal data class WirelessEndpoint(val host: String, val port: Int) {
    init {
        require(port in 1..65535)
        require(localIpv4(host))
    }
    companion object {
        /** Parse numerically, not by DNS. Wireless debugging must stay on a local IPv4 LAN. */
        fun localIpv4(host: String): Boolean {
            val parts = host.split('.')
            if (parts.size != 4 || parts.any { it.isEmpty() || it.length > 3 || it.any { c -> c !in '0'..'9' } }) return false
            val values = parts.map { it.toIntOrNull() ?: return false }
            if (values.any { it !in 0..255 }) return false
            val (a,b) = values
            return a == 10 || a == 172 && b in 16..31 || a == 192 && b == 168 || a == 169 && b == 254
        }
    }
}

/** Match only an authenticated ADB pairing GUID: never search arbitrary LAN devices. */
internal fun matchesAdbService(service: String, guid: String): Boolean {
    if (!guid.matches(Regex("[A-Za-z0-9_-]{1,100}"))) return false
    val name = "adb-" + guid.removePrefix("adb-")
    return service == name || (service.startsWith("$name-") &&
        service.substring(name.length + 1).matches(Regex("[A-Za-z0-9]{1,24}")))
}

/** Two distinct DNS-SD services, never legacy TCP or arbitrary port probing. */
internal enum class AdbService(val type:String) {
    PAIR("_adb-tls-pairing._tcp."), CONNECT("_adb-tls-connect._tcp.")
}

/** DNS-SD names are hints. Offer only a unique matching endpoint; the caller
 * still requires PAKE or a successful TLS ADB session and verified identity. */
internal data class AdbLookup(val service:AdbService,val guid:String?,val host:String?=null) {
    init {
        require(guid!=null || !host.isNullOrBlank())
        require(host==null || WirelessEndpoint.localIpv4(host))
        require(guid==null || guid.matches(Regex("[A-Za-z0-9_-]{1,100}")))
    }
    fun acceptsName(name:String):Boolean =
        if(guid!=null)matchesAdbService(name,guid)
        else name.startsWith("adb-") && name.length in 5..100

    fun endpoints(name:String,addresses:List<String>,port:Int):Set<WirelessEndpoint> =
        if(!acceptsName(name)||port !in 1..65535)emptySet()
        else addresses.asSequence().filter{WirelessEndpoint.localIpv4(it) && (host==null||it==host)}
            .map{WirelessEndpoint(it,port)}.toSet()

    fun unique(endpoints:Collection<WirelessEndpoint>):WirelessEndpoint? =
        endpoints.toSet().singleOrNull()
}
