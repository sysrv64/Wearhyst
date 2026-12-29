# Contributing to Wearhyst
Wearhyst is an Apache-2.0 manager and toolchain. Original clock designs live in the separate GPL-3.0-or-later wearos-catalogue repository, with third-party license notices retained.

## Build
Use the pinned Gradle wrapper and JDK 21. See [BUILD-CLEAN.md](BUILD-CLEAN.md). An online-only manager build does not require a bundled catalogue; an optional offline seed must verify against the existing public catalogue key. Never commit a private signing key, tokens, generated APKs, or local Gradle/SDK caches.

## Change code
- Keep Kotlin changes readable. Use the pinned [ktfmt workflow](docs/KOTLIN-STYLE.md).
- Separate transport, catalogue verification, packaging and Compose UI. Avoid treating unsigned metadata or user-selected colors as evidence of device compatibility.
- Add regression tests for behavior changes. Build release with R8 and resource shrinking enabled; review any new keep rules and justify reflective entry points narrowly.
- A new catalogue face/style does not require manager or companion code changes. Edit the separate catalogue's source and signed metadata.

## Verify
Run scripts/run-verification-regression.sh using the catalogue and pinned host tools. The integrated packaging gate is scripts/run-integrated-toolchain.sh. A generic scene coverage finding or an untested physical device is **INCOMPLETE**, not a release PASS.

PRs should state which checks actually ran, preserve existing license terms, and include before/after renders for visual changes.
