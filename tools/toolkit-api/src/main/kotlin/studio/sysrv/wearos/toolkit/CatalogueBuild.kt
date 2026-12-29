// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearos.toolkit

import studio.sysrv.wearos.catalogue.CatalogueEntry
import studio.sysrv.wearos.catalogue.CatalogueTransport
import studio.sysrv.wearos.catalogue.VerificationStatus
import studio.sysrv.wearos.catalogue.VerifiedCatalogue
import studio.sysrv.fastwwf.pack.SigningIdentity
import java.io.File

/** Safe default catalogue view: show unavailable faces as disabled with their reason. */
fun CatalogueEntry.candidates(): List<Candidate> = compatibility.map {
    Candidate(it.wffVersion, when (it.status) {
        VerificationStatus.VERIFIED_EXACT -> Fidelity.EXACT
        VerificationStatus.VERIFIED_DEGRADED -> Fidelity.DEGRADED
        VerificationStatus.UNSUPPORTED -> Fidelity.UNSUPPORTED
        VerificationStatus.UNVERIFIED -> Fidelity.UNPROVEN
    }, listOf(it.reason), it.xmlSha256)
}

fun CatalogueEntry.bestProfile(watch: WatchProfile): Candidate? =
    ProfileSelector.select(watch, candidates())

/** Convenience pipeline from a pinned-index catalogue. No automatic installation. */
fun FaceBuilder.buildFromCatalogue(
    catalogue: VerifiedCatalogue,
    id: String,
    transport: CatalogueTransport,
    watch: WatchProfile,
    identity: SigningIdentity,
    output: File,
    policy: BuildPolicy = BuildPolicy(),
    progress: BuildProgress = BuildProgress { _, _, _ -> },
    cancellation: Cancellation = Cancellation { false },
): BuiltFace {
    checkCancellation(cancellation)
    val entry = catalogue.find(id) ?: throw IllegalArgumentException("Unknown face ID")
    val candidates = entry.candidates()
    require(ProfileSelector.select(watch, candidates, policy.acceptDegradedProfile, policy.forceWff) != null) {
        "Face unavailable for target watch"
    }
    progress.update(BuildPhase.LOAD, 0, 1)
    val raw = catalogue.loadRawFace(id, transport)
    progress.update(BuildPhase.LOAD, 1, 1)
    checkCancellation(cancellation)
    require(candidates.filter{it.fidelity in setOf(Fidelity.EXACT,Fidelity.DEGRADED)}.all{it.expectedXmlSha256!=null}) {"Signed compatible profile has no XML digest"}
    return build(raw, watch, candidates, identity, output, policy, progress, cancellation,
        faceId=id,catalogueIndexSha256=catalogue.indexSha256)
}
