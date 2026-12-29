# Catalogue-only releases

The phone/companion release is independent from the catalogue's revision. Add
face sources, their stable IDs, authored descriptions, and style memberships to
the catalogue repository, regenerate and validate, then publish a newer
`wearhyst-<revision>.whc` signed by the existing catalogue owner. Do not update
the phone's Kotlin source or companion manifest just to add a face.

## Authentication and update lifecycle

- First launch loads a valid cached WHC, optional verified bundled WHC, or the
  latest available signed WHC release. It does not require or create a watch
  profile. Browsing/preview works without a paired watch.
- GitHub release metadata is a *download hint*, never a trust source. The phone
  validates the release URL and size, selects the highest newer revision, then
  checks the pinned owner ECDSA signature, signed inventory, exact revision,
  all hashes and preview bytes on a staged file before atomic replacement.
  An interrupted update cannot replace a valid cached catalogue.
- Once a catalogue is cached, it remains browsable offline. The existing manual
  catalogue check and newer-release prompt work even without a watch.
- This is a full signed WHC release update, not an incremental byte-delta or
  arbitrary unsigned per-face APK download. Catalogue assets contain
  resource-only authoring content and prelinked resource tables; Awa validates
  the exact build for the actual selected target. The release manager itself
  may be built without bundling any catalogue snapshot.

## Dynamic editorial metadata

The signed `styles.tsv` extension (WHS1) identifies editorial groups, localized
display labels and their exact indexed face memberships. The phone creates its
chips from this file, preserving each stable style ID and scroll anchor across
revisions. Unknown future style IDs need no app update. Unclassified faces
remain visible under the reserved neutral All filter. Legacy signed WHCs
without styles continue to load with All; they receive dynamic chips as soon as
a newer signed catalogue is installed.

The signed `descriptions.tsv` extension (WHD1) carries existing authored English
summaries, enabling search/details without decoding every face's bundle.
Neither field is inferred from filenames or unsigned release text. Verity
authenticates and validates both objects; the independent source consistency
gate compares their exact canonical bytes to the authoring catalogue.

## Companion inventory

The watch reports current platform-owned Push slots, irrespective of catalogue
revision. Protocol 4 accepts a bounded list of exact package observation names
from the authenticated phone (see [PUSH-INVENTORY.md](PUSH-INVENTORY.md)).
The old companion visibility list is frozen only to keep already shipped
standalone packages observable where Android allows it. It is no longer
generated from the latest catalogue and does not grant broad package access.
When a new standalone APK isn't visible to the companion, explicitly authorized
ADB is required; absence from optional observation is not proof of uninstall.

Installation, reset, removal, and watch-specific compatibility claims remain
disabled until a real connected watch/profile is available. Disconnecting
returns to the authenticated offline catalogue rather than discarding it.
