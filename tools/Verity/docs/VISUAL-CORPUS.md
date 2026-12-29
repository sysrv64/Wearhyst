# Reproducible signed visual corpus

The corpus runner materializes the actual XML and renderer resources of each face from an
authenticated Wearhyst catalogue. It verifies the ECDSA signature using a separately trusted
DER public key, checks the canonical inventory and every signed SHA-256, validates each raw
bundle identity/size and native target profile, and extracts only bounded renderer inputs.
It never executes catalogue content or uses a private signing key.

From the Wearhyst repository:

```sh
python3 scripts/test_visual_corpus.py
python3 scripts/visual-corpus.py /path/to/wearhyst-13.whc \
  --key phone/src/main/res/raw/catalogue_key.der --out /path/to/new-plan
# For rendering, use a precompiled Verity/Kotlin classpath:
python3 scripts/visual-corpus.py /path/to/wearhyst-13.whc \
  --key phone/src/main/res/raw/catalogue_key.der --out /path/to/new-render \
  --classpath "/path/to/verity.jar:/path/to/kotlin-stdlib.jar"
```

The optional `--face` (repeatable), `--target 2|3|4|5` and `--viewport 480` narrow the
coverage. Use the signed FastWWF compiler interop documented below for lower profiles.
The full runner uses one compiled JVM invocation per face, each bounded by a timeout.
Plan and results directories must not already exist.

The cases use fixed UTC timestamps and explicit typed provider values and native configuration
defaults, rather than the host clock. Preview metadata time receives matched active and AOD
frames at the same instant. Palette variants and midnight/year rollover cover common regressions.
Turnpoint also has READY, route and arrival cases; Loupe has the reported 16:33 and minute-end
cases. These are **synthetic fixed scenarios**, not reconstructed screenshots of the user's
actual device data. Non-modeled complication/provider/animation behavior is incomplete;
do not infer runtime equivalence. Picker preview and phone surfaces require additional
evidence if the native pipeline is not modeled.

`plan.json` records the WHC digest, signed revision, per-face XML and bundle hashes and the
case list. With rendering, `results.json` summarizes the actual per-case reports;
missing reports/frames/metadata cannot count as passing. Partial PNGs are diagnostic.
The corpus is not a source of approved golden images. An independent known-good reference
or controlled device screenshot is needed to demonstrate visual parity; never auto-promote
new output as its own reference. Use Verity's explicit comparison command and matched
scenario metadata to compare such a reference, and retain diffs. The exact prior signed
catalogue is not automatically considered visually correct.

Exit 0 for authenticated plan creation or all requested host rendering checks passed;
1 for observed errors; 2 for incomplete rendering. No result is hardware certification.

A separate synthetic control mutates the **WFF source**, not the output image:
```sh
python3 scripts/visual-negative.py --classpath "/path/to/verity.jar:/path/to/kotlin-stdlib.jar" \
  --out /path/to/new-negative-control
```
It projects the expected hand endpoints analytically at 16:33, expects pixels in the
hand's interior, checks both a removed hand and changed angle, and requires actual
visual divergence (not merely a generic quality warning). The AOD variant and altered
surface are intentionally separate scenario facts and cannot pass as equivalent frames.
The synthetic reference is meaningful only because its pixel geometry is independently
known; it is not an approved reference image for any real face.

The Turnpoint default-glacier cases have an additional independent pixel oracle from the
existing semantic contract: at the route time, the current needle must run toward -60°
and the planned/outlined needle toward +60° (both sides are sampled, because the outlined
needle has a black center). READY must show the current needle at 0° without the planned
needle. The active and AOD colors differ. This oracle uses five interior cross-sections
per axis and is evaluated only for complete host frames at the exact 480px/default
schedule/configuration. It cannot prove live-device depiction. A missing or displaced
needle in a complete raster now fails even without a golden PNG.

## Signed WFF 2–5 profiles (FastWWF interop)

For a lower target, never point the renderer at native WFF4 XML and change
only a metadata field. Compile the repository's real FastWWF compiler and
ManifestProfiles adapter once with the pinned Kotlin distribution:

    scripts/compile-visual-profile.sh /path/to/host-tools/kotlin /new/profile.jar
    PROFILE_CP=/new/profile.jar:/path/to/host-tools/kotlin/kotlin-stdlib.jar
    python3 scripts/visual-corpus.py /path/to/wearhyst-13.whc \
      --key phone/src/main/res/raw/catalogue_key.der --out /new/wff2-corpus \
      --target 2 --profile-classpath "$PROFILE_CP" --classpath "$VERITY_CP"

Repeat using --target 3, 4 and 5. The compiler classpath is mandatory for
WFF2/3, optional for WFF4/5 (where signed profiles must be byte-identical
to authored XML). Supply it for all four targets to reproduce even the
actual ManifestProfiles adaptations. The input is the authenticated signed
bundle, not a potentially stale source checkout. FastWWF verifies the signed
source digest and source-specific profile TSV, enforces the signed exact or
degraded fidelity and verifies the actual lowered XML SHA-256. The target
manifest declares the requested WFF and min/target API 34–37. Unavailable
profiles are explicit zero-case UNAVAILABLE results, never host passes;
a degraded profile is identified as such even when its own host raster passes.

Each plan binds authored and actual lowered XML hashes, signed bundle digest,
profile status, target, manifest digest and exact case data. Each result retains
those profile attributes. It is not device rendering and never establishes
OEM equivalence. A profile may be schema-valid and still incomplete or fail
visual QA. No signing key or actual installation is required.

To compare completed **exact** profile outputs across WFF versions without
relabelling metadata, use:

    python3 scripts/compare-visual-profiles.py /wff4-corpus /wff2-corpus --out /new/comparison.json

It requires the same signed catalogue and authored bundle hashes and explicit
identical fixture facts (apart from target WFF). Only mutually HOST_PASS
cases are compared by decoded RGBA SHA-256. Degraded profiles are excluded.
Unmatched facts and incomplete cases are recorded, not replaced by guesses.
This is host pixel parity only; it cannot prove native device rendering.

### Actual Awa output

For an already built APK with its adjacent WEARBUILD1 .receipt.tsv, use
scripts/render-receipt-apk.py. It invokes Verity receipt-matrix on isolated
copies, refuses any chain error, verifies the exact APK digest and the
prepared manifest serialization, and only then renders the APK's real raw
XML, fonts and drawables. The current Awa nodpi-v4 normalization is
collision-checked. A customized APK is not an authored-design golden and
the original Turnpoint pixel oracle is deliberately disabled for it.

    python3 scripts/render-receipt-apk.py /matrix/turnpoint-36.apk \
      --whc /signed/rev8.whc --key phone/src/main/res/raw/catalogue_key.der \
      --out /new/apk-visual --classpath "$VERITY_CP" --profile-classpath "$PROFILE_CP"

The receipt proves a byte chain, not APK signature validation, user intent,
or an OEM rendering match. Official verification remains a separate gate.
