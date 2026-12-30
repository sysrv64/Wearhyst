// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.os.*
import android.view.Gravity
import android.widget.TextView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.wear.watchfacepush.WatchFacePushManager
import androidx.wear.watchfacepush.WatchFacePushManagerFactory
import com.google.android.gms.tasks.*
import com.google.android.gms.wearable.*
import java.io.*
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import org.json.*
import studio.sysrv.wearhyst.runtime.RuntimeAvailability
import studio.sysrv.wearhyst.runtime.WearRuntimeRegistry
import studio.sysrv.wearhyst.runtime.LiveStore
import studio.sysrv.wearhyst.runtime.LiveUpdates
import studio.sysrv.wearhyst.live.LiveWire

class WatchActivity : Activity() {
    private val ui = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var text: TextView
    private lateinit var liveStatus: TextView
    private lateinit var liveToggle: Button
    private lateinit var resetPhone: Button
    private val liveStore by lazy { LiveStore(this) }

    private fun refreshLiveStatus() {
        val enabled = liveStore.enabled()
        val snapshot = liveStore.load()
        liveStatus.text = getString(when {
            !enabled -> R.string.live_paused
            snapshot != null && !snapshot.empty -> R.string.live_ready
            else -> R.string.live_waiting
        })
        liveToggle.text = getString(if (enabled) R.string.live_pause else R.string.live_allow)
        resetPhone.isEnabled = liveStore.hasBinding()
    }

    private fun changeLive(action: () -> Boolean) {
        ui.launch {
            val ok = withContext(Dispatchers.IO) { action() }
            if (ok) {
                LiveUpdates.request(this@WatchActivity)
                refreshLiveStatus()
            } else liveStatus.text = getString(R.string.live_save_error)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val pad = (resources.displayMetrics.widthPixels * .13).toInt()
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad, pad / 2, pad, pad / 2)
            setBackgroundColor(0xff05120e.toInt())
        }
        text = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 15f
            text = "Wearhyst\n\n" + getString(R.string.checking)
            setTextColor(0xffb9f5d7.toInt())
        }
        liveStatus = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            setPadding(0, 12, 0, 6)
            setTextColor(0xffc4d6cb.toInt())
        }
        liveToggle = Button(this).apply {
            setOnClickListener { changeLive { liveStore.setEnabled(!liveStore.enabled()) } }
        }
        resetPhone = Button(this).apply {
            text = getString(R.string.live_reset_phone)
            setOnClickListener {
                AlertDialog.Builder(this@WatchActivity)
                    .setMessage(R.string.live_reset_confirm)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.live_reset_phone) { _, _ ->
                        changeLive { liveStore.resetPhone() }
                    }.show()
            }
        }
        body.addView(text)
        body.addView(liveStatus)
        body.addView(liveToggle)
        body.addView(resetPhone)
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(body) })
        refreshLiveStatus()
    }

    override fun onStart() {
        super.onStart()
        refreshLiveStatus()
        ui.launch {
            val message =
                try {
                    withTimeout(10_000L) {
                        // This is only a local readiness check, not a claim that the
                        // phone app's matching-signature Data Layer RPC has succeeded.
                        WatchFacePushManagerFactory.createWatchFacePushManager(this@WatchActivity)
                            .listWatchFaces()
                        val nodes =
                            Wearable.getNodeClient(this@WatchActivity).connectedNodes.await()
                        if (nodes.isEmpty()) R.string.phone_missing else R.string.ready
                    }
                } catch (e: CancellationException) {
                    if (e is TimeoutCancellationException) R.string.bridge_error else throw e
                } catch (_: Exception) {
                    R.string.bridge_error
                }
            text.text = "Wearhyst\n\n" + getString(message)
            refreshLiveStatus()
        }
    }

    override fun onStop() {
        ui.coroutineContext.cancelChildren()
        super.onStop()
    }

    override fun onDestroy() {
        ui.cancel()
        super.onDestroy()
    }
}

/** Data Layer authenticates application ID and signing certificate on both endpoints. */
class Bridge : WearableListenerService() {
    private val manager by lazy { WatchFacePushManagerFactory.createWatchFacePushManager(this) }
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Service recreations and parallel channels must not overlap slot mutations.
    companion object {
        private val mutex = Mutex()
    }

    private val inventory by lazy {
        PushInventory(
            list = {
                val response = manager.listWatchFaces()
                PushStatus(
                    response.remainingSlotCount,
                    response.installedWatchFaceDetails.map {
                        PushSlot(it.slotId, it.packageName, it.versionCode)
                    },
                )
            },
            remove = { manager.removeWatchFace(it) },
            settle = { delay(it) },
        )
    }

