# Wearhyst architecture

`wearos-catalogue` contains GPL-3.0-or-later faces, asset generators and signed catalogue publication. `Wearhyst` contains the Apache-2.0 phone manager, watch companion and reusable Kotlin build tools. Their release revisions are independent.

## Generic toolkit API

```
wearos-catalogue source -> local publisher -> versioned index + previews + raw face ZIPs
                            (optional CI verifies source profiles)
                                            |
                                pinned index SHA-256
                                            v
Phone -> VerifiedCatalogue (browse/preview) -> selected watch capabilities
      -> exact validated WFF target or unavailable
      -> selected raw bundle (verified hash, bounded decode)
      -> FastWWF native XML semantic compiler
      -> ManifestProfiles (min/target SDK and WFF level only)
      -> Tuck lossless PNG optimization
      -> Pack on-device Android resource compiler (JNI)
      -> APK v2 signature with caller's stable signing key
      -> APK output -> caller's authorized device deployment
```

The catalogue publisher is only for generating original PNGs, fonts, and static distribution data. CI is not a dependency of the phone build. The publisher does not sign APKs, and a catalogue never contains a production private key. The phone downloads only the selected raw bundle; it compiles native resource tables and binary Android XML, not just repacks a remotely linked APK.

## Capability mapping

| Selected watch OS | Android API | Max WFF |
|---|---:|---:|
| Wear OS 5 | 34 | 2 |
| Wear OS 5.1 | 35 | 3 |
| Wear OS 6 | 36 | 4 |
| Wear OS 7 | 37 | 5 |

Use the actual watch SDK and reported WFF capability, never the phone's SDK. A known lower capability overrides the platform maximum. Profiles above the maximum or without verified compatibility are unavailable. The generic API admits only verified exact profiles; the manager may offer an explicitly disclosed, verified degraded profile after owner confirmation. FastWWF preserves features already present in a valid WFF5 face; it does not add decorative functionality merely to use a newer version. Compatibility records distinguish schema proof from physical renderer validation.

WFF2/3 cannot express every WFF4 Reference graph, dynamic color transform or transition. Do not forcibly remove these elements. An unavailable profile carries its diagnostics. Even a host-valid lowered profile is not evidence that on-watch rendering, sensor values, and the editor are correct.

## APK distribution and security

Builds are resource-only packages. Stable package identifiers are retained across WFF profiles; retaining the same signer is essential for update compatibility (and preserving user configuration). The app must protect its signer (AndroidKeyStore or other caller-managed key), authenticate publisher metadata, and offer real cancellation/progress. Never auto-install or sign material from an untrusted index. No secrets are shipped. Each build emits the exact applicable GPL notices and upstream attributions.

Wear OS 6+ can use Google's Watch Face Push API with its required validation token, a corresponding watch component, permission and user-approved install flow. Wear OS 5/5.1 have no Watch Face Push API; use a supported user-authorized installation path (e.g. developer-authorized ADB for local testing or Play distribution). The toolkit produces the correct package, not an OS security bypass.

## Platform references

- https://developer.android.com/training/wearables/wff
- https://developer.android.com/training/wearables/wff/release-notes
- https://developer.android.com/training/wearables/watch-face-push
- https://developer.android.com/blog/posts/bringing-androidify-to-wear-os-with-watch-face-push
- https://github.com/google/pack

## Source-specific compatibility data

A catalogue may provide proven, equivalent compact expressions or a source-bound intermediary XML profile as a bounded TSV rule payload. These GPL-licensed face-specific formulas remain in the catalogue as data, never executable Kotlin plug-ins linked into the Apache application. The raw bundle digest authenticates both original and profile; FastWWF verifies the original source fingerprint and old expression hashes before applying rules and then lowers using its generic compiler. WFF4/5 always compile the original face. The internal compatibility payload is removed from the APK; the compiled WFF and GPL notices remain.

## Wearhyst application path

The phone manager uses Awa and authenticated WHC data. The catalogue publisher links Android resource table and binary metadata templates for each face and target; at runtime Awa lowers WFF XML, applies only verified customization choices, performs bounded Tuck optimization, aligns stored resources, assembles and signs a resource-only APK on the phone. The optional generic native Pack backend remains separate. The WHC is kept outside source control; Gradle validates and stages an optional offline seed. The manager also downloads a newer authenticated catalogue independently of app release versions. See [dynamic catalogue](DYNAMIC-CATALOGUE.md).

Wear Runtime is a separate precompiled Android library inside the watch companion. It exposes the existing opt-in local countdown and separate optional typed phone journey/deadline sources. A bounded, authenticated Data Layer RPC delivers numerical snapshots to the explicitly selected watch; the system evaluates the complication countdown and validity range. See [live data](LIVE-DATA.md). Its capability is returned by the authenticated watch bridge only after verifying that the installed service is enabled. It is not downloaded executable code, not a runtime engine for arbitrary Kotlin watch faces, and not required by native WFF.
