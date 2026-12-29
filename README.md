# Wearhyst

Open-source Android manager for the independent
[Wear OS Catalogue](https://github.com/sysrv64/wearos-catalogue), by
**kerneldroid (sysrv64)** and contributors.

Browse and customize watch faces, select the format supported by your watch,
and build signed resource-only APKs on your phone. The catalogue updates
independently from the app and works offline after a verified download.

<details>
<summary>App screenshots</summary>

Actual Compose UI captured on the API 36 host test runtime with a signed
catalogue. Run **Refresh manager screenshots** on the default branch to
regenerate the images from the latest verified public catalogue release.
These are host screenshots, not physical-watch measurements.
See [screenshot workflow](docs/SCREENSHOTS.md).

| Catalogue | Filters |
| --- | --- |
| ![Catalogue](docs/screenshots/catalogue.webp) | ![Filters](docs/screenshots/filters.webp) |
| **Face details** | **Palette editor** |
| ![Face details](docs/screenshots/detail.webp) | ![Palette editor](docs/screenshots/palette.webp) |
| **Build settings** | |
| ![Economy build](docs/screenshots/economy.webp) | |

</details>

## Features

- Dynamic categories, filters, editable palettes and compatible data sources.
- Watch Face Push on supported Wear OS 6+ devices, with explicit wireless
  debugging pairing for compatible older watches.
- Per-watch WFF2–5 compatibility; incompatible profiles are clearly excluded.
- Installation queues, managed inventory, safe reinstalls and resume after a
  temporary disconnect.
- Optional Smooth Motion and Economy build (disabled by default). Economy
  reduces selected decorative work in supported faces when rebuilt.

## Build

Android 10+ phone, Wear OS 5+ watch. JDK 21, Gradle 9.6, Kotlin 2.5.0,
Android SDK 37.0/37.2 and Build Tools 37.0.0.

    ./gradlew :phone:assembleRelease :watch:assembleRelease
    ./gradlew :phone:testDebugUnitTest :live-data:test :wear-runtime:testDebugUnitTest :Awa:check :FastWWF:selfTest :Verity:hostRegression

Release builds use R8 and resource shrinking. Preserve the original signing
identity of each existing installation; the phone and companion distribution
certificates must match for Data Layer. An embedded signed catalogue is
optional. See [Build and release](BUILD-CLEAN.md).

## Toolkit

| Component | Purpose |
| --- | --- |
| [Awa](tools/Awa) | On-phone assembly, customization and authenticated receipts |
| [FastWWF](tools/FastWWF) | Target-specific WFF compatibility lowering |
| [Tuck](tools/Tuck) | Lossless resource optimization |
| [Verity](tools/Verity) | Strict schema, semantic, memory and visual verification |
| [Pack](tools/pack) | Resource packaging and APK signing |
| [WearRuntime](tools/WearRuntime) | Optional native data providers |
| [LiveData](tools/LiveData) | Bounded shared phone-data protocol |
| [WearBox](tools/WearBox) | Explicitly paired wireless transport |

## Live phone data

Optional, off by default: the updated companion displays real phone navigation
progress/estimated time and the next visible timed calendar event. Passage,
Turnpoint and Pli use these live native complications instead of manual time
lists. Setup is guided on first launch; the data-source permissions are
independent, explicit choices in Settings. See [live data](docs/LIVE-DATA.md).

## Documentation

[Architecture](docs/ARCHITECTURE.md) · [Toolchain](docs/TOOLCHAIN.md) ·
[Installation and connection](INSTALL.md) · [Economy build](docs/ECONOMY-BUILD.md) ·
[Resume](docs/RESUME.md) · [Contributing](CONTRIBUTING.md)

## License

Application and independent toolkit: **Apache-2.0**. Original watch faces are
distributed separately under GPL-3.0-or-later. See [NOTICE](NOTICE) and
[Licenses](Licenses/README.md) for upstream attribution.
