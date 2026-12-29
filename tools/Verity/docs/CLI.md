# Verity 0.4.0

Strict, offline-first Kotlin/JVM verification for resource-only Wear OS Watch Face Format (WFF) projects, APKs and signed Wearhyst catalogues. Apache-2.0. It does not replace Google's validator, OEM renderer, or actual device testing.

## Run

Use JDK 21, Kotlin 2.5 (the pinned compiler obtained with `scripts/bootstrap-verification.py`). From Wearhyst:

```sh
export VERITY_KOTLIN_DIR=/path/to/verified/kotlin
tools/Verity/verity.sh --self-test
tools/Verity/verity.sh scene /path/to/Turnpoint/res/raw/watchface.xml \
  --contract tools/Verity/contracts/turnpoint.xml --scenarios 4096 --report turnpoint.json
tools/Verity/verity.sh whc /path/to/catalogue.whc --key phone/src/main/res/raw/catalogue_key.der \
  --min-revision 13 --report catalogue.json
tools/Verity/verity.sh verify /path/to/exact.apk --scope release --wff 4 \
  --contract tools/Verity/contracts/turnpoint.xml \
  --schema /path/to/wff-validator.jar --memory /path/to/memory-footprint.jar \
  --push /path/to/validator-push-cli.jar --push-client studio.sysrv.wearhyst \
  --aapt2 /path/to/aapt2 --apksigner /path/to/apksigner --zipalign /path/to/zipalign \
  --device-proof /path/to/evidence.tsv --scenarios 4096 --report release.json
```

