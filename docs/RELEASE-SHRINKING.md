# Release shrinking and compatibility

Both Android applications enable code and resource shrinking in the release
variant using AGP's optimized default rules and small app-specific keep files.
Debug builds are intentionally unchanged for debugging and test readability.
R8 mapping files are private release QA/retrace artifacts, not application
assets and not source-distribution deliverables. Keep the matching mapping for
each actual published APK. Obfuscation is not a security boundary: never embed
private signing keys or authentication secrets in source or APKs.

## Why these keep rules?

- Android manifest entry points are rooted by AGP. AndroidX, Compose, coroutines,
  Play Services and the Watch Face Push AAR publish consumer rules; the app
  does not add a blanket keep of these libraries.
- Home is created by AndroidViewModelFactory using an Application constructor.
  Its stable canonical name is also used by default ViewModel/SavedState keys.
  The phone rule preserves that name and constructor while allowing optimization.
- The optional Pack JNI backend has a fixed native symbol for NativePackCompiler.
  Its names are kept if the compiler is actually reachable. The native Android
  maker also carries its own consumer rule. The standard portable resource-only
  maker remains independently optimized.
- The Conscrypt AAR includes consumer rules keeping its indirect JNI/reflection
  entry points. Do not strip those rules to save size. The application does not
  install a BouncyCastle JCA provider by string class name; it uses directly
  referenced BC certificate builders and lightweight crypto plus Android's
  platform JCA. No blanket BC provider keep is needed.
- The official Push validator calls JAXP's `SchemaFactory.newInstance` with
  XML Schema 1.1. Its Xerces provider, DOM/SAX factories, and the small set of
  named internal XML construction classes discovered in the exact Xerces
  dependency are preserved explicitly. ICU's named service-shim constructors
  (used by the XPath 2 dependency) are likewise preserved. Android lacks parts
  of the XML API (notably StAX and DOM event/traversal interfaces), so a pinned,
  reproducible slice of xml-apis 1.4.01 supplies only those absent classes.
  Its service descriptor and the exact StAX provider are retained. The Push
  dependency's Rackspace XPath 2 artifact has a mismatched ABI with Xerces
  XSD 1.1 and rejects ordinary assertions with linkage errors. Replace it
  with the source-available CITE Eclipse PsychoPath build 1.1.5-738bb7b85d,
  retaining Google's original Xerces XSD 1.1, Java CUP and ICU4J.
  The regression test checks valid and invalid numeric/duration assertions.
  Do not strip
  or rename the schema provider or remove all service resources to
  silence shrinker warnings. XML validation is still mandatory.
- Signed catalogue parsing, Data Layer messages, and build receipts use bounded
  explicit data formats and literal keys, not reflectively serialized Kotlin
  fields. Renaming internal class and field names does not alter the wire data.
- The trusted catalogue key is opened by R.raw.catalogue_key, and the optional
  catalogue is an asset, not an Android resource. Resource shrinking must not
  alter its signed bytes.

## Verification

Prepare two isolated source copies of the **same** revision and input catalogue;
keep shrink flags enabled in the first. Disable both flags in the comparison
copy only, never in the shipping source. Use test signing identities if needed
and the same test catalogue in both. Then run release assembly for each copy.

```sh
./gradlew :phone:assembleRelease :watch:assembleRelease
python3 scripts/verify-shrunk-release.py phone /tmp/unminified/phone.apk \
  phone/build/outputs/apk/release/phone-release.apk \
  --mapping phone/build/outputs/mapping/release/mapping.txt \
  --aapt2 "$ANDROID_HOME/build-tools/37.0.0/aapt2" \
  --public-key phone/src/main/res/raw/catalogue_key.der \
  --report /tmp/phone-shrink.json
```

On a RAM-constrained build host, assemble the two modules separately and use
`--max-workers=1 -Pandroid.r8.threadPoolSize=1` with the pinned AGP version.
This limits concurrency; it does not disable any optimization or shrinking.

Repeat for watch. Use `-` in place of the baseline path to verify a minified
candidate without claiming any measured size reduction. The gate checks matching Android identity, exact bundled WHC
hash/revision (where present), the exact pinned public key in both phone APKs,
an R8 mapping with renamed classes, preservation
of the Home class name, and a measurable reduction in DEX/application size when a baseline is supplied.
It also inspects compiled DEX definitions for the application entry points,
Conscrypt JNI bridge, and Xerces Schema 1.1 providers, including the actual service
descriptor. Run
the existing signed-distribution verifier after signing; use the exact matching
catalogue and certificate. A successful shrink comparison is **not** evidence
of on-watch rendering or a paired-device runtime test. Before public release,
exercise app launch after upgrade, catalogue update and offline fallback, real
pairing and reconnection, fresh slot installation and removal, provider data,
and palette editing on the intended device with the minified binaries.

## Optional embedded catalogue

Both the default `build/catalogue.whc` and explicit externally supplied WHC
remain supported. When neither the Gradle property nor the environment variable
is supplied and the default file is absent, the manager assembles without a
bundled catalogue and fetches verified catalogue data on first online use.
`prepareBundledCatalogue` removes old generated files in this mode. Explicit
missing or invalid inputs still fail the build; a bad signature never becomes a
successful empty build. The distribution trust key stays pinned in all cases.
