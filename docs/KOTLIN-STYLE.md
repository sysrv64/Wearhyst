# Kotlin code style and contributor workflow

Use the official Kotlin language style: four-space indentation, spaces around
operators, and one statement per line. Prefer named, readable helpers to repeated
expressions. Aim for 100–120 columns. Long authored XML/WFF expressions and test
fixtures may be kept as exact strings where formatting their contents would change
a signed profile, a semantic contract, or a literal fixture.

The Awa, FastWWF and Verity sources/tests and the watch bridge are checked using
**ktfmt 0.64**, in Kotlin-language mode. This is a development-only tool and does not
add an Android runtime dependency. The pinned distribution
is Meta's open-source ktfmt formatter from Maven Central. No formatter binary is
bundled in the source distribution.

With Java 21 installed, download the pinned
[`ktfmt-0.64-with-dependencies.jar`](https://repo.maven.apache.org/maven2/com/facebook/ktfmt/0.64/ktfmt-0.64-with-dependencies.jar)
and verify SHA-256:
`5b3d5286fd2defcc7dc8e28c21ddf156cc6b2d8682bdcd929ce4333e7a6201f2`.
Then run:

```sh
KTFMT_JAR=/path/to/ktfmt-0.64-with-dependencies.jar ./scripts/format-kotlin.sh --write
KTFMT_JAR=/path/to/ktfmt-0.64-with-dependencies.jar ./scripts/format-kotlin.sh --check
```

Unused imports are deliberately retained so automated formatting is not conflated
with code cleanup. Format changes should be separate from substantive behavior
changes in review. A formatting pass cannot establish correctness by itself;
run the normal Gradle/module checks and Verity host suite after editing.
