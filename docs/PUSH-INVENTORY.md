# Watch inventory and ownership

The Watch Face Push slot list is authoritative for this app's managed
watch faces, not a general package inventory. Wear OS 6 has one Push
slot according to Android's official Androidify article; newer platform
versions may differ, so the application always uses the platform's
reported remaining slot count.

References:
- https://developer.android.com/blog/posts/bringing-androidify-to-wear-os-with-watch-face-push
- https://developer.android.com/reference/androidx/wear/watchfacepush/WatchFacePushManager
- https://developer.android.com/reference/com/google/wear/services/watchfaces/watchfacepush/WatchFaceSlot

The bridge returns the current owned packages and opaque slot IDs on every
authenticated query. Their identity list comes from the platform, not a
compiled catalogue inventory. Protocol 4 may additionally receive exact names
from the phone's verified signed catalogue. It probes only those package names
that are visible to Android. Results are observations, **not ownership**.

The manifest retains a frozen migration list of exact package queries for
standalone/older APKs shipped through catalogue revision 11. This list must
not be expanded on future catalogue releases: Android package visibility
does not support a dynamic wildcard namespace, and resource-only WFF APKs
expose no generic intent to query. No QUERY_ALL_PACKAGES permission is used.
A new directly installed APK may be invisible to the companion; use the
explicitly authorized ADB inventory route to inspect/manage standalone APKs.
New Push-owned faces are always discovered through the platform regardless of
the companion APK version or the catalogue's style groups.

Protocol 4 extends the authenticated info request: empty bodies (old phones)
remain supported, and a canonical OBSERVE1 newline-separated list may contain
up to 768 exact package names, split into requests of no more than 48 KiB.
Malformed, duplicated and wildcard names are rejected. The response contains
only visible names outside the current owned slot list. An older phone still
receives the authoritative Push inventory; its external-package observations
may be unavailable until the phone is upgraded.
Mutation bodies and the palette-reset (protocol 3) transfer remain unchanged.

Protocol 2 preserves the old installed/free fields:
- GET-equivalent /wearhyst/info uses no request body.
- /wearhyst/remove-one takes one exact UTF-8 package name.
- /wearhyst/remove keeps the old pipe-separated expected full set.
- Responses include protocol=2, slots[{slotId, packageName, versionCode}],
  installed[], free, observed[] (if available), runtimeCapabilities[].
- Remove responses also include operation {ok, requested, remaining,
  failedPackages[], code}. Code is ok, not_owned,
  inventory_changed_or_unconfirmed, or platform_<numeric error>.
- A partial failure reports freshly observed owned slots; if listing
  itself fails, the RPC must fail rather than invent successful inventory.
- An absent owned package is an idempotent removal result unless it is
  still observed outside Push ownership. Only explicitly owned slot
  IDs are passed to the platform remove API.

The watch side serializes query/mutation operations across service
recreation, re-reads a slot before removing it, and confirms absence
with bounded settling. An install retry uses the exact existing package
slot, never another arbitrary occupied slot. Archive identity is checked
before any installation mutation.

Direct APKs and packages created by a different Push client cannot be
deleted through this API. They need the watch's normal uninstall path or
an explicitly authorized ADB route. Existing installations should be
updated in place with matching signing identity; reinstalling the watch
companion is not a recovery procedure for externally owned slots.

Host tests: :watch:testDebugUnitTest. Actual device package visibility,
platform IPC, slot settling and old-device migration still require
physical testing.

The historical `scripts/sync-known-faces.py --check` command now verifies only the frozen visibility boundary. Adding faces does **not** require modifying or rebuilding the companion.
