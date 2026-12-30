// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import android.content.Context
import com.google.android.gms.wearable.*
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import java.io.*
import java.net.*
import studio.sysrv.wearos.toolkit.WatchProfile
import studio.sysrv.awa.CollectionFile

data class OwnedPushSlot(val slotId:String,val packageName:String,val versionCode:Long)

data class Watch(val node:Node,val profile:WatchProfile,val free:Int,val installed:List<String>,
    val protocol:Int=1,val observed:List<String> = emptyList(),internal val operation:RemovalOutcome?=null,
    internal val ownedSlots:List<OwnedPushSlot> = emptyList())
class Link(private val context:Context) {
    companion object { const val CAPABILITY = "wearhyst_push_v1" }

    private val peerProtocols = java.util.concurrent.ConcurrentHashMap<String, Int>()
    @Volatile private var observationRequests: List<ByteArray> = listOf(ByteArray(0))

    internal fun setCataloguePackages(packages: Set<String>) {
        observationRequests = catalogueObservationRequests(packages)
    }

    /** First prefer reachable app capabilities. Older/stale capability caches may
     * omit the bridge; a direct, authenticated Data Layer RPC verifies a candidate. */
    // A local timeout is a recoverable communication failure, not cancellation of
    // the entire user operation. Parent coroutine cancellation still propagates.
    private suspend fun <T:Any> timed(ms:Long,block:suspend ()->T):T =
        withTimeoutOrNull(ms){block()} ?: throw IOException("Wear OS connection timed out")

    private suspend fun reachableCapabilities():Set<Node> = try {
        timed(5_000L) {
            Wearable.getCapabilityClient(context)
                .getCapability(CAPABILITY,CapabilityClient.FILTER_REACHABLE).await().nodes
        }
    } catch(e:CancellationException){throw e}
    catch(_:Exception){emptySet()}

    private suspend fun connectedNodes():List<Node> =
        timed(7_000L){Wearable.getNodeClient(context).connectedNodes.await()}

    suspend fun nodes():List<Node> {
        val capable=reachableCapabilities()
        val reachable=if(capable.isNotEmpty())capable.toList() else connectedNodes()
        return reachable.distinctBy{it.id}.sortedWith(compareByDescending<Node>{it.isNearby}.thenBy{it.displayName})
    }

    /**
     * Recovery is identity-bound. A different watch's capability announcement
     * must not hide a remembered node whose own capability cache is stale.
     */
    suspend fun rememberedNode(id:String):Node? =
        reachableCapabilities().firstOrNull{it.id==id} ?: connectedNodes().firstOrNull{it.id==id}

    /** Reachability hints, not proof of a healthy RPC or authenticated app bridge. */
    suspend fun observe(onChange:(Set<String>)->Unit) {
        val client=Wearable.getCapabilityClient(context)
        val listener=CapabilityClient.OnCapabilityChangedListener { info -> onChange(info.nodes.map{it.id}.toSet()) }
        // Remove the listener even if cancellation races completion of addListener.
        val registration=client.addListener(listener,CAPABILITY)
        try {
            registration.await()
            awaitCancellation()
        } finally {
            registration.addOnCompleteListener { if(it.isSuccessful) client.removeListener(listener,CAPABILITY) }
        }
    }

