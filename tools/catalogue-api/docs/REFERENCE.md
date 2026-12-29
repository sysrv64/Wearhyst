# Generic catalogue publisher and Kotlin API

This is the reusable raw-catalogue API, separate from Wearhyst’s signed WHC publication and Android manager. The face source repository holds authorship, local asset generators and CI verification. A publisher run produces an optional separate local directory containing the generated resource bundles, previews and index. No upload, network request, installation, signing, or APK compilation is performed by the publisher.

## Publisher

Generate the collection resources first with the collection's pinned toolchain and restore legal files. Then:

```sh
python3 /path/to/wearos-catalogue/publisher/publish_catalogue.py /path/to/generated-collection /path/to/new-publication \
    --compatibility /path/to/compatibility.json
```

The output directory must not already exist. Without `--compatibility`, the index deliberately has no verified availability claims. The publisher never promotes declared WFF versions into verified compatibility.

Output:
- `index.json`: canonical UTF-8 JSON, schema 1, sorted face IDs and compatibility records.
- `index.sha256`: SHA-256 convenience digest. Establish this digest via your own trusted release/signing mechanism before consuming the catalogue. A hash retrieved beside an untrusted index does not authenticate it.
- `bundles/<face-id>.zip`: raw AndroidManifest.xml, res/ resources, assets/legal notices, and optionally an authenticated source-bound FastWWF profile. No classes.dex, native library, preinstalled APK, generator, source tree or build tool.
- `previews/<face-id>.png`: identical picker image available independently for browsing.

A ZIP is deterministic with the pinned Python/zlib environment: ordered ASCII entries, fixed 1980 timestamps, no ZIP64, no extras/comments, Unix regular-file metadata only, DEFLATE level 9. The original 21-face baseline produced all 44 output files byte-identically in two independent runs. Do not commit generated publication directories into the lean source tree.

The publisher accepts an optional FastWWF validation report matching the following structure:

```json
{
  "schema": 1,
  "faces": [
    {
      "id": "example-face",
      "source_sha256": "<SHA-256 of original res/raw/watchface.xml>",
      "versions": [
        {
          "wff_version": 4,
          "api_level": 36,
          "status": "verified_exact",
          "reason": "Reason from the actual validation run",
          "output_sha256": "<SHA-256 of actual validated lowerer output>"
        }
      ]
    }
  ]
}
```

This is a schema example, not actual validation evidence. Records may instead be `verified_degraded`, `unsupported`, or `unverified`. Verified records require actual output SHA-256; missing or unsupported records do not become available. Optional tool diagnostics are consumed but not copied to the bounded phone index. Each report's raw-source SHA must match before it is included.

Source-specific declarative reductions may be stored at `<face>/compatibility/fastwwf-profile.tsv`. The publisher verifies its versioned header, exact original XML SHA, bounded grammar and payload hashes, and injects a reserved `assets/fastwwf-profile.tsv` entry. Ordinary raw assets may not supply that path. The phone builder must use only a trusted, source-bound profile for its compatible target and remove this internal payload from final linked APK resources. The profile is data, never executable code.

## Kotlin API

Package `studio.sysrv.wearos.catalogue` in the JVM/Android-compatible catalogue-api module; depends on the FastWWF pack module for its verified `RawFace`/ `ResourceBlob` contract. No Android app, web client, fixed server, network dependency or platform signing key is provided.

```kotlin
val catalogue = VerifiedCatalogue.open(indexInputStream, trustedIndexSha256)
val available = catalogue.availableEntries(targetWff = 4, deviceApi = 36)
val transport = CatalogueTransport { relativePath ->
    // Caller chooses and authenticates the transport/origin.
    openFromMyTrustedCatalogue(relativePath)
}
val previewBytes = catalogue.loadPreview(available.first().id, transport)
val raw = catalogue.loadRawFaceForTarget(
    available.first().id, targetWff = 4, deviceApi = 36, transport
)
// raw is a FastWWF ResourceBlob collection with entry SHA-256 values.
// Pass it to your trusted builder after separating internal profile data.
```

Browse `entries`, `find(id)`, `entry.availability(targetWff, deviceApi)`; only exact validated versions are available. Degraded, unsupported and unverified versions remain unavailable with a reason. A declared manifest WFF is not evidence of device support. The compatibility output SHA references the validation evidence, not a promise of cross-JVM XML serializer byte identity.

`loadRawFace` retrieves verified authoring resources without selecting a runtime target. The compile path should use `loadRawFaceForTarget` or perform an equivalent exact-only availability gate. Unknown IDs and unavailable targets fail before opening transport. Each stream is closed by the API. The caller controls cancellation, network policy, deadlines, and pin provenance. No URLs are read from the index, and no files are extracted.

## Security bounds

The wire profile caps the index at 2 MiB, bundle downloads at 32 MiB, previews at 4 MiB / 4 MP, entries at 4,096, per-entry inflated bytes at 16 MiB and total inflated bytes at 64 MiB. The optional internal profile is capped at 4 MiB. Caller may tighten these limits. All downloads require pinned exact SHA/size. The JSON reader rejects duplicate/unknown keys, malformed Unicode, unsupported numeric types, invalid paths and excessive depth/size. ZIP central and local records are reconciled before bounded inflation; links, traversal, directory/file aliases, duplicates, ZIP64, encrypted flags, hidden data and corrupt CRC are rejected. Resource-only manifest identity and legal presence are checked. XML DTD/external entities and unsafe PNG chunk framing are rejected. Returned resource arrays are owned by the caller; the compiler rechecks hashes before build.

## Reproduce tests

Use the collection's pinned Kotlin compiler jars and actual FastWWF pack jar, no app emulator. `tests/test_publisher.py GENERATED_COLLECTION` exercises deterministic profile publication and malformed input. `tests/create_attack_fixtures.py PUBLICATION OUT` creates synthetic adversarial fixtures. Compile the Kotlin source and `CatalogueSmoke.kt` with the pack API, then pass the publication, generated collection, and fixture directory to its main function.

The host suite loaded all 21 actual faces (3,812 exact resource/manifest/profile entries including six profiles), matched bytes and SHA against source, and passed 43 synthetic project/ZIP/index/preview/profile/availability fixture tests plus 7 explicit download/hash/limit tests. The publisher's independent malformed-source checks passed. Both host JVM compilation and API36 Android classpath compilation passed; no physical phone or watch was tested.
