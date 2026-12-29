# Tuck

Lossless resource optimizer. Kotlin/JVM, Apache-2.0. It reduces PNG and eligible WebP encodings only when every original straight RGBA sample and dimension is retained, including RGB under transparent pixels. No image resampling, lossy encoding, geometry or animation removal.

## Desktop CLI

From the standalone Tuck directory, build with JDK 21 and compatible Gradle. See the detailed guide for the adjacent license directory required by the standalone JAR task:

```sh
gradle clean jar selfTest portableSelfTest
java -Xmx768m -jar build/libs/tuck.jar \
  --source /path/to/generated-collection --out /path/to/new-optimized-copy \
  --codec png
```

Use a new output directory. Optional WebP requires trusted external codecs and an independent decoder. The publisher can run Tuck before AAPT2 linkage; the normal phone pipeline optimizes PNG only and preserves existing resource names/extensions. Compression saves disk bytes, not necessarily decoded bitmap RAM or battery.

- [Build and CLI options, portable API, publisher integration](docs/REFERENCE.md)
- [Android backend and device tests](android/README.md)
- [Toolchain integration](../../docs/TOOLCHAIN.md)

Never commit generated binaries, assets or private keys. Third-party notices are in [Licenses](../../Licenses/README.md).
