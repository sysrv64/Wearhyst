// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearos.catalogue

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

private fun hash(data: ByteArray)=MessageDigest.getInstance("SHA-256").digest(data).joinToString(""){"%02x".format(it.toInt() and 255)}
private inline fun rejects(label:String, block:()->Unit) {
    try { block() } catch (e:CatalogueException) { println("PASS reject $label: ${e.message}");return }
    error("Accepted malformed input: $label")
}
private class TrackingInput(bytes:ByteArray): ByteArrayInputStream(bytes) {
    var closed=false
    override fun close(){closed=true;super.close()}
}
fun main(args:Array<String>){
    val published=File(args[0])
    val source=File(args[1])
    val fixtureDir=if(args.size>=3) File(args[2]) else null
    val indexBytes=published.resolve("index.json").readBytes()
    val pin=hash(indexBytes)
    val track=TrackingInput(indexBytes)
    val catalogue=VerifiedCatalogue.open(track,pin)
    check(track.closed&&catalogue.entries.size==21)
    val transport=CatalogueTransport{rel->published.resolve(rel).inputStream()}
    val sourceByPackage=source.listFiles()!!.filter{File(it,"AndroidManifest.xml").isFile}
        .associateBy{Regex("package=\"([^\"]+)\"").find(File(it,"AndroidManifest.xml").readText())!!.groupValues[1]}
    var totalEntries=0
    for(e in catalogue.entries){
        val preview=catalogue.loadPreview(e.id,transport)
        check(hash(preview)==e.preview.sha256)
        val raw=catalogue.loadRawFace(e.id,transport)
        val dir=sourceByPackage[e.packageId]?:error("Unknown package")
        check(raw.androidManifest.contentEquals(File(dir,"AndroidManifest.xml").readBytes()))
        check(raw.manifestSha256==e.manifestSha256)
        check(raw.resources.size+1==e.bundle.entryCount)
        check(raw.resources.sumOf{it.bytes.size.toLong()}+raw.androidManifest.size==e.bundle.uncompressedBytes)
        for(r in raw.resources){
            check(hash(r.bytes)==r.sha256)
            val sourcePath=if(r.path==FASTWWF_PROFILE_ASSET) "compatibility/fastwwf-profile.tsv" else r.path
            check(r.bytes.contentEquals(File(dir,sourcePath).readBytes())) {"Changed ${e.id}: ${r.path}"}
        }
        totalEntries+=raw.resources.size+1
        check(!e.availability(e.declaredWff,100).available) // absent report never implies support
        println("PASS ${e.id}: ${raw.resources.size} resources, ${e.bundle.uncompressedBytes} inflated bytes")
    }
    println("PASS all ${catalogue.entries.size} real faces, $totalEntries exact raw entries")
    rejects("wrong index hash") { VerifiedCatalogue.open(ByteArrayInputStream(indexBytes),"0".repeat(64)) }
    val badTrack=TrackingInput(indexBytes)
    rejects("tight index limit") { VerifiedCatalogue.open(badTrack,pin,CatalogueLimits(maxIndexBytes=50)) }
    check(badTrack.closed)
    val first=catalogue.entries.first()
    var requested=0
    rejects("unknown face cannot open transport") { catalogue.loadRawFace("missing",CatalogueTransport{requested++; error("must not open")}) }
    rejects("unverified availability gates retrieval") { catalogue.loadRawFaceForTarget(first.id,4,36,CatalogueTransport{requested++;error("must not open")}) }
    check(requested==0)
    val bundle=published.resolve(first.bundle.relativePath).readBytes()
    val truncated=TrackingInput(bundle.copyOf(bundle.size-1))
    rejects("truncated ZIP download") { catalogue.loadRawFace(first.id,CatalogueTransport{truncated}) }
    check(truncated.closed)
    rejects("extra ZIP bytes") { catalogue.loadRawFace(first.id,CatalogueTransport{ByteArrayInputStream(bundle+byteArrayOf(0))}) }
    rejects("wrong ZIP hash") { catalogue.loadRawFace(first.id,CatalogueTransport{ByteArrayInputStream(bundle.clone().also{it[50]=(it[50].toInt() xor 1).toByte()})}) }
    if(fixtureDir!=null) {
        for(f in fixtureDir.listFiles()!!.filter{it.isDirectory}.sortedBy{it.name}){
            val b=File(f,"index.json").readBytes()
            if(f.name.startsWith("index-")) rejects(f.name){VerifiedCatalogue.open(ByteArrayInputStream(b),hash(b))}
            else if(f.name=="compatibility") {
                val c=VerifiedCatalogue.open(ByteArrayInputStream(b),hash(b))
                val q=c.entries.single()
                check(q.availability(4,36).available)
                check(!q.availability(4,35).available)
                check(!q.availability(3,37).available)
                check(!q.availability(2,37).available)
                check(!q.availability(5,37).available)
                check(c.availableEntries(4,36).size==1)
                check(q.compatibility.first{it.wffVersion==4}.xmlSha256!=null)
                val loaded=c.loadRawFaceForTarget(q.id,4,36,transport)
                check(loaded.resources.isNotEmpty())
                println("PASS strict exact-only availability")
            } else if(f.name=="profile-valid"){
                val c=VerifiedCatalogue.open(ByteArrayInputStream(b),hash(b))
                val e=c.entries.single()
                val raw=c.loadRawFace(e.id,CatalogueTransport{rel->File(f,rel).inputStream()})
                check(raw.resources.single{it.path==FASTWWF_PROFILE_ASSET}.bytes.isNotEmpty())
                println("PASS source-bound internal profile transport")
            } else {
                val c=VerifiedCatalogue.open(ByteArrayInputStream(b),hash(b))
                val e=c.entries.single()
                val t=CatalogueTransport{rel->File(f,rel).inputStream()}
                rejects(f.name){if(f.name.startsWith("preview-")) c.loadPreview(e.id,t) else c.loadRawFace(e.id,t)}
            }
        }
    }
    println("Catalogue smoke tests passed.")
}
