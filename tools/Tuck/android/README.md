# Tuck Android backend

Android library, min API26, compile API36. Host app selects target SDK. Pure Kotlin core is usable independently.
WEBP_LOSSLESS is attempted only on API30+, explicitly permitted by the caller for an eligible resource.

The backend does not require desktop ImageIO/AWT, cwebp/dwebp, native binaries,
root, SAF, networking, Android SDK executables on the phone, or other permissions.
Use it on a background worker. It accepts one bounded PNG byte array, and
returns a possibly smaller verified PNG/WebP byte array. The calling builder
owns path decisions, publication, cancellation, storage and signing.
The adapter requests a straight ARGB_8888 sRGB bitmap, validates decoded
dimensions/configuration and exact raw source/candidate RGBA, and frees the
bitmap even on failures. The core's independent PNG reader checks all samples,
including hidden RGB, and applicable metadata. Native WebP is **not attempted
for any alpha=0 input**, even if hidden RGB is black: Android's decoder cannot
prove those raw values. A native mismatch, unsupported profile/encoding,
failure, or no improvement retains the best strictly verified PNG (or the
original). No lossy codec.

The API is synchronous. AndroidTuck serializes calls and clamps per-call
working memory to half of current available Java heap, while the core rejects
input exceeding decoded pixel, encoded-byte or estimated working-memory
limits before inflation. Budget is conservative, not a device memory guarantee.
Use TuckOptions.isCancelled and thread interruption for cooperative cancellation;
native Bitmap encoder/decoder cannot be preempted mid-call.

The native Android adapter compiles on the host against android.jar, but its
framework methods require a device. Android instrumented test source in
src/androidTest validates real BitmapFactory/Bitmap.compress PNG/WEBP_LOSSLESS,
RGBA, alpha rules, caps and cancellation; run with an installed SDK/Gradle
and connected test device (standalone Tuck: gradle -PincludeAndroid=true
:android:connectedDebugAndroidTest). No emulator or physical device run is
claimed in this delivery.

The host API's default maximum input dimensions are 4096×4096, with at most
1,048,576 total pixels. Oversized resources are retained, not downsampled.
