# Build Wearhyst from source

Wearhyst 1.2.1 (phone) and 1.1.0 (watch companion) use catalogue Rev13 or a compatible signed update. The two repositories, `Wearhyst` and `wearos-catalogue`, are independent. Generated WHC archives, APKs, signing keys and build caches are not part of the public source distribution.

## 1. Obtain a signed catalogue (optional)

Use an existing published WHC, or generate one with the original catalogue-signing PEM key. The catalogue key and Android APK signing key are **different**. Retain both privately and never replace an established production identity accidentally.

```sh
cd wearos-catalogue
python3 -m pip install --no-deps -r ci/requirements.txt
python3 ci/bootstrap.py --out /path/to/wear-tools
read -rs WEARHYST_CATALOGUE_PASSWORD
export WEARHYST_CATALOGUE_PASSWORD
bash publisher/build-wearhyst.sh /path/to/wear-tools /path/to/new-build \
  /path/outside/repo/catalogue-encrypted.pem 13 /path/to/wearhyst-13.whc
unset WEARHYST_CATALOGUE_PASSWORD
```

For publication, choose a revision strictly above the latest released revision; 13 is the current source example. The publisher verifies the pinned public key, generates the assets and checks source/profiles before signing. Use new output paths. An online-only manager can omit this step entirely.

## 2. Build phone and companion

Install JDK 21, Android SDK platforms 37.0 and 37.2 and Build Tools 37.0.0. The Gradle wrapper pins 9.6.0. Both APKs must use the same original Android signing certificate for Data Layer interoperability.

```sh
cd ../Wearhyst
export ANDROID_HOME=/path/to/sdk
# Optional offline seed; otherwise omit the following two lines.
export WEARHYST_CATALOGUE_FILE=/path/to/wearhyst-13.whc
python3 scripts/verify-release.py "$WEARHYST_CATALOGUE_FILE"

# Release signing (omit these for an unsigned local build).
export WEARHYST_STORE=/path/outside/repo/wearhyst.p12
read -rs WEARHYST_PASSWORD
export WEARHYST_PASSWORD
./gradlew :phone:assembleRelease :watch:assembleRelease
unset WEARHYST_PASSWORD
```

The catalogue can also be specified with `-PwearhystCatalogueFile=/absolute/path/to/catalogue.whc`. An explicitly missing, invalid or too-old WHC fails the build; without an explicit input or `build/catalogue.whc`, stale staged assets are removed and the application fetches an authenticated catalogue on first online use. A verified cached catalogue remains available offline and survives app updates.

Release builds enable R8 and resource shrinking. Keep the exact release mapping files privately for retracing. See [release verification](docs/RELEASE-SHRINKING.md), [installation](INSTALL.md), and [catalogue-only releases](docs/DYNAMIC-CATALOGUE.md).

Watch faces themselves are separate resource-only WFF APKs. Awa compiles each selected face using its authenticated profile and linked resources; no on-phone Kotlin compilation is required. The optional precompiled companion runtime supplies system complications, not downloaded executable code. Preserve the GPL catalogue notices when distributing faces and Apache-2.0 notices for the application/tools.
