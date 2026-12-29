// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearos.catalogue

import java.io.File
import java.security.MessageDigest

/** Integration verification for an actual source-bound compiler report. */
object VerifiedReportSmoke {
@JvmStatic fun main(args:Array<String>) {
    val publication=File(args[0])
    val index=File(publication,"index.json").readBytes()
    val pin=MessageDigest.getInstance("SHA-256").digest(index).joinToString(""){"%02x".format(it.toInt() and 255)}
    val transport=CatalogueTransport{File(publication,it).inputStream()}
    val catalogue=VerifiedCatalogue.open(transport,pin)
    check(catalogue.entries.all{it.compatibility.size==4})
    for(target in 2..5){
        val api=target+32
        val available=catalogue.availableEntries(target,api)
        val expected=catalogue.entries.count{e->e.compatibility.any{it.wffVersion==target&&it.status==VerificationStatus.VERIFIED_EXACT}}
        check(available.size==expected)
        for(e in catalogue.entries){
            val status=e.compatibility.single{it.wffVersion==target}
            check(e.availability(target,api).available==(status.status==VerificationStatus.VERIFIED_EXACT))
            check(!e.availability(target,api-1).available)
            if(status.status==VerificationStatus.VERIFIED_EXACT)check(status.xmlSha256!=null)
        }
        println("WFF $target / API $api: ${available.size}/${catalogue.entries.size} exact available")
    }
    // Every native exact entry is loadable through the availability gate.
    for(e in catalogue.availableEntries(4,36)){
        check(catalogue.loadRawFaceForTarget(e.id,4,36,transport).resources.isNotEmpty())
    }
    println("Verified report availability and exact-only gated raw loads passed.")
}

}