    suspend fun query(node: Node, remove: List<String>? = null, one: Boolean = false): Watch =
        timed(if (remove == null) 45_000L else 120_000L) {
            require(remove == null || remove.isNotEmpty() && remove.all(InstalledInventory::valid))
            if (one) require(remove?.size == 1)
            val path = if (remove == null) "/wearhyst/info" else if (one) "/wearhyst/remove-one" else "/wearhyst/remove"
            // Old watches ignore the info payload but enforce a smaller bound.
            // First discover the peer protocol using an empty query; only v4
            // peers receive bounded observation batches.
            val client = Wearable.getMessageClient(context)
            suspend fun read(request: ByteArray): Watch {
                val maxAttempts = if (remove == null) 2 else 1
                var lastError: IOException? = null
                for (attempt in 1..maxAttempts) {
                    try {
                        val response = timed(if (remove == null) 20_000L else 120_000L) {
                            client.sendRequest(node.id, path, request).await()
                        }
                        require(response.size in 1..131072)
                        return parseWatch(node, JSONObject(response.decodeToString(throwOnInvalidSequence = true)))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IOException) {
                        lastError = e
                        if (attempt < maxAttempts) delay(1_000L) else throw e
                    }
                }
                throw lastError ?: IOException("Wear OS connection timed out")
            }
            if (remove == null) {
                var snapshot = if ((peerProtocols[node.id] ?: 0) >= 4) null else read(ByteArray(0))
                val protocol = snapshot?.protocol ?: peerProtocols[node.id] ?: 1
                peerProtocols[node.id] = protocol
                if (protocol >= 4) {
                    val observed = mutableSetOf<String>()
                    val requests = observationRequests
                    for ((index, request) in requests.withIndex()) {
                        val response = try {
                            read(request)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (index != 0 || snapshot != null || request.size <= 16_384) throw e
                            val legacy = read(ByteArray(0))
                            if (legacy.protocol >= 4) throw e
                            legacy
                        }
                        if (response.protocol >= 4) {
                            val requested = if (request.isEmpty()) emptySet() else
                                request.decodeToString().dropLast(1).split('\n').drop(1).toSet()
                            require(response.observed.all { it in requested }) {
                                "Protocol observation contains unrequested packages"
                            }
                        }
                        snapshot = response
                        peerProtocols[node.id] = response.protocol
                        observed += response.observed
                        // A downgraded companion may ignore the payload.
                        if (response.protocol < 4) break
                    }
                    requireNotNull(snapshot).let { latest -> latest.copy(observed = (observed - latest.installed.toSet()).sorted()) }
                } else requireNotNull(snapshot)
            } else {
                val mutation = read(remove.joinToString("|").toByteArray())
                if (mutation.protocol >= 4) {
                    // A mutation response observes only requested names. Refresh
                    // the authenticated dynamic list before replacing the UI's
                    // inventory; preserve the mutation's explicit result.
                    val fresh = try {
                        query(node)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (fresh != null) fresh.copy(operation = mutation.operation) else mutation
                } else mutation
            }
        }

    private fun parseWatch(node: Node, json: JSONObject): Watch {
        fun names(key:String, max: Int = 128):List<String>{
            val values=json.optJSONArray(key) ?: return emptyList()
            require(values.length() in 0..max)
            val list=List(values.length()){values.getString(it)}
            require(list.distinct().size==list.size && list.all(InstalledInventory::valid))
            return list.sorted()
        }
        val installed=names("installed")
        require(json.has("installed"))
        val caps=json.optJSONArray("runtimeCapabilities")
        require(caps==null || caps.length()<=16)
        val runtime=if(caps==null) emptySet() else (0 until caps.length()).map{caps.getString(it)}
            .filter{it.matches(Regex("[a-z0-9-]{1,64}"))}.toSet()
        val watch=WatchProfile(json.getInt("sdk"),pushApiAvailable=true,runtimeCapabilities=runtime)
        require(watch.sdk>=36 && watch.maxWff>=4)
        val free=json.getInt("free")
        require(free in 0..128)
        val observed=names("observed", MAX_CATALOGUE_OBSERVATION_NAMES).filterNot{it in installed}
        val protocol=json.optInt("protocol",1).coerceIn(1,4)
        // Slot IDs are an optional reset capability, not a prerequisite for
        // ordinary catalogue access. Older peers and malformed/ambiguous slot
        // snapshots fail closed for reset without breaking normal connection.
        val slots=if(protocol>=3)runCatching {
            val array=requireNotNull(json.optJSONArray("slots"))
            require(array.length()<=128)
            List(array.length()){i->
                val entry=array.getJSONObject(i)
                val slot=entry.getString("slotId");val pkg=entry.getString("packageName")
                val version=entry.getLong("versionCode")
                require(slot.length in 1..256 && slot.none(Char::isISOControl) &&
                    pkg in installed && InstalledInventory.valid(pkg) && version>0)
                OwnedPushSlot(slot,pkg,version)
            }.also { require(it.map(OwnedPushSlot::slotId).distinct().size==it.size) }.sortedBy(OwnedPushSlot::slotId)
        }.getOrDefault(emptyList()) else emptyList()
        val operation=json.optJSONObject("operation")?.let { result ->
            val failed=result.optJSONArray("failedPackages")
            require(failed==null || failed.length()<=128)
            val failedPackages=if(failed==null)emptyList() else List(failed.length()){failed.getString(it)}
            require(failedPackages.all(InstalledInventory::valid))
            val requested=result.getInt("requested")
            val remaining=result.getInt("remaining")
            require(requested in 0..128 && remaining in 0..128)
            RemovalOutcome(result.getBoolean("ok"),requested,remaining,failedPackages,result.optString("code"))
        }
        return Watch(node,watch,free,installed,protocol,observed,operation,slots)
    }

    suspend fun push(node:Node,apk:File,pkg:String,replace:String,token:String,progress:(Float)->Unit) {
        val result=sendApk(node,apk,pkg,replace,token,null,null,progress)
        check(result==pkg)
    }

    /** Protocol 3: a separately confirmed reset is transported atomically on the
     * watch side. Older peers never receive a destructive request. */
    internal suspend fun resetPalette(node:Node,apk:File,expected:OwnedPushSlot,token:String,expectedSha:String,
                                      progress:(Float)->Unit):ReinstallOutcome {
        if(apkDigest(apk)!=expectedSha)return ReinstallOutcome.UNCHANGED
        val result=sendApk(node,apk,expected.packageName,expected.slotId,token,expected.versionCode,expectedSha,progress)
        return runCatching{ReinstallOutcome.valueOf(result)}.getOrDefault(ReinstallOutcome.UNKNOWN)
    }

    private suspend fun sendApk(node:Node,apk:File,pkg:String,replace:String,token:String,resetVersion:Long?,resetSha:String?,
                                progress:(Float)->Unit):String {
        require(apk.isFile && apk.length() in 1..(64L shl 20))
        val client=Wearable.getChannelClient(context)
        val channel=timed(20_000L){ client.openChannel(node.id,if(resetVersion==null)"/wearhyst/apk" else "/wearhyst/palette-reset").await() }
        return coroutineScope {
            val timer=launch(Dispatchers.Default){delay(350000);client.close(channel)}
            try {
                val out=DataOutputStream(timed(20_000L){client.getOutputStream(channel).await()}.buffered())
                out.writeUTF(pkg);out.writeUTF(replace);out.writeUTF(token)
                if(resetVersion!=null) {
                    out.writeLong(resetVersion)
                    out.writeUTF(requireNotNull(resetSha))
                }
                out.writeInt(apk.length().toInt())
                apk.inputStream().use { input ->
                    val buf=ByteArray(65536)
                    var sent=0
                    while(true) {
                        ensureActive()
                        val n=input.read(buf)
                        if(n<0)break
                        out.write(buf,0,n)
                        sent+=n
                        progress(sent.toFloat()/apk.length())
                    }
                }
                out.flush()
                val result=DataInputStream(timed(20_000L){client.getInputStream(channel).await()}).readUTF()
                out.write(1);out.flush()
                result
            } finally {timer.cancel();client.close(channel)}
        }
    }

}

internal fun shouldStageBundled(cached:Long?,bundled:Long?):Boolean =
    cached == null || (bundled != null && bundled > cached)

class Library(private val ctx:Context) {
    private val key by lazy {ctx.resources.openRawResource(R.raw.catalogue_key).use{it.readBytes()}}
    private val local=File(ctx.noBackupFilesDir,"catalogue.whc")

