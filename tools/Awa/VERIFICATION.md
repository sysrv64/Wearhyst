# Awa customization verification

The former implementation derived palettes from the most frequently occurring XML colors, then performed regex replacements. That could change only part of an authored design, introduce no-op palette controls, or recolor unrelated layers. The replacement uses authenticated native WFF settings and SAX-based, bounded, exact-target XML edits. No arbitrary recoloring of raster/conditional ListConfiguration artwork is advertised.

- Native ColorConfiguration: edit or reset each authored ColorOption's existing roles; choose a new or original preset as the explicit default for new instances; safely remove nondefault options that are not referenced by Flavors and carry no nested declarations; restore originals; up to four additional distinct palettes with stable custom option IDs.
- Authored ListConfiguration palette groups: choose an existing preset as the default, safely hide nondefault choices, restore authors' original choices. Built-in authored colors/geometry are not silently recolored. PLI exposes both paper and pigment.
- Complication slots: labels, actual rendered and declared types, as-designed default. No forced EMPTY when untouched. Only compatible known system data providers; actual OEM availability and permissions still apply. Explicit capability-gated countdown uses a real precompiled Wearhyst primary provider with the authored native system fallback; the watch editor configures its timer, no automatic scheduling.
- WHC1 old metadata is read from the signed raw definitions, rather than trusting the old synthetic color count; new signed metadata contains the settings and labels directly. Resource table templates retain original IDs and predeclare custom labels. User-defined palettes, removed/selected preset IDs, and slot overrides persist independently; stale palette schemas are not reused.

Native WFF Flavors are system-companion presets, not extra phone-editor settings.
Awa preserves their bindings and refuses deletion of referenced options. The
existing phone format supports one native RGB palette; multiple native RGB
configurations remain available through the watch's native editor. Awa does
not silently rewrite a Flavor when changing individual default values or
scene slot policies, so a default Flavor that binds those values may take
precedence on a fresh native instance. Keep authored standalone defaults and
the default Flavor aligned; native Flavor-wide editing is not implemented by
the phone manager.

## Run the verification suite

`WEARHYST_CATALOGUE_FILE` and `WEARHYST_CATALOGUE_PUBLIC_KEY` select the exact signed catalogue and public key. Run `./gradlew :Awa:customizationTest` and `./gradlew :Awa:matrix` with a disposable test identity. See the integrated toolchain guide for setup. Run
`./gradlew :Awa:flavorCustomizationTest` for the independent synthetic test
that protects options referenced by Flavors.

## WEARBUILD1 tool handoff

Awa returns a typed `BuiltFace.receipt`. For catalogue builds, the chosen
FastWWF lowering must reproduce the exact XML digest of the authenticated
profile row before any image optimization, customization or APK compilation.
Different serializer output is refused; the application never silently labels
it an exact profile. Profile selection continues to reject unproven targets.
The optional matrix force targets API 34–37 explicitly to verify WFF 2–5.

The receipt captures the manifest and sorted resource bytes/SHA-256 at source,
Tuck result and packaged input; the final customized watchface XML, route,
APK digest, size, identity and every final ZIP entry are bound. Pack verifies
the APK signature against its signing identity and the raw resources; Awa
also checks the final binary manifest, resource table and binary XML against
the exact authenticated prelinked objects. Phone optimization remains PNG-only
and does not change prelinked resource paths. The digest is a byte-level
identity, not a guarantee of hardware behavior, rendering, or trust in an
unauthenticated receipt.

The host matrix emits a fresh `<apk-stem>.receipt.tsv` via
`PipelineReceipt.toWire()`. Set `MATRIX_FORCE_NATIVE_PROFILE=1` to exercise the
actual WFF profile of each selected SDK, rather than the best compatible one.
The parser should independently verify the signed catalogue, actual artifacts
and proof. Private key material, color choices and user data are not serialized.
