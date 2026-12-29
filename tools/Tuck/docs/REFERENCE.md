# Tuck 0.1.0

Apache-2.0 lossless resource optimizer. Kotlin/JVM 2.5.0, JDK 21 for the desktop CLI. The portable core targets JVM 17 and is used by Wearhyst’s phone-side builder. No SDK or signing key is needed to optimize an image.

## Build and run the CLI

The source distribution omits the executable JAR. For an independent desktop build, place the Tuck directory beside the collection's `Licenses/` directory (the standalone JAR task includes those notices). Use installed compatible Gradle:

```sh
cd /path/to/Tuck
gradle clean jar selfTest portableSelfTest
java -jar build/libs/tuck.jar --help
java -Xmx768m -jar build/libs/tuck.jar \
  --source /path/to/generated/Wear-Collection-Source \
  --out /path/to/new/Wear-Collection-Optimized --jobs 4 --codec auto
```

The output is a new build copy, never an in-place edit. Existing output paths are refused. Regenerate original artwork in the authoring tree, then optimize a fresh copy. The collection's publisher documents APK compilation and validators.

- `--codec auto`: exact PNG plus verified lossless WebP when optional tools are available.
- `--codec png`: pure Kotlin PNG; extensions unchanged.
- `--codec webp`: require the independently installed official cwebp/dwebp binaries and direct WebP ImageIO decoder; fail if unavailable.
- `--webp-dir /path/to/bin`, `--deep` for additional reversible filter/Deflate alternatives, and `--jobs 1..8` for bounded concurrency.

The native WebP utilities and JDK are not redistributed or downloaded automatically. The direct decoder is pinned by the [Verity bootstrap](../../Verity/README.md); exact WebP is rejected if either decoder disagrees.

## What is preserved

All decoded straight RGBA samples and dimensions must be identical, **including RGB under zero alpha**. Tuck compares reversible PNG filters, exact palette/channel encodings and optionally WebP with `-lossless -exact`. It chooses a smaller actual encoding only after sample and metadata verification. The coordinated publisher also requires lower raw DEFLATE size. Preview/editor PNGs remain byte-identical; nine-patches, APNG, unsupported PNGs, unknown metadata and oversized files are retained unchanged.

No quantization, downsampling, lossy compression, font subsetting, WFF geometry changes or animation removal. Input files are checked against bounded sizes/decoded pixels, symlinks are not followed, the source snapshot is verified and unrelated files remain unchanged. Desktop bounds: 32 MiB input PNG, 4,194,304 pixels, 45-second timeout per external codec. The tool refuses private keys and omits caches/APKs from its derived copy.

Compressed bytes are not decoded bitmap RAM. Lower file size alone does not establish lower active memory, faster frames or better battery life.

## Phone-side integration

The portable core exposes `studio.sysrv.wearopt.Tuck.optimizePng`. The optional Android backend uses Android bitmap codecs without desktop AWT/ImageIO, native executables, shell or network access:

```kotlin
val result = AndroidTuck.optimizePng(
    inputPngBytes,
    TuckOptions(allowWebp = eligibleDrawable, isCancelled = { jobCancelled })
)
```

Use a background worker, treat input arrays as immutable, and stage output using the returned encoding and bytes. The caller owns path safety, publication, signing and cancellation. The result's RGBA digest identifies the original samples. Android serializes calls and limits working memory to half the available Java heap; portable bounds are 8 MiB encoded input, 1,048,576 pixels, 4096-pixel dimension and 128 MiB estimated working memory. Unsupported candidates or no improvement return the best exact PNG/original. See [Android backend](../android/README.md).

Wearhyst’s prelinked resource table requires PNG filenames/extensions to stay unchanged. **Do not convert resource extensions after AAPT2 linkage**. The original standalone toolkit may opt into WebP on API30+ for eligible assets; fully transparent pixels prevent Android-native WebP because hidden RGB cannot be proven.

From the Wearhyst root with a configured SDK:

```sh
./gradlew -PincludeAndroid=true :tuck-android:assembleDebug
./gradlew -PincludeAndroid=true :tuck-android:connectedDebugAndroidTest
```

Actual device tests require a connected test device. Host compilation is not a device runtime claim.

## Coordinated publisher

Set `WEARHYST_TUCK_CLASSPATH` to the trusted compiler-built Tuck JAR and Kotlin stdlib before running the separate catalogue publisher. Optionally set `WEARHYST_WEBP_DIR` to opt into verified lossless WebP. The publisher checks the output receipts, original/output digests, straight RGBA and resource identities before linking and signing the optimized catalogue. Original authoring sources remain untouched. See [toolchain](../../../docs/TOOLCHAIN.md).

Run the included portable and Android tests to verify the current implementation.

## References and license

- [Shannon, A Mathematical Theory of Communication](https://doi.org/10.1002/j.1538-7305.1948.tb01338.x)
- [PNG specification](https://www.w3.org/TR/png-3/)
- [WebP lossless specification](https://developers.google.com/speed/webp/docs/webp_lossless_bitstream_specification)
- [cwebp exact mode](https://developers.google.com/speed/webp/docs/cwebp)
- [Wear OS memory usage](https://developer.android.com/training/wearables/wff/memory-usage)

Original tool code Apache-2.0; see [central notices](../../../Licenses/README.md). Third-party components retain their license terms.