    private fun mapHttpFailure(stage: String, c: HttpURLConnection, code: Int): CatalogueException {
        val message = runCatching { c.responseMessage }.getOrNull().orEmpty().trim()
        val rateLimited = code == 429 || (code == 403 && c.getHeaderField("X-RateLimit-Remaining") == "0")
        return if (rateLimited) {
            CatalogueException(CatalogueFailure.RATE_LIMIT, "$stage HTTP $code (rate limit)")
        } else {
            val detail = if (message.isNotEmpty()) "$stage HTTP $code $message" else "$stage HTTP $code"
            CatalogueException(CatalogueFailure.HTTP_ERROR, detail)
        }
    }

    private fun mapIoFailure(stage: String, e: IOException): CatalogueException = when {
        e is CatalogueException -> e
        e is SocketTimeoutException -> CatalogueException(
            CatalogueFailure.TIMEOUT,
            "$stage: ${formatErrorDetail(e) ?: "timed out"}",
            e,
        )
        isStorageFull(e) -> CatalogueException(
            CatalogueFailure.STORAGE,
            "$stage: ${formatErrorDetail(e) ?: "no space left"}",
            e,
        )
        else -> CatalogueException(
            CatalogueFailure.NETWORK,
            "$stage: ${formatErrorDetail(e) ?: e.javaClass.simpleName}",
            e,
        )
    }

