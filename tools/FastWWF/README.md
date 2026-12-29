# FastWWF

Native Watch Face Format compiler for WFF 2–5. Apache-2.0 Kotlin/JVM 17 library. It selects and lowers supported native WFF expression, reference and color constructs for the actual watch target, verifies source-bound compatibility profiles and refuses unproven targets.

Profiles may be exact, explicitly degraded or unavailable. Unsupported constructs are not silently removed to make an older profile appear compatible. Every authenticated catalogue record binds the source and actual lowered XML hashes.

## Verify

```sh
./gradlew :FastWWF:selfTest
```

The full signed-catalogue pipeline builds and validates each admitted target profile using the independent Verity and official WFF validators.

- [Target mapping, scope and compatibility data](../../docs/ARCHITECTURE.md)
- [Generic toolkit API](../../docs/API.md)
- [Integrated toolchain](../../docs/TOOLCHAIN.md)
- [Signed visual profile regression](../Verity/docs/VISUAL-CORPUS.md)

Host schema and semantic success do not establish pixel equivalence on every physical device.
