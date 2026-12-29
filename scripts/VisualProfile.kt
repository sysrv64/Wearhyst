// SPDX-License-Identifier: Apache-2.0
import studio.sysrv.fastwwf.*
import studio.sysrv.wearos.toolkit.ManifestProfiles
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

private fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(it.toInt() and 255) }

/** Reproduce a single signed profile, not a re-label of native XML. */
fun main(args:Array<String>) {
    require(args.size==6) {"source-dir, target-wff, signed-status, signed-source-sha256, signed-output-sha256, output-dir"}
    val source=Path.of(args[0]); val wff=args[1].toInt()
    val status=args[2]; val expectedSource=args[3]; val expectedOutput=args[4]
    require(wff in 2..5 && status in setOf("verified_exact","verified_degraded"))
    val raw=Files.readAllBytes(source.resolve("res/raw/watchface.xml"))
    require(digest(raw)==expectedSource) {"Source XML does not match signed index"}
    val profilePath=source.resolve("assets/fastwwf-profile.tsv")
    val profile=if(wff<4 && Files.isRegularFile(profilePath)) DataProfile.parse(Files.readAllBytes(profilePath)) else null
    require(profile==null || profile.sourceSha256==expectedSource) {"Stale compatibility reduction rules"}
    val lowered=Compiler.lower(raw,WffVersion.fromNumber(wff),LoweringOptions(
        allowLossy=status=="verified_degraded",profile=profile))
    val xml=requireNotNull(lowered.xml)
    require(lowered.success && lowered.exact==(status=="verified_exact")) {"Signed fidelity differs from FastWWF reproduction"}
    require(digest(xml)==expectedOutput) {"Lowered XML differs from signed compatibility digest"}
    val manifest=ManifestProfiles.adapt(Files.readAllBytes(source.resolve("AndroidManifest.xml")),wff)
    val out=Path.of(args[5]); Files.createDirectory(out)
    Files.write(out.resolve("watchface.xml"),xml,StandardOpenOption.CREATE_NEW)
    Files.write(out.resolve("AndroidManifest.xml"),manifest,StandardOpenOption.CREATE_NEW)
    println("WFF $wff $status $expectedSource $expectedOutput")
}