    /**
     * Android has no wildcard package-visibility declaration. Probe only exact names offered by the
     * authenticated phone's signed catalogue, and do not confuse visibility with an owned Push
     * slot.
     */
    private fun observedPackages(candidates: Set<String>, owned: Set<String>): List<String> =
        CatalogueObservation.observed(candidates, owned) { pkg ->
            try {
                packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
                true
            } catch (_: PackageManager.NameNotFoundException) {
                // Not visible is not proof that a standalone package is absent.
                false
            }
        }

    private val channels = java.util.concurrent.ConcurrentHashMap.newKeySet<ChannelClient.Channel>()

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onPeerDisconnected(peer: com.google.android.gms.wearable.Node) {
        if (LiveStore(this).invalidateWaymark(peer.id)) LiveUpdates.request(this)
    }

    override fun onRequest(nodeId: String, path: String, request: ByteArray): Task<ByteArray> {
        val task = TaskCompletionSource<ByteArray>()
        jobs.launch {
            try {
                if (path == LiveWire.PATH || path == LiveWire.WINDOW_PATH || path == LiveWire.WAYMARK_PATH) {
                    // Data Layer checks the application ID and signer. This target-specific
                    // RPC is independent of Push slot mutations and never carries APKs.
                    require(LiveWire.matchesPath(path, request))
                    when (LiveStore(this@Bridge).applyPacket(nodeId, request)) {
                        LiveStore.Result.APPLIED -> LiveUpdates.request(this@Bridge)
                        LiveStore.Result.UNCHANGED -> Unit
                        LiveStore.Result.REJECTED -> error("live snapshot rejected")
                    }
                    task.setResult(LiveWire.ACK)
                    return@launch
                }
                require(
                    request.size <=
                        if (path == "/wearhyst/info") CatalogueObservation.MAX_REQUEST_BYTES
                        else 16_384
                )
                val result = mutex.withLock {
                    val requested =
                        when (path) {
                            "/wearhyst/remove" ->
                                request
                                    .decodeToString(throwOnInvalidSequence = true)
                                    .split('|')
                                    .filter { it.isNotEmpty() }
                                    .toSet()
                            "/wearhyst/remove-one" ->
                                setOf(request.decodeToString(throwOnInvalidSequence = true))
                            "/wearhyst/info" -> null
                            else -> error("protocol")
                        }
                    // The old mutation request format remains unchanged. A raw
                    // observation name is not included in an owned removal.
                    val candidates =
                        if (requested == null) {
                            CatalogueObservation.parse(request)
                        } else {
                            require(
                                requested.size in 1..128 &&
                                    requested.all(CatalogueObservation::validPackage)
                            )
                            requested
                        }
                    var failure: String? = null
                    val status =
                        try {
                            when (path) {
                                "/wearhyst/remove" -> inventory.removeAll(requireNotNull(requested))
                                "/wearhyst/remove-one" ->
                                    inventory.removeOne(requireNotNull(requested).single())
                                else -> inventory.status()
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (requested == null) throw e
                            failure =
                                if (e is WatchFacePushManager.RemoveWatchFaceException)
                                    "platform_" + e.errorCode
                                else "inventory_changed_or_unconfirmed"
                            // A partial or uncertain removal is not a lost connection.
                            // If platform listing also fails, propagate a genuine RPC failure.
                            inventory.status()
                        }
                    val response =
                        JSONObject()
                            .put("sdk", Build.VERSION.SDK_INT)
                            .put("free", status.free)
                            .put("protocol", 4)
                            .put("runtimeVersion", WearRuntimeRegistry.VERSION)
                            .put(
                                "installed",
                                JSONArray(status.slots.map { it.packageName }.distinct()),
                            )
                            .put(
                                "slots",
                                JSONArray(
                                    status.slots.map {
                                        JSONObject()
                                            .put("packageName", it.packageName)
                                            .put("slotId", it.slotId)
                                            .put("versionCode", it.versionCode)
                                    }
                                ),
                            )
                            .put(
                                "runtimeCapabilities",
                                JSONArray(RuntimeAvailability.capabilities(this@Bridge)),
                            )
                    // Optional, bounded current-package observation is not Push ownership.
                    // If the system cannot enumerate the known identities, omit rather than
                    // report a falsely authoritative empty inventory.
                    val observed =
                        try {
                            observedPackages(
                                    candidates,
                                    status.slots.map { it.packageName }.toSet(),
                                )
                                .also {
                                    response.put("observed", JSONArray(it))
                                }
                        } catch (_: SecurityException) {
                            emptyList() /* unavailable */
                        }
                    if (requested != null) {
                        // A face found only by package visibility is not controlled by
                        // Push. Do not claim we removed it merely because it has no slot.
                        if (failure == null && requested.any { it in observed })
                            failure = "not_owned"
                        val failed = requested.filter { pkg ->
                            status.slots.any { it.packageName == pkg } || pkg in observed
                        }
                        val operation =
                            JSONObject()
                                .put("ok", failure == null && failed.isEmpty())
                                .put("requested", requested.size)
                                .put("remaining", failed.size)
                                .put("failedPackages", JSONArray(failed))
                                .put(
                                    "code",
                                    failure
                                        ?: if (failed.isEmpty()) "ok"
                                        else "inventory_changed_or_unconfirmed",
                                )
                        response.put("operation", operation)
                    }
                    response.toString().toByteArray()
                }
                task.setResult(result)
            } catch (e: Exception) {
                task.setException(e)
            }
        }
        return task.task
    }

    override fun onChannelOpened(channel: ChannelClient.Channel) {
        val reset = channel.path == "/wearhyst/palette-reset"
        if (!reset && channel.path != "/wearhyst/apk") return
        val client = Wearable.getChannelClient(this)
        channels.add(channel)
        jobs.launch {
            val timer = jobs.launch {
                delay(360_000)
                client.close(channel)
            }
            val file = File.createTempFile("push", ".apk", cacheDir)
            try {
                val input = DataInputStream(client.getInputStream(channel).await().buffered())
                val out = DataOutputStream(client.getOutputStream(channel).await())
                val pkg = input.readUTF()
                val replace = input.readUTF()
                val token = input.readUTF()
                require(
                    pkg.matches(
                        Regex(Regex.escape(packageName) + """[.]watchfacepush[.][a-z0-9_]+""")
                    ) && token.isNotBlank()
                )
                val expected =
                    if (reset)
                        PushSlot(replace, pkg, input.readLong()).also {
                            require(
                                replace.length in 1..256 &&
                                    replace.none(Char::isISOControl) &&
                                    it.versionCode > 0
                            )
                        }
                    else null
                val expectedSha = if (reset) input.readUTF() else null
                val digest = if (reset) MessageDigest.getInstance("SHA-256") else null
                var left = input.readInt()
                require(left in 1..(64 shl 20))
                file.outputStream().buffered().use { dst ->
                    val bytes = ByteArray(65536)
                    while (left > 0) {
                        val n = input.read(bytes, 0, minOf(left, bytes.size))
                        require(n > 0)
                        dst.write(bytes, 0, n)
                        digest?.update(bytes, 0, n)
                        left -= n
                    }
                }
                // Check the exact staged bytes and archive identity before any
                // slot mutation; the new protocol never deletes on a bad digest.
                if (reset)
                    require(
                        resetDigestMatches(
                            requireNotNull(expectedSha),
                            requireNotNull(digest).digest(),
                        )
                    )
                // Check the actual archive identity before any slot mutation.
                val archive =
                    packageManager.getPackageArchiveInfo(
                        file.absolutePath,
                        PackageManager.PackageInfoFlags.of(0L),
                    )
                require(archive?.packageName == pkg) { "Unexpected APK package" }
                val archiveVersion = requireNotNull(archive).longVersionCode
                require(archiveVersion > 0)
                val response = mutex.withLock {
                    if (expected != null) {
                        // The whole APK has been received, archive identity checked,
                        // and validation token generated by the phone before removal.
                        inventory
                            .resetOwned(expected) {
                                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                                    .use { fd ->
                                        val added = manager.addWatchFace(fd, token)
                                        check(added.versionCode == archiveVersion)
                                        PushSlot(added.slotId, added.packageName, added.versionCode)
                                    }
                            }
                            .name
                    } else {
                        val list = inventory.status()
                        val same = list.slots.filter { it.packageName == pkg }
                        require(same.size <= 1)
                        val replacement =
                            if (replace.isNotEmpty()) {
                                // Only the specifically confirmed replacement can be modified.
                                // A retry is safe if the intended package already occupies it.
                                val candidates = list.slots.filter { it.packageName == replace }
                                require(candidates.size <= 1)
                                candidates.singleOrNull()
                                    ?: same.singleOrNull()
                                    ?: error("Replacement slot changed")
                            } else same.singleOrNull()
                        require(same.isEmpty() || replacement?.slotId == same.single().slotId)
                        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use {
                            fd ->
                            val added =
                                if (replacement != null)
                                    manager.updateWatchFace(replacement.slotId, fd, token)
                                else {
                                    require(list.free > 0)
                                    manager.addWatchFace(fd, token)
                                }
                            check(added.packageName == pkg)
                        }
                        pkg
                    }
                }
                out.writeUTF(response)
                out.flush()
                input.read() // peer acknowledges before the channel closes
            } catch (e: Exception) {
                runCatching {
                    DataOutputStream(client.getOutputStream(channel).await()).apply {
                        writeUTF("error")
                        flush()
                    }
                }
            } finally {
                timer.cancel()
                file.delete()
                channels.remove(channel)
                client.close(channel)
            }
        }
    }

    override fun onDestroy() {
        val client = Wearable.getChannelClient(this)
        channels.forEach { client.close(it) }
        channels.clear()
        jobs.cancel()
        super.onDestroy()
    }
}
