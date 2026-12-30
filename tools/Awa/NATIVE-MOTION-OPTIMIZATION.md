# Exact native-motion scene reduction

The four industrial-style faces Capstan, Raster, Hopper and Pluck have
authored fractional-second motion, independent of the optional Smooth Motion
setting. Their frame cadence is controlled by Wear OS. Merely rounding
`SECOND_MILLISECOND` does not change the source update cadence; do not
advertise a fixed FPS.

The historical revision 9 transitive dependency audit showed that a
small number of fractional clock inputs fan out into many geometry
calculations. Counts below are structural upper bounds, not measured watch
frame timings. Branch selection, reference caching, alpha culling, processor
and display behavior are OEM-runtime responsibilities.

| Face | Fractional-dependent transforms and expression predicates | References with fractional dependencies |
|---|---:|---:|
| Capstan | 1025 transforms (plus conditional predicates) | 719 |
| Hopper (original) | 662 | 121 |
| Hopper (optimized) | 302 | 121 |
| Pluck (original) | 2325 | 425 |
| Pluck (optimized) | 1796 | 376 |
| Raster | 11 direct transforms (no reference graph) | 0 |

**Hopper.** Collapse each of 60 three-way color-selector branches whose
position and geometry are identical. One ellipse per ball selects the same
palette role with `y < -46 ? supply : y < 50 ? transit : arrived`. This
removes 120 duplicate ellipses, 180 predicates, 120 duplicate x transforms,
120 duplicate y transforms and 1,020 XML nodes (4,705 to 3,685). There is no
change to the exact piecewise trajectories, minute reversal or ambient tree.
The original XML is 3.28 MB; large per-ball path expressions are retained
to preserve the source's exact motion. **Pluck.** Replace the 134 integer
`floor(lsec)` uses with native `SECOND`; `lsec = SECOND + MILLISECOND / 1000`.
The same integer index and visibility values now depend on a lower-cadence
source; fractional flex, age, hand and plectrum remain authored.

Both WFF4/5 rules are enabled only if the authenticated lowered source hash
matches an explicitly audited native XML digest. WFF2/3 and changed/unknown sources are unchanged. The measurements below describe the original revision 9 fixtures, not resulting hardware performance in every later release. After validated palette/provider customization,
Hopper must match all 60 complete authored blocks, otherwise the entire
reduction is skipped. The package's final XML digest differs from the
signed *pre-customization* profile digest and is recorded by the existing
pipeline receipt. The signed WHC and authored catalogue are not modified.

The optimized native scene is generated during the next phone-side APK
build; update or reinstall that face on the watch to apply it. Existing
installed APKs are not modified in place.

The optimization is independent of Smooth Motion, which still applies its
separate audited optional native transforms only where supported. Neither
rule claims any particular frame-rate improvement on a physical watch.

## Host checks

With the original signed WHC and its public key:
```sh
WEARHYST_CATALOGUE_FILE=/abs/catalogue.whc \
WEARHYST_CATALOGUE_PUBLIC_KEY=/abs/public.der \
./gradlew :Awa:nativeMotionOptimizerTest
```

The test proves native WFF4/5 source binding and fail-closed behavior,
all 60 original path-reference subtrees, ambient equality, and all 60,000
combinations of integer SECOND and MILLISECOND on both Float and Double.
The official WFF4/5 validator is run against the actual customized Awa
APK XML, with receipts bound to the signed input. The original Hopper
contract checks old branch names; after optimization, compare the equivalent
actual Fill role and position rather than assert the removed branch names.

No hardware performance benchmark is implied. Measure GW7 active frame
cadence, CPU load and battery under matching settings to quantify runtime
benefits, including minute-boundary reversal and rapid pluck events.
