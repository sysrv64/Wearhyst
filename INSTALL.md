# Install and connect

Phone: Android 10 or later. Watch: Wear OS 5 or later. The optional watch companion requires Wear OS 6 or later.

## Watch Face Push (Wear OS 6+)

1. Install the phone and watch APKs with the same Android signing certificate and package ID (`studio.sysrv.wearhyst`). Pair the devices and ensure Google Play services are working.
2. Open Wearhyst on both devices and complete the first-launch guide on the phone. The phone checks the watch's live capability and confirms the bridge connection. Select the intended watch if more than one is present.
3. Choose a face and optional palette/provider settings. Long-press cards to select a batch; installation respects the platform-reported slot capacity and validates the actual APK.
4. Select the installed face in the watch's system picker. A normal update preserves existing native watch settings; an explicit **Reset style** may remove them and requires confirmation.

If the link drops, catalogue browsing and local editor state remain available. Installation/removal pause until the same watch is authenticated. See [safe resume](docs/RESUME.md) and [inventory ownership](docs/PUSH-INVENTORY.md).

## Wireless ADB (Wear OS 5+)

1. Connect both devices to a trusted Wi-Fi network. On the watch, enable Developer options, ADB debugging and wireless debugging.
2. Select Wireless ADB in Wearhyst; grant the local-network permission if the phone requests it.
3. On the watch, open **Pair new device**. Enter the displayed IP, **pairing port** and six-digit code.
4. The app attempts to find the paired endpoint. If discovery fails, return to the watch's main wireless-debugging screen and enter its separate **connection port**. The port can change after a disconnect.
5. Reconnect only to the same intended watch, review compatibility, and confirm installations or removals. Disable debugging and revoke the pairing when finished if no longer needed.

## Catalogue and customization

The signed catalogue works offline after download; later catalogue releases do not require new phone or companion APKs. The editor supports native color roles and authored palette choices, not arbitrary recoloring of fixed full-color artwork. Available complication providers depend on the watch, installed apps and permissions. The optional [Wear Runtime](tools/WearRuntime/README.md) countdown is configured on the watch.

See [build instructions](BUILD-CLEAN.md). Physical testing on the target watch is still required; a passing host validator does not prove OEM runtime behavior.

## Optional live data

After confirming the updated Push companion, open Settings → Live watch data.
Enable it for that watch, then grant only the calendar or navigation access
you want. Select the relevant navigator. No additional watch-face install
slots are consumed by the data sources. See [live data](docs/LIVE-DATA.md).
