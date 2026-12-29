// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import studio.sysrv.awa.Design

/** Package identity is not a local history entry. Only the two Wearhyst namespaces
 * and exact signed-catalogue standalone IDs are eligible for ADB management. */
internal object InstalledInventory {
    private val managed=Regex("studio[.]sysrv[.]wearhyst[.](?:local|watchfacepush)[.][a-zA-Z0-9_]+")
    fun valid(name:String)=validAndroidPackage(name)
    fun owns(name:String,standalone:Set<String>)=valid(name) && (managed.matches(name)||name in standalone)
    fun parse(output:String,standalone:Set<String>):List<String> = output.lineSequence()
        .map(String::trim).filter{it.startsWith("package:")}.map{it.removePrefix("package:")}
        .filter{owns(it,standalone)}.distinct().sorted().toList()
    fun eligibleRemoval(confirmed:Set<String>,current:Set<String>):List<String> =
        confirmed.intersect(current).sorted()
    fun nameCandidates(design:Design):Set<String> =
        setOf(design.pkg,design.pkg.replace(".watchfacepush.",".local."),design.entry.packageId)
}
internal fun Watch.contains(design:Design)=InstalledInventory.nameCandidates(design)
    .any{it in installed || it in observed}
internal fun Watch.visibleInstalled()=(installed+observed).distinct().sorted()
data class RemovalOutcome(val ok:Boolean,val requested:Int,val remaining:Int,val failedPackages:List<String>,val code:String)
