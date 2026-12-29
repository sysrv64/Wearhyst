# Catalogue API

Reusable Kotlin interface for authenticated raw watch-face catalogues. The separate authoring repository generates the resource bundles, previews and compatibility records. This library is distinct from Wearhyst's signed WHC update mechanism.

```kotlin
val catalogue = VerifiedCatalogue.open(indexInputStream, trustedIndexSha256)
val available = catalogue.availableEntries(targetWff = 4, deviceApi = 36)
```

Use a separately authenticated index digest, then supply a trusted `CatalogueTransport` to fetch on-demand previews or raw bundles. The generic API admits verified exact profiles only; unsupported, unverified and degraded targets carry reasons. The library verifies bounds and resource identity, but does not provide network transport, an Android UI, a signer or installation.

- [Generic publisher and Kotlin API](docs/REFERENCE.md)
- [Raw wire format](PROTOCOL.md)
- [Wearhyst signed catalogue lifecycle](../../docs/DYNAMIC-CATALOGUE.md)
- [Independent toolkit integration](../../docs/API.md)

Apache-2.0 API; authored faces remain GPL-3.0-or-later with their own notices.
