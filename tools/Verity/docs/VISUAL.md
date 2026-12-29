# Verity visual verification

The JVM module compares **controlled canonical PNG frames**, not subjective photography.
It needs no Android runtime, third-party image library, or network. Use the integrated Verity
CLI or invoke these Kotlin functions:

`VisualVerifier.inspect(image: Path, metadata: Path, policy: VisualPolicy = VisualPolicy()): VisualReport`

`VisualVerifier.compare(reference: Path, candidate: Path, referenceMetadata: Path, candidateMetadata: Path, diff: Path? = null, mask: Path? = null, policy: VisualPolicy = VisualPolicy()): VisualReport`

The returned findings use the common ERROR/BLOCKED/WARNING/INFO model; ERROR indicates
observed violation, BLOCKED indicates an unverified result (never pass). Inspect alone does
not establish parity. Metadata is user-provided evidence provenance, not authentication.
Do not label a generated host frame as a device screenshot.

## Scenario metadata

Use UTF-8 literal key/value lines, no escapes, duplicate keys or unknown fields. Exact
scenario keys must match across reference and candidate. `origin` and `build` describe
capture provenance and can differ.

```properties
face=turnpoint
instant=2026-12-28T10:08:12Z
zone=UTC
mode=ACTIVE
surface=LIVE
palette=blue
target_wff=4
viewport=480x480
evidence=HOST_RENDER
origin=renderer-v1
build=git-sha
param.route=READY
param.steps=1200
param.heart_rate=65
param.locale=en-US
param.battery=0.72
param.temperature=18
param.units=metric
```

- Capture at the same exact instant, time zone, display mode, palette, WFF target,
  viewport, surface and explicit data/configuration facts. Include **every** visual
  data input as `param.*` (including animation phase, route state, complication
  state, language, units, and configured choices). The verifier cannot discover an
  omitted visual state; `param.data=none` is for genuinely data-free faces only.
- Modes: ACTIVE, AOD. Surfaces: LIVE, PICKER_PREVIEW, PHONE_PREVIEW, STATIC_ASSET.
- Evidence: HOST_RENDER, DEVICE_SCREENSHOT, STATIC_PREVIEW, DEVICE_PHOTO. A static
  asset uses STATIC_ASSET, and is never eligible as live-device proof. A device
  screenshot is the actual native pixel frame, not a mockup or an inserted render.
  Photos are BLOCKED for canonical pixel comparisons; no automatic scaling, perspective
  correction, cropping, or cross-surface comparison is performed.
- One-frame PNG, square round viewport, no symlinks, exact metadata dimensions.
  Default bounds: 2048×2048, 32 MiB encoded, bounded metadata. CRC validation,
  terminal IEND verification and no animated PNG or trailing bytes are enforced.
- Comparing reference and candidate using the same file is blocked. Separate files
  can still contain copied output: matching images alone do not establish independence.

## Controlled cross-kind comparison

Default comparison refuses different evidence kinds. Explicit compare --host-device yes
allows HOST_RENDER as the reference and DEVICE_SCREENSHOT as the candidate only,
with all other facts exact. This compares submitted pixels, not authentication or
OEM certification. A Verity-*-PARTIAL host origin is blocked for any evidence
comparison or region inspection. Prefer render-check --device yes --device-apk
to bind capture metadata to the exact installed APK bytes.

## Visual policy

Default thresholds are intentionally stringent; these are project policies rather
than Google platform certification or battery-power specifications. RGB is composited
over opaque black for visible metrics, and alpha has a separate comparison. The
geometric circle is computed using pixel centers; outside-corner ink is checked
separately. All full-circle scene checks are unmasked.

| Metric | Default |
|---|---:|
| Per-channel MAE (0..255) | ≤ 2.0 |
| Pixel changed fraction (any visible RGB or alpha delta > 12) | ≤ 1.5% |
| Alpha changed fraction (delta > 12) | ≤ 0.5% |
| Worst tile MAE (24×24) | ≤ 8.0 |
| Tile population-weighted luma SSIM | ≥ 0.98 |
| Min lit fraction (max visible RGB > 8) | ≥ 0.1% |
| Min luma range (not text contrast proof) | ≥ 24 |
| Max AOD lit fraction | ≤ 15% |
| Max lit outer-corner fraction | ≤ 1% |

The optional diff is a fresh output only: black means identical, the red/yellow
gradient indicates visible/alpha delta, transparent means excluded. Existing paths
are not overwritten. Masking is exceptional: explicit `VisualPolicy.maskReason`,
same-sized opaque binary black/white PNG (white means compared), ≥90% circle
coverage by default, never below 80%, and a warning is added. It cannot establish
that an excluded area is correct, or suppress standalone quality checks.
Metrics are emitted in findings, as well as typed VisualReport fields.

`VisualVerifierTest` is a dependency-free, headless JVM test entry point with
synthetic fixture and adversarial cases. These fixtures are not real-device proof.

## Named regions of interest (ROIs)

`VisualVerifier.verifyRegions(image: Path, metadata: Path, regions: Path, policy: VisualPolicy = VisualPolicy())`
checks required and forbidden visual content in explicitly named regions.
`VisualVerifier.compareRegions(reference: Path, candidate: Path, referenceMetadata: Path,
candidateMetadata: Path, regions: Path, policy: VisualPolicy = VisualPolicy())`
requires the same scenario and runs both absolute checks and local MAE/changed-pixel thresholds.

The TSV format uses literal tab separators, UTF-8, a maximum of 128 regions, and exact
zero-based pixel rectangles with exclusive right/bottom bounds. The first four rows
bind the file to the face, mode, surface, and viewport. Optional `bind<TAB>key<TAB>value`
rows additionally bind scenario facts (include relevant route state, locale, dynamic
data, etc. for conditional features). All declared bindings must match the image's
metadata exactly. For example, this **synthetic coordinate example** does not certify
actual Turnpoint layout:

```tsv
face	turnpoint
mode	ACTIVE
surface	LIVE
viewport	96x96
bind	param.route	READY
id	x	y	width	height	min_lit_fraction	max_lit_fraction	min_luma_range	max_mae	max_changed_fraction
ready_time	54	50	10	10	0.01	0.5	10	0.5	0.01
```

- Bounds must be inside the exact raster and wholly inside the circular viewport.
  There is no implicit cropping, rescaling, or clipping. Sum of all region areas is
  bounded to eight viewports. IDs must be unique.
- Lit fraction counts pixels whose maximum visible RGB exceeds the policy's
  `litThreshold`; a missing hand or time label can fail a local requirement even if
  global similarity passes. For forbidden content use `min_lit_fraction=0`,
  `max_lit_fraction=0`, `min_luma_range=0` with suitable dark background assumptions.
- Max MAE and changed fraction are used in **compareRegions only** and are not
  evaluated by a standalone single-frame inspection. No mask is applied to a ROI.
- Bounds, thresholds and complete scenario facts must be reviewed for each face;
  ROI ink/luma is not OCR, glyph correctness or independent device rendering proof.
  A missing feature can also be masked by unrelated ink already placed inside its
  ROI; use tightly scoped rectangles and controlled reference frames.

For the reported preview-vs-live problem, compare --surface-parity yes is a
separate, opt-in experiment. It accepts two canonical DEVICE_SCREENSHOT frames,
one LIVE and one PICKER_PREVIEW or PHONE_PREVIEW, with the same declared APK
SHA-256 and all other facts equal. Different time, settings, data or mode remains
BLOCKED. A static asset or diagnostic host frame is never a native screenshot;
this check does not infer whether the device was actually running that APK.
