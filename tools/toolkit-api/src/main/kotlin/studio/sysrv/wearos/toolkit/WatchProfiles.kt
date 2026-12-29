// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearos.toolkit

/**
 * A capability reported by the actual selected watch, not the phone OS.
 * The app must obtain the watch SDK through its trusted connected-device/companion transport.
 * Runtime availability, package installation and Push permission are independent capabilities.
 */
data class WatchProfile(
    val sdk: Int,
    val reportedMaxWff: Int? = null,
    val pushApiAvailable: Boolean = false,
    val runtimeCapabilities: Set<String> = emptySet(),
) {
    init {
        require(sdk >= 1)
        require(reportedMaxWff == null || reportedMaxWff in 1..5)
        require(runtimeCapabilities.size <= 16 && runtimeCapabilities.all { it.matches(Regex("[a-z0-9-]{1,64}")) })
    }

    val maxWff: Int
        get() = minOf(
            when {
                sdk >= 37 -> 5
                sdk == 36 -> 4
                sdk == 35 -> 3
                sdk == 34 -> 2
                else -> 0
            },
            reportedMaxWff ?: 5
        )

    val deployment: Deployment
        get() = if (sdk >= 36 && pushApiAvailable) Deployment.WATCH_FACE_PUSH
        else Deployment.USER_AUTHORIZED_INSTALL
}

enum class Deployment { WATCH_FACE_PUSH, USER_AUTHORIZED_INSTALL }

/** Select only profiles whose actual compilation and validation evidence is known. */
enum class Fidelity { EXACT, DEGRADED, UNPROVEN, UNSUPPORTED }

data class Candidate(val wff: Int, val fidelity: Fidelity, val notes: List<String> = emptyList(), val expectedXmlSha256:String? = null) {
    init { require(wff in 2..5); require(expectedXmlSha256==null || expectedXmlSha256.matches(Regex("[0-9a-f]{64}"))) }
}

object ProfileSelector {
    fun select(
        watch: WatchProfile,
        candidates: Collection<Candidate>,
        allowDegraded: Boolean = false,
        requestedWff: Int? = null
    ): Candidate? {
        require(requestedWff == null || requestedWff in 2..5)
        require(candidates.map { it.wff }.distinct().size == candidates.size)
        val max = watch.maxWff
        return candidates.filter {
            it.wff <= max && (requestedWff == null || it.wff == requestedWff) &&
                (it.fidelity == Fidelity.EXACT || (allowDegraded && it.fidelity == Fidelity.DEGRADED))
        }.sortedWith(compareByDescending<Candidate> { it.fidelity == Fidelity.EXACT }
            .thenByDescending { it.wff }).firstOrNull()
    }
}
