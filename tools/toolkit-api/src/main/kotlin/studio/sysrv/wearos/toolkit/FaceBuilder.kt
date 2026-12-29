// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearos.toolkit

import studio.sysrv.fastwwf.Compiler
import studio.sysrv.fastwwf.Diagnostic
import studio.sysrv.fastwwf.DataProfile
import studio.sysrv.fastwwf.LoweringOptions
import studio.sysrv.fastwwf.WffVersion
import studio.sysrv.fastwwf.pack.PhoneCompiler
import studio.sysrv.fastwwf.pack.RawFace
import studio.sysrv.fastwwf.pack.ResourceBlob
import studio.sysrv.fastwwf.pack.SigningIdentity
import studio.sysrv.wearopt.ResourceEncoding
import studio.sysrv.wearopt.Tuck
import studio.sysrv.wearopt.TuckOptions
import studio.sysrv.wearopt.TuckResult
import java.io.File

fun interface ImageOptimizer {
    fun exactPng(input: ByteArray, options: TuckOptions): TuckResult
}

data class BuiltFace(
    val output: File,
    val selectedWff: Int,
    val originalResourceBytes: Long,
    val finalResourceBytes: Long,
    val optimizedImages: Int,
    val diagnostics: List<Diagnostic>,
    val deployment: Deployment,
    val receipt: PipelineReceipt,
)

/**
 * Shared host/phone orchestration. Obtain [RawFace] and candidates from an authenticated
 * catalogue index. Call off the main thread. Native linking and signing are delegated
 * to [PhoneCompiler]; no SDK, subprocess or signing key file is assumed on the phone.
 *
 * A preview is the catalogue's approved default rendering. If a profile cannot preserve
 * it, strict mode refuses compilation. This class never selects a watch or deploys APKs.
 */
