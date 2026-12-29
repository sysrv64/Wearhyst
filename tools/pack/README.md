# Pack

Local Android resource compilation and APK signing. The independent native backend wraps Google's Portable Asset Compiler Kit, linking resource tables and binary XML, then signs and verifies resource-only watch-face APKs. Kotlin/JVM 17 API, Apache-2.0.

Wearhyst's normal phone builder uses Awa with authenticated prelinked resource tables. The optional raw JNI backend is not required to build the manager or companion.

## Build and test

Enable the optional library from Wearhyst root:

```sh
export ANDROID_NDK_HOME=/path/to/android-ndk-r29
./gradlew -PincludeAndroid=true :pack-android:assembleRelease
```

The raw-native build also requires the pinned Rust/Protobuf toolchain. The caller supplies the compatible WFF resources, stable signing key, output location and explicit installation route. The compiler does not download or execute watch-face code, export signing keys, or bypass platform installation validation.

See the [API, supported resource subset and native build guide](docs/REFERENCE.md). Keep original APK signing identities private. [Architecture](../../docs/ARCHITECTURE.md) explains the separate portable route used by the manager.

Third-party notices are in [Licenses](../../Licenses/README.md).
