# Verity 0.4.0

Offline-first Kotlin/JVM verifier for declarative Wear OS Watch Face Format, signed catalogues and actual APKs. It independently checks scene semantics, assets, native profile identity, packaging and controlled visual evidence; it does not replace the official validators or an OEM device test.

## Run

Use JDK 21 and the pinned Kotlin compiler from `scripts/bootstrap-verification.py`. From Wearhyst:

```sh
export VERITY_KOTLIN_DIR=/path/to/verified/kotlin
tools/Verity/verity.sh --self-test
tools/Verity/verity.sh scene /path/to/watchface.xml --scenarios 4096 --report scene.json
tools/Verity/verity.sh whc catalogue.whc --key phone/src/main/res/raw/catalogue_key.der --min-revision 13 --report catalogue.json
```

Verity distinguishes passed, observed error and incomplete/blocked evidence. Its headless reference renderer evaluates the actual WFF and resources; a HOST_PASS is not a claim about a physical watch. Official schema, memory, Push, signature and alignment validators remain independent gates.

## Documentation

- [CLI and verification gates](docs/CLI.md)
- [Semantic contracts](docs/CONTRACTS.md), [expression evaluation](docs/EXPRESSION.md)
- [Reference renderer](docs/REFERENCE-RENDERER.md), [bitmap text](docs/BITMAP-TEXT.md), [visual evidence](docs/VISUAL.md)
- [Signed visual corpus](docs/VISUAL-CORPUS.md), [integrated toolchain](../../docs/TOOLCHAIN.md)

Apache-2.0. Third-party notices are in [Licenses](../../Licenses/README.md).
