# Integrating the generic toolkit API

For a separate application, use toolkit-api for orchestration, catalogue-api for browsing, and the optional Android Pack adapter for caller-managed native APK compilation. These independent libraries provide no UI, networking permissions or production key. Wearhyst itself uses Awa and signed WHC data; see [architecture](ARCHITECTURE.md).

1. Download or ship the release index and establish its authenticity, e.g. pin its SHA-256 in app release metadata delivered through an authenticated channel. Pass the expected digest into VerifiedCatalogue.open.
2. Show catalogue.entries. Call entry.bestProfile(watch) (strict exact profiles only) for the selected watch. A null profile means the face is unavailable. Display the compatibility reason. Load loadPreview on demand; the published PNG is the approved face's default preview, not a live watch screenshot.
3. Construct WatchProfile with the **watch** SDK, optional observed maximum WFF, and discovered Watch Face Push availability.
4. Create a stable AndroidKeyStore signing identity (private key handle plus certificate chain). Never store a raw production signing key in an APK or download one from the catalogue.
5. Invoke FaceBuilder.buildFromCatalogue on a background worker. It verifies the selected raw bundle, lowers native WFF XML, rewrites only manifest profile fields, runs Tuck, and uses the configured native Pack resource compiler and signing backend to build the local APK.
6. Use your own user-approved installation flow. For Wear OS 6+, follow Google's Watch Face Push validation/permission/handshake. Wear OS 5/5.1 require another supported install route. Do not attempt silent installation.

Example orchestration (application-specific transport and signer are intentionally injected):

```kotlin
val watched = WatchProfile(sdk = actualWatchSdk, pushApiAvailable = detectedPush)
val visible = catalogue.entries.filter { it.bestProfile(watched) != null }
val result = FaceBuilder().buildFromCatalogue(
    catalogue = catalogue, id = visible.first().id,
    transport = transport, watch = watched, identity = signingIdentity,
    output = outputFile,
    progress = BuildProgress { phase, completed, total -> /* dispatch to UI */ },
    cancellation = Cancellation { isCancelled }
)
```

The framework can stop work between stages/assets and at cooperative Tuck checkpoints. Native link/sign can only be cancelled safely at a stage boundary. Never perform builds on the UI thread or run unbounded concurrent builds. The default portable optimizer keeps PNG filenames, preserving stable Android resource IDs and the picker format. The app may inject AndroidTuck.optimizePng as its exact-PNG optimizer via the Android module.