    private fun copy(input:InputStream,dest:File,size:Long,progress:(Float)->Unit) {
        if (size !in 1..201326592) {
            throw CatalogueException(CatalogueFailure.VERIFICATION, "Invalid catalogue size: $size bytes")
        }
        try {
            dest.outputStream().buffered().use { output ->
                val buf=ByteArray(131072)
                var count=0L
                while(true) {
                    val n = try {
                        input.read(buf)
                    } catch (e: IOException) {
                        throw mapIoFailure("Download", e)
                    }
                    if(n<0)break
                    count+=n
                    if (count > size) {
                        throw CatalogueException(
                            CatalogueFailure.INCOMPLETE_DOWNLOAD,
                            "Download exceeded declared size ($size bytes)",
                        )
                    }
                    try {
                        output.write(buf,0,n)
                    } catch (e: IOException) {
                        val msg = if (isStorageFull(e)) {
                            "Storage full while saving catalogue: ${formatErrorDetail(e) ?: "ENOSPC"}"
                        } else {
                            "Write failed: ${formatErrorDetail(e) ?: e.javaClass.simpleName}"
                        }
                        throw CatalogueException(CatalogueFailure.STORAGE, msg, e)
                    }
                    progress(count.toFloat()/size*.87f)
                }
                if (size != count) {
                    throw CatalogueException(
                        CatalogueFailure.INCOMPLETE_DOWNLOAD,
                        "Incomplete download ($count / $size bytes)",
                    )
                }
            }
        } catch (e: CatalogueException) {
            throw e
        } catch (e: IOException) {
            throw CatalogueException(
                CatalogueFailure.STORAGE,
                "Write failed: ${formatErrorDetail(e) ?: e.javaClass.simpleName}",
                e,
            )
        }
    }
    /** Bundled revision is build-time metadata, not a trust root. The WHC signature
     * and full hashes are verified before replacing a valid cached catalogue. */
    private fun bundledRevision():Long? = runCatching {
        ctx.assets.open("catalogue-revision.txt").bufferedReader().use {
            it.readLine().toLong().also { revision -> require(revision > 0) }
        }
    }.getOrNull()

