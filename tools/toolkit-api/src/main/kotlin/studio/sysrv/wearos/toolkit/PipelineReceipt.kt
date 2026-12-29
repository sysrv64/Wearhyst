// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearos.toolkit

import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import studio.sysrv.fastwwf.pack.RawFace

/** Actual stage identities; no keys, raw customization options, or user data. SHA-256
 * binds bytes, not platform rendering or device behavior. */
data class ResourceIdentity(val path:String, val bytes:Long, val sha256:String)
data class ResourceStage(val manifestSha256:String, val resources:List<ResourceIdentity>, val byteCount:Long, val inventorySha256:String) {
    companion object {
        fun capture(raw:RawFace):ResourceStage {
            require(raw.resources.map{it.path}.distinct().size==raw.resources.size)
            val rows=raw.resources.map{ResourceIdentity(it.path,it.bytes.size.toLong(),sha256(it.bytes))}.sortedBy{it.path}
            require(rows.all{it.path.none { ch -> ch.isISOControl() }})
            val manifest=sha256(raw.androidManifest)
            val total=rows.sumOf{it.bytes}+raw.androidManifest.size
            val inventory=buildString{
                append("manifest\t").append(raw.androidManifest.size).append('\t').append(manifest).append('\n')
                rows.forEach{append(it.path).append('\t').append(it.bytes).append('\t').append(it.sha256).append('\n')}
            }
            return ResourceStage(manifest,java.util.Collections.unmodifiableList(rows),total,sha256(inventory.toByteArray(Charsets.UTF_8)))
        }
    }
}
data class ApkStage(val sha256:String,val bytes:Long,val entries:List<ResourceIdentity>,val packageName:String,val versionCode:Int) {
    /** Recheck a receipt against exact bounded artifact bytes before external use. */
    fun matches(apk:File):Boolean = runCatching {
        apk.length()==bytes && hashFile(apk)==sha256 && archiveEntries(apk)==entries
    }.getOrDefault(false)
}
data class PipelineReceipt(
    val schema:Int=1, val faceId:String?, val catalogueIndexSha256:String?, val source:ResourceStage,
    val selectedWff:Int, val fidelity:Fidelity, val expectedLoweredXmlSha256:String?,
    val loweredXmlSha256:String, val optimized:ResourceStage,
    val optimizedImages:Int, val packedInput:ResourceStage, val customizedXmlSha256:String,
    val deployment:Deployment, val apk:ApkStage
) {
    /** A receipt from unpinned raw input never implies signed profile evidence. */
    val signedProfileBound get() = catalogueIndexSha256!=null && expectedLoweredXmlSha256==loweredXmlSha256

    /** Canonical transport to Verity; only authenticated catalogue builds eligible. */
    fun toWire():String {
        require(signedProfileBound && faceId!=null)
        val receipt=this
        return buildString {
            append("WEARBUILD1\nface\t${receipt.faceId}\nindexSha256\t${receipt.catalogueIndexSha256}\n")
            append("wff\t${receipt.selectedWff}\nfidelity\t${receipt.fidelity}\n")
            append("expectedLoweredXmlSha256\t${receipt.expectedLoweredXmlSha256}\nloweredXmlSha256\t${receipt.loweredXmlSha256}\n")
            append("customizedXmlSha256\t${receipt.customizedXmlSha256}\noptimizedImages\t${receipt.optimizedImages}\n")
            append("route\t${receipt.deployment}\napkSha256\t${receipt.apk.sha256}\napkBytes\t${receipt.apk.bytes}\npackage\t${receipt.apk.packageName}\nversionCode\t${receipt.apk.versionCode}\n")
            listOf("source" to receipt.source,"optimized" to receipt.optimized,"packedInput" to receipt.packedInput).forEach{(name,stage)->
                append("stage\t$name\t${stage.manifestSha256}\t${stage.byteCount}\t${stage.inventorySha256}\n")
                stage.resources.forEach{append("resource\t$name\t${it.path}\t${it.bytes}\t${it.sha256}\n")}
            }
            receipt.apk.entries.forEach{append("apkEntry\t${it.path}\t${it.bytes}\t${it.sha256}\n")}
        }
    }
}
internal fun hashFile(file:File):String {
    val digest=MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val b=ByteArray(65536)
        while(true){val n=input.read(b);if(n<0)break;digest.update(b,0,n)}
    }
    return digest.digest().joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
}
internal fun archiveEntries(file:File):List<ResourceIdentity> = ZipFile(file).use { zip ->
    require(file.length() in 1..128L*1024*1024 && zip.size() in 1..4098)
    var total=0L
    val rows=zip.entries().asSequence().map { e ->
        require(!e.isDirectory && e.size in 0..64L*1024*1024)
        total+=e.size
        require(total<=128L*1024*1024)
        val digest=MessageDigest.getInstance("SHA-256")
        var read=0L
        zip.getInputStream(e).use { input ->
            val b=ByteArray(65536)
            while(true){val n=input.read(b);if(n<0)break;read+=n;require(read<=e.size);digest.update(b,0,n)}
        }
        require(read==e.size)
        ResourceIdentity(e.name,read,digest.digest().joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')})
    }.toList().sortedBy{it.path}
    require(rows.map{it.path}.distinct().size==rows.size)
    java.util.Collections.unmodifiableList(rows)
}
