# FastWWF Pack — local raw-resource APK compiler

Kotlin 2.5.0 / JVM bytecode 17, Apache-2.0. This module is not a watch face
marketplace or a phone application. It consumes a generated, target-adapted
Watch Face Format resource package and produces a signed resource-only APK
locally, on the phone. **No prelinked APK, AAPT2 executable, Android SDK, CI
request, network fetch, or signing-key export is needed at runtime.**

Wearhyst itself uses the Awa portable route with authenticated prelinked resource tables. The optional raw JNI backend described here is separate and is not required to build the manager or companion.

## API

Use the JVM API module `:pack` and the Android JNI AAR module `:pack-android`
(namespace `studio.sysrv.fastwwf.pack.android`). The latter includes the former. Enable optional Android modules at the root with `-PincludeAndroid=true`.

```kotlin
import studio.sysrv.fastwwf.pack.*

val raw = RawFace(
    androidManifest = manifestBytes,
    resources = listOf(
        ResourceBlob("res/raw/watchface.xml", wffXml, verifiedWffSha256),
        ResourceBlob("res/xml/watch_face_info.xml", infoXml),
        ResourceBlob("res/values/strings.xml", stringsXml),
        ResourceBlob("res/drawable-nodpi/preview.png", previewBytes)
        // All referenced resources and assets/licenses/** must be included.
    )
)
val identity = SigningIdentity(privateKey, certificateChain)
val result = PhoneCompiler().compile(raw, identity, privateOutputFile)
```

The caller selects the target WFF version and supplies an adapted manifest/XML.
The caller also keeps and reuses the same signing identity for stable package
updates. An Android Keystore-backed non-exportable RSA (2048–8192 bit) or
P-256 EC private-key handle works with the JCA signing API; actual Android
Keystore/phone execution still needs device verification. For production,
generate keys with appropriate SHA-256/signing authorizations and persist them
under app control. Do not embed development private keys in the catalogue.
The host tests used disposable debug/test keys, which are not shipped.

For the independent raw-resource compiler, the default backend is a JNI binding to Google Portable Asset Compiler Kit
(Pack), pinned to commit `7b60931e4058d892344ac57e49fcb582fd349b76` and extended
by the included Apache-2.0 patch. Google Pack performs actual binary XML
compilation, resource ID/resource table linking and aligned ZIP creation.
FastWWF signs via APK Signature Scheme v2 using platform JCA, then verifies
the expected certificate, signer signature and actual chunked APK content
digest independently before returning. A custom `ResourceCompiler` or
`ApkSigningBackend` can be supplied; signing backends must emit a supported
SHA-256 v2 signature. Optional APK v3-only outputs are not accepted.

## Native build (library distribution, not face compilation)

- JDK 21, Kotlin Gradle plugin 2.5.0
- Rust stable 1.101.0 tested, Cargo and rustup
- Android NDK r29 / 29.0.14206865, API 26 native target
- Host protobuf compiler (protoc 29.3 tested), Bash, Git, Python 3
- Android library compileSdk 36 and minSdk 26

```sh
export ANDROID_NDK_HOME=/path/to/android-ndk-r29
# Optional: export PROTOC=/path/to/protoc
./native/build-android.sh /tmp/fastwwf-jniLibs /tmp/fastwwf-android-assets
# or from Wearhyst root: ./gradlew -PincludeAndroid=true :pack-android:assembleRelease
```

The script fetches the pinned Google Pack source, verifies its revision and
applies the checked-in patch, then builds locked Cargo dependencies for
arm64-v8a, x86_64 and armeabi-v7a (override FASTWWF_ANDROID_ABIS for x86).
Generated native libraries are packaged as Android jniLibs, not downloaded
onto the phone. The license collector records dependency SPDX expressions
and accompanies available license/notice text in Android assets.
No vendor checkout, native binary, APK, key or toolchain belongs in source.

For local JVM/Linux testing, run `native/build-host.sh`, make the resulting
`libfastwwf_pack.so` available in java.library.path, compile the main/test Kotlin
sources, and invoke `studio.sysrv.fastwwf.pack.HostPackTests` with the real
generated face directory, fresh output directory, test keystore and alias.
Set the test password using FASTWWF_TEST_PASSWORD. External verification:
`apksigner verify --verbose signed.apk`, `zipalign -c 4 signed.apk`, and
`aapt2 dump badging signed.apk` / `aapt2 dump resources signed.apk`.
These SDK tools are **host QA only**.

## Supported resource subset and safety

- Resource-only WFF1–5 manifest, package/version/min/target and hasCode=false
  are checked; WFF2–5 target conversion is handled by the FastWWF core.
- `res/drawable-nodpi` preserves actual nodpi density configuration and
  `@drawable` type IDs. Unqualified drawable is supported separately; a mix
  of these density classes is rejected, not silently flattened.
- PNG/WebP/JPEG bitmaps, TTF/OTF/TTC font files, raw assets, binary-compiled
  `res/xml`, and simple `res/values/strings.xml` plus two-letter localized
  strings (including Russian) are implemented. Other Android qualifiers,
  styled values, resource aliases, executable files, multi-APK splits,
  permissions and application components are outside this subset.
- Original `assets/**` license/other safe binary assets are packaged without
  inserting them as resource IDs. Raw resource bytes are checked after
  linking and signing; path and duplicate IDs, expected hashes and bounded
  XML are validated before linking.
- Default upper limits: 4,096 files, 32 MiB per file, 64 MiB raw total,
  128 MiB APK, 240-byte ASCII safe path. This protects the phone from unbounded
  work, but Pack compiles in memory and may need several copies; callers
  should perform work off the main thread and respect memory constraints.
- Output is staged in a private temporary directory and published only after
  all checks succeed; it does not overwrite an existing destination.
- ZIP64, multi-disk archives, ZIP encryption, duplicate ZIP names, path
  escapes, overlapping ZIP entries, and unsupported signature algorithms
  are rejected. resources.arsc must be stored and four-byte aligned.
- Google Pack is still a proof-of-concept subset, not a universal AAPT2.
  Its upstream Android attribute map inserts legacy compileSdk metadata 34;
  actual declared targetSdk/minSdk/WFF version and package/versionCode/name
  remain exact and are verified. No arbitrary Android APK compilation claim
  is made. No reliance on a phone-side shell or JNI process execution.

## Deployment

Packaging and installing are separate operations. Wear OS 6 (API 36) and
newer can use the official Watch Face Push API from a permitted watch
companion; its validator/token and user permission process are independent,
and FastWWF does not bypass them. Wear OS 5/5.1 do not support Watch Face Push;
use an explicit legitimate installation route (Play or authorized manual
ADB/sideload where available). No automatic silent installation promise.
APK v2 signing is not Google Play submission signing and does not create a
Watch Face Push validation token.

## Primary references

- Google Pack: https://github.com/google/pack
- Android APK v2 signing: https://source.android.com/docs/security/features/apksigning/v2
- Watch Face Push: https://developer.android.com/training/wearables/watch-face-push
- On-device example: https://developer.android.com/blog/posts/bringing-androidify-to-wear-os-with-watch-face-push

Host raw APK links, signing and external checks were tested using the actual
collection, not a prelinked kit. Android ABI cross-compilation was tested;
a physical phone/watch and live Watch Face Push installation were not tested.
Run the included verification tests on the exact artifact under review.
