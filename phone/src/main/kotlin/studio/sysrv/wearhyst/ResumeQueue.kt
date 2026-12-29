// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

/** A transport acknowledgement is different from an attempted transfer. Only
 * exact ADB APK bytes can establish success after an acknowledgement was lost. */
internal enum class ResumeDecision { SEND, CONFIRMED, MANUAL }
internal fun resumeDecision(dispatched:Boolean, wireless:Boolean, expected:String?, installed:String?,before:String?=null):ResumeDecision =
    when {
        !dispatched -> ResumeDecision.SEND
        wireless && expected!=null && expected==installed -> ResumeDecision.CONFIRMED
        wireless && installed==before -> ResumeDecision.SEND // same baseline; ordinary same-package update only
        else -> ResumeDecision.MANUAL // Push inventory/version cannot attest customized bytes
    }

internal data class ResumeScope(
    val generation: Long,
    val watchId: String,
    val wireless: Boolean,
    val revision: Long,
    val mode: BuildMode = BuildMode(),
)

/** Acknowledged prefix is never included in the next transfer selection. */
internal fun remainingResumeIds(ids:List<String>,confirmed:Int):Set<String> {
    require(confirmed in 0..ids.size && ids.distinct().size==ids.size)
    return ids.drop(confirmed).toSet()
}

internal fun resumeFileMatches(size:Long,expectedDigest:String,actualDigest:String):Boolean =
    size in 1..(64L shl 20) && expectedDigest.matches(Regex("[a-f0-9]{64}")) &&
        expectedDigest==actualDigest
