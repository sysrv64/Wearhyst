// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearos.toolkit

import java.security.MessageDigest

/**
 * Optimizing one asset is optional, lowering the declaration is mandatory.
 * A phone app can schedule this synchronous work off its main thread and present real progress.
 */
data class BuildPolicy(
    val acceptDegradedProfile: Boolean = false,
    val optimizeImages: Boolean = true,
    val maxResourceBytes: Long = 64L * 1024 * 1024,
    val forceWff: Int? = null,
) {
    init {
        require(maxResourceBytes in (1024L * 1024)..(64L * 1024 * 1024))
        require(forceWff == null || forceWff in 2..5)
    }
}

enum class BuildPhase { LOAD, LOWER, OPTIMIZE, LINK_AND_SIGN, COMPLETE }
fun interface BuildProgress { fun update(phase: BuildPhase, done: Int, total: Int) }
fun interface Cancellation { fun cancelled(): Boolean }

internal fun checkCancellation(c: Cancellation) {
    if (c.cancelled() || Thread.currentThread().isInterrupted)
        throw java.util.concurrent.CancellationException("Watch face build cancelled")
}

internal fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
