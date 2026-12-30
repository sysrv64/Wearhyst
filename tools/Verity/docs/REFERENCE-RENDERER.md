# Verity reference rasterizer

This host rendering engine is independent of Android's proprietary runtime.
Its output describes a controlled WFF frame, not a physical watch screenshot.
The complete status describes the supported host frame only; it does not prove
pixel fidelity across OEM graphics stacks, device font shaping, picker behavior,
animation state/history, display calibration, or live provider behavior.

## Build and run

Use the pinned bootstrap and JDK 21:

    python3 scripts/bootstrap-verification.py /path/to/host-tools
    export VERITY_KOTLIN_DIR=/path/to/host-tools/kotlin
    tools/Verity/verity.sh --self-test
    tools/Verity/verity.sh render /path/to/generated-face \
      --case case.properties --out new.png --meta new.properties \
      --trace new.trace.tsv --report new.json
    tools/Verity/verity.sh render-check /path/to/generated-face \
      --case case.properties --out candidate.png --meta candidate.properties \
      --reference reviewed.png --reference-meta reviewed.properties \
      --diff diff.png --report candidate.json

The optional WebP ImageIO provider is host-only; the CLI checks all six dependency
SHA-256 pins before adding the exact jars to its classpath. Missing provider is
a BLOCKED frame when WebP appears. See Licenses/Verity for the BSD notice.
Use the same JDK, pinned font resources and decoder for reproducible comparison.
The official Wear OS [WFF reference](https://developer.android.com/reference/wear-os/wff)
and [appearance transforms](https://developer.android.com/training/wearables/wff/transform)
describe the platform; this is an independent Apache-2.0 implementation.

## Explicit case

UTF-8 line-based file, no duplicate keys, no unknown fields:

    face=turnpoint
    instant=2026-12-28T16:33:00Z
    zone=Asia/Almaty
    mode=ACTIVE
    surface=LIVE
    target_wff=4
    viewport=480x480
    cfg.palette=glacier
    data.IS_24_HOUR_MODE=b:true
    data.BATTERY_PERCENT=n:72
    data.HEART_RATE=n:65
    data.WEATHER.IS_AVAILABLE=b:false
    data.WEATHER.IS_ERROR=b:true

All effective authored defaults are recorded in output metadata. When WFF Flavors
are declared, the default Flavor selects its options and default provider
policies. Supply optional `flavor=<authored-id>` to render another preset.
Explicit `cfg.*` and `data.slot.<id>.type` values override the selected preset.
A provider's actual data is still required to prove a complete host frame.
Overrides must be actual configuration IDs and options. Data is explicitly
typed as n:number, s:string, b:true/b:false or null; clock fields come from the supplied instant and zone.
Provider/animation state is not guessed. The supplied source manifest must be
resource-only and declare a WFF version no newer than the requested target;
to test an older WFF profile, provide its actual lowered source, not a relabel.
A target field does not itself lower XML. Only square 32–1024 viewports are
supported by the CLI.

The source digest binds the sorted path names and exact bytes of the manifest
and complete res tree (not an APK hash). Source is checked again after rendering.
Use a private immutable checkout for strong evidence. Output files are fresh.
If a frame is incomplete it is marked Verity-0.3-PARTIAL; even its visibly
correct portions must not be promoted to approved whole-frame goldens.
PNG and trace may still be useful to diagnose the unsupported feature.
No platform picker claims are inferred from a simulated preview-time frame.

## Evidence and real watch captures

A reviewed host frame and a later host render with the exact same facts can
be compared using render-check. Do not create the reference from the candidate
during the same test. For native watch captures, a canonical uncropped PNG
and exact matching facts are required. With an explicit device experiment:

    tools/Verity/verity.sh render-check /path/to/generated-face \
      --case case.properties --out host.png --meta host.properties \
      --reference watch.png --reference-meta watch.properties \
      --device yes --device-apk exact-installed.apk --diff diff.png \
      --report watch-check.json

The watch metadata needs evidence=DEVICE_SCREENSHOT, the exact deployed APK's
SHA-256 as build, identical scenario fields and a descriptive capture origin.
The supplied host XML must also match the captured APK raw XML byte for byte;
assets and signing remain separate package-verification checks.
This establishes only a comparison of submitted frames; screenshot capture and
device identity remain operator-supplied. A photo, partial frame, mismatched
scenario, or arbitrary resize is not acceptable. The existing verify --scope
release --device-proof checks the actual APK hash and required surfaces;
known host/OEM gaps can make those comparisons incomplete, never certified.

## Regression workflow

Run render-batch with a directory of case properties. Each result has its own
PNG, properties, trace and JSON status, even if other cases fail. Use
scripts/visual-corpus.py for native WFF4/5 cases from a signed WHC. The integrated
run-verification-regression.sh --visual yes runs the signed visual corpus,
while analytic Kotlin/PNG negative controls run as part of host tests.
Observed errors fail; BLOCKED/unsupported evidence returns 2. See
[visual policies](VISUAL.md) for thresholds and local region rules. AOD lit-area
limits are project policy, not measured OLED power use.

### Structural finding discovered by visual testing

The static scene checker also now enforces exactly one Fill OR one Stroke in
Ellipse, Rectangle and RoundRectangle, even in inactive branches. This is a
documented WFF requirement, not just a renderer limitation. The rev8 visual
corpus exposed the problem in Escapement; a source-wide scan found 84 offending
shapes across Duet, Escapement, Floret, Flux, Nodal, Pleat and Shear. See the
official [Ellipse](https://developer.android.com/reference/wear-os/wff/group/part/draw/shape/ellipse)
and [RoundRectangle](https://developer.android.com/reference/wear-os/wff/group/part/draw/shape/round-rectangle)
references. The current tool-only update does not rewrite the catalogue or
pretend to know how a particular OEM handles the invalid combinations.