Gradle alternative: `./gradlew :Verity:hostRegression` and `./gradlew :Verity:run --args='help'`. Run `verity.sh help` for all commands. Binary adapters require known pinned hashes (including the signing tool's library); unfamiliar builds require a reviewed local tool-lock TSV. Do not approve unknown tools merely because they run successfully. Use `--route adb` only for a standalone/ADB deployment, never as a Push eligibility claim.

## Checks

- Bounded typed WFF expression parser/evaluator, lazy operators, explicit unsupported constructs, safe XML; samples local time, date, palettes, sensors, missing data, preview and ambient.
- Scene tree, conditional child structure, references, hidden/default states and explicit fixture coverage. Per-face XML scenario contracts check the actual scene, not a disconnected reference implementation. See [contracts](CONTRACTS.md) and [expressions](EXPRESSION.md).
- Archive structure, path traversal, overlap, duplicates, CRC, encryption, resource references, source credits, generated asset hashes, binary manifest/resource table and format version.
- Official schema, memory, Push, APK signature and alignment adapters. Absent/untrusted tools do not count as success.
- Signed WHC index/inventory, bundle identity and matching previews. A valid signature alone cannot detect a stale preview; Verity independently compares signed catalogue preview to the face bundle.
- Controlled PNG comparisons: exact scenario binding, AOD lit area, local tile errors, SSIM, and named regions for small missing details. See [visual verification](VISUAL.md). Static renders are not OEM/device evidence.

`inspect IMAGE --meta META --regions REGIONS.tsv` checks region presence and contrast. `compare` checks equivalent controlled renders. Device evidence TSV requires six tab-delimited columns per row (no header): surface, mode, reference PNG, reference metadata, capture PNG, capture metadata. All paths are relative to the TSV. Required combinations: LIVE/ACTIVE, LIVE/AOD, PICKER_PREVIEW/ACTIVE. Capture metadata must declare DEVICE_SCREENSHOT and the SHA-256 of the exact released APK as build. Screenshots are supplied by the operator, not captured or authenticated by Verity.

## Exit policy

0 = requested scope passed; 1 = observed error; 2 = incomplete, warning, or blocked; 64 = invalid arguments. JSON reports are written only to new paths. Missing coverage, missing tools, undocumented expressions, unverified device states, and absent contracts must not be silently promoted to PASS. Generic fixture coverage remains bounded; an unselected branch is not automatically dead, and no host result is hardware certification.

Pure host tests include malformed and negative-control fixtures. `scripts/make-negative-whc.py` deliberately creates a signed but stale-preview fixture using an ephemeral test key; never use a production private key for this test.


## Integrated host regression gate

From the Wearhyst checkout, using the separate wearos-catalogue repository:

```sh
python3 scripts/test_catalogue_regression.py
python3 scripts/catalogue-regression.py ../wearos-catalogue --whc /path/to/wearhyst-13.whc \
  --key /trusted/owner-public.der --min-revision 13 --report source-signed.json
scripts/run-verification-regression.sh ../wearos-catalogue /path/to/new-report-directory \
  --profiles /path/to/current-lowering-matrix --schema /path/to/pinned/wff-validator.jar \
  --whc /path/to/wearhyst-13.whc --key /trusted/owner-public.der --min-revision 13 --scenarios 4096
```

The independent Python gate compares the actual authored manifests, WFF scenes,
native editor settings/defaults/options/palette values and complication IDs, types,
bounds and defaults with all source catalogues. It checks the complete license
index against SHA-256, the GPL-3.0-or-later notice, per-face original credits,
the exact source-bound profile report, and generated asset manifests. With a
signed WHC and independent trust key, OpenSSL verifies the inventory signature,
and every indexed object, raw XML, authored Android resource, source-specific
lowering profile, original/bundled notice, bundled preview image, and generated
runtime resource hash is checked against the current source. Pillow is required
for RGBA comparisons; unavailable decoding is BLOCKED, not success. No signing
key is needed.

`profile-regression.py` requires every catalogue face × WFF2–5 profile row and the latest authored
source digests, checks actual lowered XML bytes, refuses invalid availability
claims and requires native WFF4/5 to be byte-identical to authored XML. Its
output TSV lists every available profile, then `verity.sh matrix` evaluates the
corresponding checked-in face-specific contracts. Byte-identical XML may share
computation but each WFF profile receives its own report. The tool does not treat
the official schema or the compatibility report as proof of device rendering.

The source-only `catalogue --source-only yes` accepts intended absence of
CI-generated resources and chooses each face's declared format version instead
of assuming WFF4. Missing runtime evidence is explicitly BLOCKED. Generic
fixtures now include real month ends, leap and non-leap February, editor choices
and alternate palette/provider combinations; missing mode/editor fixture pairs
are explicitly reported. The checked-in per-face contracts also exercise live,
metadata picker mode and AOD, calendar boundaries, time numerals, selected
alternate palettes and mechanical hand endpoints. Duet uses a dated instant and scoped selectable-zone localizations; unsupported animated visibility remains BLOCKED.

The complete runner writes separate JSON reports and preserves nonzero status
for observed errors and incomplete evidence. It is suitable as a CI step without
network or private signing keys once the pinned compiler and validators exist.
A source-only or missing device run must not be interpreted as release evidence.

## Reference renderer

Verity now includes a Kotlin/JVM headless reference rasterizer, separate from
OEM Wear OS rendering. No emulator, GPU or Android runtime is required. The
renderer evaluates the actual WFF scene and emits a round PNG, exact case
metadata, optional transformed draw trace, and coverage diagnostics. The same
source/fixture can be rerun or compared with explicitly approved independent
PNG evidence; output is never automatically accepted as a golden.

- Render actual resources from a resource-only face directory with its WFF
  manifest and generated res tree. Target WFF must be at least declared.
- Use explicit time/zone, AOD, config and typed provider values.
- Transforms, variants, branches, reference resolution, native clock hands,
  images, vector shapes/gradients and authored font rendering are handled by
  the supported raster model. Device fonts, incomplete animation histories,
  unsupported effects and native picker/phone pipelines are reported, not passed.
- Missing/moved hands and small drawing losses are detected by local pixel tile
  comparisons and region assertions, without relying on screenshot similarity
  alone. An analytic source-mutation control proves both negative cases.
- OFFLINE corpus replay authenticates the signature and every indexed object in a
  WHC before extracting only actual renderer resources. The test case set covers
  historical Turnpoint/Loupe failures, AOD, midnight, preview time and palettes.

See [reference rendering](REFERENCE-RENDERER.md) and
[authenticated corpus](VISUAL-CORPUS.md).


## Toolchain communication

See the [integrated toolchain](../../../docs/TOOLCHAIN.md). The
receipt-matrix command reopens the actual signed catalogue and Awa output,
checks the canonical WEARBUILD1 stage receipt against actual data and may
invoke the official schema/memory/Push/signature/alignment tools and actual
APK scene checks. A signed profile digest is checked before customization;
the final customized scene has its own identity. A signed TUCK1 proof binds
optional host-derived exact lossless WebP resources to the signed bundle and
native resource table. An input-vs-output proof is produced by the publisher,
not inferred from an image extension or file size. Native WFF2–5 profile
visual tests reproduce the signed output hashes rather than relabeling WFF4.
