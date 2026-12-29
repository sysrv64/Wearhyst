package studio.sysrv.wearos.toolkit
import studio.sysrv.fastwwf.pack.*
import studio.sysrv.wearos.catalogue.*
import java.io.File
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
fun main(args:Array<String>) {
    val published = File(args[0]); val id=args[1]; val version=args[2].toInt()
    val digest = File(published,"index.sha256").readText().substringBefore(" ")
    val catalog=VerifiedCatalogue.open(File(published,"index.json").inputStream(),digest)
    val transport=CatalogueTransport { File(published,it).inputStream() }
    check(catalog.find(id)!=null)
    val preview=catalog.loadPreview(id,transport)
    check(preview.isNotEmpty())
    check(catalog.entries.none { it.bestProfile(WatchProfile(34)) != null })
    check(catalog.find(id)!!.bestProfile(WatchProfile(version+32))?.wff == version)
    val ks=KeyStore.getInstance("PKCS12")
    File(args[3]).inputStream().use{ks.load(it,"android".toCharArray())}
    val identity=SigningIdentity(ks.getKey("androiddebugkey","android".toCharArray()) as PrivateKey,
        ks.getCertificateChain("androiddebugkey").map{it as X509Certificate})
    // In the publisher's final release, actual validated candidates come from its pinned index.
    val result=FaceBuilder().buildFromCatalogue(catalog,id,transport,WatchProfile(version+32),
        identity,File(args[4]),progress=BuildProgress{phase,done,total ->
            if (done==total) println("$phase $done/$total")
        })
    println("Toolkit full pipeline: $result")
}