class FaceBuilder(
    private val phoneCompiler: PhoneCompiler = PhoneCompiler(),
    private val preparePackage: (RawFace) -> RawFace = { it },
    private val imageOptimizer: ImageOptimizer = ImageOptimizer { bytes, options ->
        Tuck.optimizePng(bytes, options)
    },
    private val verifyLinked: (ApkStage) -> Unit = {},
) {
    fun build(
        raw: RawFace,
        watch: WatchProfile,
        verifiedCandidates: Collection<Candidate>,
        identity: SigningIdentity,
        output: File,
        policy: BuildPolicy = BuildPolicy(),
        progress: BuildProgress = BuildProgress { _, _, _ -> },
        cancellation: Cancellation = Cancellation { false },
        faceId:String?=null, catalogueIndexSha256:String?=null,
    ): BuiltFace {
        checkCancellation(cancellation)
        val selected = ProfileSelector.select(
            watch, verifiedCandidates, policy.acceptDegradedProfile, policy.forceWff
        ) ?: throw IllegalArgumentException("No verified compatible WFF profile for this watch")
        val sourceStage=ResourceStage.capture(raw)
        val declaredBytes = raw.resources.sumOf { it.bytes.size.toLong() } + raw.androidManifest.size
        require(declaredBytes <= policy.maxResourceBytes) { "Face resource budget exceeded" }
        require(raw.resources.map { it.path }.distinct().size == raw.resources.size) { "Duplicate resource" }
        require(raw.resources.any { it.path == "assets/licenses/GPL-3.0.txt" }) {
            "Face is missing its GPL terms"
        }
        val xml = raw.resources.singleOrNull { it.path == "res/raw/watchface.xml" }
            ?: throw IllegalArgumentException("Missing unique native watch face definition")
        progress.update(BuildPhase.LOWER, 0, 1)
        raw.manifestSha256?.let { require(sha256(raw.androidManifest) == it.lowercase()) }
        raw.resources.forEach { resource ->
            resource.sha256?.let { require(sha256(resource.bytes) == it.lowercase()) {
                "Resource changed after verification: ${resource.path}"
            } }
        }
        // Source-specific mathematical reductions are GPL face data; the generic
        // Apache compiler accepts a bounded, source-fingerprint-bound rule payload.
        val profileBlob = raw.resources.singleOrNull { it.path == "assets/fastwwf-profile.tsv" }
        val profile = if (selected.wff < 4 && profileBlob != null) DataProfile.parse(profileBlob.bytes) else null
        if (profile != null) require(profile.sourceSha256 == sha256(xml.bytes)) { "Stale compatibility data" }
        val lowering = Compiler.lower(xml.bytes, WffVersion.fromNumber(selected.wff),
            LoweringOptions(allowLossy = policy.acceptDegradedProfile && selected.fidelity == Fidelity.DEGRADED,
                profile = profile))
        val lowered = lowering.xml
        require(lowering.success && lowered != null) {
            "WFF compilation refused: " + lowering.diagnostics.joinToString("; ") { it.code + ": " + it.message }
        }
        require(selected.fidelity != Fidelity.EXACT || lowering.exact) {
            "Compiler could not reproduce the advertised exact profile"
        }
        val lowerHash=sha256(lowered)
        require(selected.expectedXmlSha256==null || selected.expectedXmlSha256==lowerHash) {
            "Lowered XML differs from signed WFF ${selected.wff} profile"
        }
        val manifest = ManifestProfiles.adapt(raw.androidManifest, selected.wff)
        val transformed = ArrayList<ResourceBlob>(raw.resources.size)
        var optimized = 0
        var total = manifest.size.toLong()
        progress.update(BuildPhase.LOWER, 1, 1)
        val packageResources = raw.resources.filterNot {
            it.path == "assets/fastwwf-profile.tsv"
        }
        val count = packageResources.size
        packageResources.forEachIndexed { i, blob ->
            checkCancellation(cancellation)
            val next = when {
                blob.path == "res/raw/watchface.xml" -> lowered
                policy.optimizeImages && blob.path.startsWith("res/drawable") && blob.path.endsWith(".png") -> {
                    // PNG is the universally safe resource encoding across the supported profiles.
                    // Keep filename and drawable identity; no lossy or hidden-RGB conversion.
                    val runtime = Runtime.getRuntime()
                    val free = (runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())).coerceAtLeast(0)
                    val workingBudget = minOf(64L * 1024 * 1024, free / 3)
                    if (workingBudget < 1024L * 1024) blob.bytes else {
                        val result = imageOptimizer.exactPng(blob.bytes, TuckOptions(
                            allowWebp = false, deep = false, maxWorkingBytes = workingBudget,
                            isCancelled = { cancellation.cancelled() }))
                        require(result.encoding == ResourceEncoding.PNG)
                        if (result.bytes.size < blob.bytes.size && result.changed) {
                            optimized++
                            result.bytes
                        } else blob.bytes
                    }
                }
                else -> blob.bytes
            }
            total += next.size
            require(total <= policy.maxResourceBytes) { "Compiled resource budget exceeded" }
            transformed.add(ResourceBlob(blob.path, next, sha256(next)))
            progress.update(BuildPhase.OPTIMIZE, i + 1, count)
        }
        checkCancellation(cancellation)
        progress.update(BuildPhase.LINK_AND_SIGN, 0, 1)
        val optimizedRaw=RawFace(manifest, transformed, sha256(manifest))
        val optimizedStage=ResourceStage.capture(optimizedRaw)
        val packedRaw=preparePackage(optimizedRaw)
        val packedStage=ResourceStage.capture(packedRaw)
        val customizedHash=sha256(packedRaw.resources.single{it.path=="res/raw/watchface.xml"}.bytes)
        checkCancellation(cancellation)
        val result=phoneCompiler.compile(packedRaw, identity, output)
        var completed=false
        val apk=try{
            checkCancellation(cancellation)
            require(result.wffVersion==selected.wff) {"Linked APK WFF mismatch"}
            val stage=ApkStage(result.sha256,result.apk.length(),archiveEntries(result.apk),result.packageName,result.versionCode)
            require(stage.entries.single{it.path=="res/raw/watchface.xml"}.sha256==customizedHash)
            require(hashFile(result.apk)==stage.sha256)
            verifyLinked(stage)
            checkCancellation(cancellation)
            completed=true
            stage
        }finally{if(!completed)result.apk.delete()}
        val receipt=PipelineReceipt(faceId=faceId,catalogueIndexSha256=catalogueIndexSha256,source=sourceStage,
            selectedWff=selected.wff,fidelity=selected.fidelity,expectedLoweredXmlSha256=selected.expectedXmlSha256,
            loweredXmlSha256=lowerHash,optimized=optimizedStage,optimizedImages=optimized,packedInput=packedStage,
            customizedXmlSha256=customizedHash,deployment=watch.deployment,apk=apk)
        progress.update(BuildPhase.LINK_AND_SIGN, 1, 1)
        progress.update(BuildPhase.COMPLETE, 1, 1)
        return BuiltFace(output, selected.wff, declaredBytes, total, optimized,
            lowering.diagnostics, watch.deployment, receipt)
    }
}
