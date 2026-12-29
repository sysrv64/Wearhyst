# Integrated Wearhyst toolchain (Verity 0.4)

All stages exchange concrete resource identities, not just nominal version labels.

1. Authenticate the WHC inventory and pinned catalogue index. Select the explicit
   compatible WFF 2–5 profile (API 34–37). A signed unavailable profile remains
   unavailable, and an explicitly accepted degraded profile is never called exact.
2. FastWWF lowers the actual source XML using its source-bound rules. Awa checks
   the resulting SHA-256 against the signed compatibility row before any package
   preparation. Compiler serialization is deterministic; a differing byte digest
   is refused, not silently re-certified. A compiler update requires fresh profile
   verification and a newly signed catalogue.
3. Tuck optimizes PNG on the phone only with the same resource name/extension.
   An already signed resources.arsc cannot be changed by renaming files at install
   time. Host Tuck can choose static **lossless, exact** WebP, but only before
   AAPT2 builds the resource table, verifying full straight RGBA including
   invisible transparent colors and requiring both raw and compressed byte savings.
   No preview/editor asset renaming, metadata loss or source tree mutation.
4. Awa prepares real customized XML, passes the resources to Pack, matches
   immutable binary manifest/table objects from the signed catalogue and signs
   the resource-only APK. It exposes a typed PipelineReceipt and a canonical
   WEARBUILD1 wire format; it contains identities and hashes, not private keys,
   personal settings or device data. The signed source profile and customized
   final XML are separate digests.
5. Verity reopens the exact WHC and APK and independently validates the receipt:
   source inventory, signed profile SHA, actual FastWWF lowering, exact changed
   PNGs, package input, embedded resource paths, signed linker bytes and final
   APK file/entry digests. Official validators and semantic scene checks may run
   immediately on the same verified APK. A receipt is not a cryptographic
   signature of user intent, or proof of OEM rendering.

A new optimized WHC may carry an optional signed TUCK1 proof, binding original
and derived hashes, dimensions via RGBA hash, resource paths and size reductions.
Verity independently verifies signed optimized output byte identity and decoded
RGBA; the publisher verifies the original versus candidate before publication.
Older signed catalogues without the optional TUCK1 proof remain compatible; they must not claim that optional derivation evidence.

## Run the whole pipeline

Use pinned JDK21/Kotlin 2.5 and official SDK/validator tools. No production key
is needed to exercise the actual Awa-built APKs:

    export VERITY_KOTLIN_DIR=/path/to/pinned-tools/kotlin
    scripts/run-integrated-toolchain.sh signed.whc public.der NEW_DIR /path/to/official-tools --visual yes

The tool runs an explicit WFF2–5 matrix, writes one receipt per actual signed QA
APK, validates exact artifact bytes and official tools, runs semantic checks,
and optionally renders actual signed lowered profiles. It removes the temporary
QA signing key. Use --options edited to audit customized outputs as well.
Reports have separate coverage; any failure or missing evidence remains visible.
AOD thresholds, structural findings and missing evidence are never suppressed.

For targeted artifact provenance:

    tools/Verity/verity.sh receipt-matrix APK_DIR --whc catalogue.whc --key public.der \
       --full no --report receipt-report.json

Without supplied official tools, the receipt command explicitly records the
missing signature/official package validation. See the full command usage.
Verity can also compare only matched, independently completed exact profiles
across WFF versions and render an actual receipt-verified APK. Its JVM renderer
is a host diagnostic, never the OEM raster or actual watch test.

The companion catalogue repository hosts the authoring resources, source
generation and optional pinned host compression before linkage. It remains a
separate GPLv3+ catalogue; these tools and independent application remain
Apache-2.0. All third-party notices remain intact.
