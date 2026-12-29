# Optional Smooth Motion

`Awa.build(..., smoothMotion = true)` enables only audited native
fractional-second scene movement. Default false preserves authored motion,
and unsupported designs/profiles remain exactly as authored. The option
takes effect when a watch face APK is rebuilt/reinstalled or updated.

WFF's `[SECOND_MILLISECOND]` is a float in 0..59.999 seconds, introduced
in WFF1. It is not a fixed refresh-rate setting. Screen refresh, animation
scheduling, power-saving and actual device performance remain controlled by
Wear OS. See:
- https://developer.android.com/reference/wear-os/wff/common/attributes/source-type
- https://developer.android.com/training/wearables/wff/expressions

| Face | Audited movement | WFF |
| --- | --- | --- |
| Escapement | Minute-phase arc, progress marker, matching hand and glyph trajectory | 2–5 |
| Folio | Seconds bead trajectory | 2–5 |
| Flux | Leading seconds marker only; accumulated beads and rollover remain stepped | 2–5 |
| Orbit | Seconds needle and bead | 2–5 |
| Nodal | Authored live field, tracer and short hourly rosette rotations | 2–5 |
| Sling | Cable and perimeter seconds beads | 4–5 |
| Passage | Four progress and easing transforms with native shared reference expressions | 4–5 |
| Sunshift | Seconds needle, matching endpoints | 2–5 |

Changes are limited to exact known geometry transforms in groups explicitly
hidden in steady ambient mode. Original discrete timing conditions,
configuration values, complication behavior, palette, labels, and ambient
graphics remain unchanged. If a future design alters an audited expression
or ambient guard, the entire face's optional motion rewrite is skipped
rather than applying a partially synchronized transformation.

All other faces remain as authored: some already implement fractional animation, others intentionally use discrete or minute-only indicators.
Pleat's thousands of sliced geometry transforms are deliberately not
converted to per-frame evaluation. Sling on WFF2/3 has inlined cable
reference expressions too expensive to promote safely; it retains its
authored motion on those profiles. Passage also retains authored motion
on WFF2/3 to avoid promoting expanded reference equations to per-frame
evaluation. Flux changes only the named leading marker, and binds all 181
other SECOND-bearing active transforms by an independent exact digest; any
drift rejects the whole optional rewrite.

`SmoothMotion.supports(faceId,wff)` exposes known support by profile.
The code has no application-level animation loop, custom renderer,
global FPS target, or change to always-on frequency.

## Host verification
With a signed WHC and its public key:
```sh
WEARHYST_CATALOGUE_FILE=/abs/catalogue.whc \
WEARHYST_CATALOGUE_PUBLIC_KEY=/abs/public.der \
./gradlew :Awa:smoothMotionTest
```
The test parses every signed authored XML tree, checks the exact targeted
changes and unchanged AOD, default-off byte identity, unsupported-design
byte identity, repeat application and fail-closed ambient guard changes. The profile test also
loads and lowers the signed native XML using FastWWF (including signed
face-specific profile data), compares each supported profile's entire XML
tree, and confirms unsupported optional rewrites remain byte-identical.
Flux-specific adversarial fixtures change a discrete bead rule and rename
the marker's parent; both must retain the authored XML.

```sh
WEARHYST_CATALOGUE_FILE=/abs/catalogue.whc \
WEARHYST_CATALOGUE_PUBLIC_KEY=/abs/public.der \
MATRIX_SMOOTH_MOTION=1 MATRIX_FACE_IDS=escapement,flux,folio,nodal,orbit,passage,sling,sunshift \
MATRIX_APIS=34,35,36,37 MATRIX_DIR=/abs/test-directory \
./gradlew :Awa:matrix
```
Use a newly generated ephemeral test-directory/test.p12 (alias test,
password temporary), never an owner or distribution signing key. Test
checks actual APK XML transform counts for the selected profiles, and
the generated XML should then pass official WFF Validator 2–5.
Physical visual smoothness and power consumption still require a watch.