    @Synchronized fun open(progress: (Float) -> Unit): CollectionFile {
        val cached = if (local.isFile) runCatching { CollectionFile.load(local, key) }.getOrNull() else null
        val bundled = bundledRevision()
        if (cached != null && !shouldStageBundled(cached.revision, bundled)) return cached
        // A bundled WHC is an optional offline bootstrap, not a dependency
        // of the manager or a prerequisite for a new catalogue revision.
        return try {
            val next = if (bundled != null) {
                stage(null, progress)
            } else {
                val first = latest(repo, cached?.revision ?: 0L)
                    ?: throw CatalogueException(
                        CatalogueFailure.NO_RELEASE,
                        "No published catalogue release found in $repo",
                    )
                stage(first, progress)
            }
            cached?.close()
            next
        } catch (e: Exception) {
            if (cached != null) cached else if (bundled != null) {
                // Corrupt optional bootstrap: recover from independently
                // verified current signed release.
                val current = latest(repo, 0L) ?: throw e
                stage(current, progress)
            } else throw e
        }
    }
    private fun connection(url:String, api:Boolean = false):HttpURLConnection {
        require(url.startsWith("https://"))
        return (URL(url).openConnection() as HttpURLConnection).apply{
            setRequestProperty("User-Agent","Wearhyst/1.2")
            if (api) {
                setRequestProperty("Accept","application/vnd.github+json")
                setRequestProperty("X-GitHub-Api-Version","2022-11-28")
            }
            connectTimeout=15000;readTimeout=45000
        }
    }
    fun latest(repo: String, revision: Long): Release? {
        require(Regex("[A-Za-z0-9-]+/[a-zA-Z0-9._-]+").matches(repo))
        val c = connection("https://api.github.com/repos/$repo/releases/latest", api = true)
        try {
            val code = try {
                c.responseCode
            } catch (e: IOException) {
                throw mapIoFailure("GitHub API", e)
            }
            if (code == 404) return null
            if (code != 200) throw mapHttpFailure("GitHub API", c, code)
            val jsonBytes = try {
                c.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) {
                            val byte = input.read()
                            if (byte < 0) break
                            require(out.size() < (2 shl 20)) { "Release metadata too large" }
                            out.write(byte)
                        } else {
                            require(out.size() + count <= (2 shl 20)) { "Release metadata too large" }
                            out.write(buffer, 0, count)
                        }
                    }
                    out.toByteArray()
                }
            } catch (e: IOException) {
                throw mapIoFailure("GitHub API", e)
            }
            val json = JSONObject(jsonBytes.decodeToString(throwOnInvalidSequence = true))
            val tag = json.getString("tag_name")
            val items = json.getJSONArray("assets")
            require(items.length() <= 1000)
            val selected = selectCatalogueRelease(repo, revision, tag,
                List(items.length()) { i ->
                    val asset = items.getJSONObject(i)
                    CatalogueReleaseAsset(
                        asset.getString("name"), asset.getString("browser_download_url"), asset.getLong("size")
                    )
                }
            )
            if (selected == null && revision == 0L) {
                throw CatalogueException(
                    CatalogueFailure.NO_RELEASE,
                    "Release $tag has no compatible wearhyst-<rev>.whc asset",
                )
            }
            return selected
        } finally {
            c.disconnect()
        }
    }
    @Synchronized fun stage(release:Release?,progress:(Float)->Unit):CollectionFile {
        val temp=File(ctx.noBackupFilesDir,"incoming.whc")
        try {
            if(release==null) {
                try {
                    ctx.assets.openFd("catalogue.whc").use {fd ->
                        fd.createInputStream().use{copy(it,temp,fd.length,progress)}
                    }
                } catch (e: CatalogueException) {
                    throw e
                } catch (e: IOException) {
                    throw CatalogueException(
                        CatalogueFailure.VERIFICATION,
                        "Bundled catalogue missing or unreadable: ${formatErrorDetail(e) ?: e.javaClass.simpleName}",
                        e,
                    )
                }
            } else {
                // Revalidate the selected transport before I/O, not only at
                // release discovery. The signed WHC remains the trust root.
                require(
                    selectCatalogueRelease(repo, 0L, release.tag, listOf(
                        CatalogueReleaseAsset("wearhyst-${release.rev}.whc", release.url, release.size)
                    )) == release
                )
                val c=connection(release.url)
                try {
                    val code = try {
                        c.responseCode
                    } catch (e: IOException) {
                        throw mapIoFailure("Download", e)
                    }
                    if (code != 200) throw mapHttpFailure("Download", c, code)
                    val stream = try {
                        c.inputStream
                    } catch (e: IOException) {
                        throw mapIoFailure("Download", e)
                    }
                    stream.use { copy(it,temp,release.size,progress) }
                } finally {c.disconnect()}
            }
            val previous = if(local.isFile) runCatching { CollectionFile.load(local,key).use { it.revision } }.getOrNull() else null
            try {
                CollectionFile.load(temp,key).use {
                    val expected = release?.rev ?: bundledRevision()
                    if(expected != null && it.revision != expected) {
                        throw CatalogueException(
                            CatalogueFailure.VERIFICATION,
                            "Revision mismatch: signed ${it.revision}, expected $expected",
                        )
                    }
                    if(previous != null && it.revision < previous) {
                        throw CatalogueException(
                            CatalogueFailure.DOWNGRADE_REFUSED,
                            "Revision ${it.revision} < local revision $previous",
                        )
                    }
                    it.verifyAll()
                    it.faces.forEach {f->it.catalog.loadPreview(f.id,it)}
                }
            } catch (e: CatalogueException) {
                throw e
            } catch (e: Exception) {
                throw CatalogueException(
                    CatalogueFailure.VERIFICATION,
                    "Verification failed: ${formatErrorDetail(e) ?: e.javaClass.simpleName}",
                    e,
                )
            }
            progress(.98f)
            try {
                java.nio.file.Files.move(temp.toPath(),local.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } catch (e: IOException) {
                throw CatalogueException(
                    CatalogueFailure.STORAGE,
                    "Could not save catalogue: ${formatErrorDetail(e) ?: e.javaClass.simpleName}",
                    e,
                )
            }
            return try {
                CollectionFile.load(local,key)
            } catch (e: Exception) {
                throw CatalogueException(
                    CatalogueFailure.VERIFICATION,
                    "Could not open saved catalogue: ${formatErrorDetail(e) ?: e.javaClass.simpleName}",
                    e,
                )
            }
        } finally {temp.delete()}
    }
}
