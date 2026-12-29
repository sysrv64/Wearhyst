# Awa

Wearhyst's phone-side build engine. Apache-2.0 Kotlin/JVM 17 library. It authenticates signed catalogue inputs, uses the verified FastWWF profile, applies native palette/provider settings, performs exact PNG optimization and assembles and signs a resource-only APK from authenticated prelinked Android resources.

Optional Smooth Motion and Economy mode are bounded to audited native scenes; neither promises hardware FPS or power savings. The standard build preserves authored motion, and the actual customized artifact has a separate digest and WEARBUILD1 receipt.

## Verify

```sh
./gradlew :Awa:check
```

Catalogue-dependent tests require a signed catalogue and its trusted DER public key. Use a fresh disposable test signing identity for matrix builds, never the owner key.

- [Customization and receipt verification](VERIFICATION.md)
- [Smooth Motion](SMOOTH-MOTION.md)
- [Exact native-motion optimization](NATIVE-MOTION-OPTIMIZATION.md)
- [Economy build](../../docs/ECONOMY-BUILD.md)
- [Integrated toolchain and test pipeline](../../docs/TOOLCHAIN.md)

The caller selects and authorizes installation; Awa does not bypass Watch Face Push validation or device ownership requirements.
