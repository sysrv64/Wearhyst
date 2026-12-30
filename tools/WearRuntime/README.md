# Wear Runtime

Optional, precompiled Apache-2.0 Wear OS complication provider inside the watch companion, **not** inside generated WFF APKs.

The local countdown provider uses system-updated time-difference text and dynamic ranged values without polling. The owner configures a target locally in the system complication editor. Capability detection reports the actual installed and enabled provider; unsupported capabilities preserve the native WFF/default-empty slot. No executable catalogue content, network permissions or mandatory runtime is introduced.

## Verify

```sh
./gradlew :wear-runtime:testDebugUnitTest
```

Actual chooser, complication rendering, firmware support and power behavior require physical-device verification.

See [provider API, persistence, wire capability and platform references](docs/REFERENCE.md) and [app architecture](../../docs/ARCHITECTURE.md). Authored WFF faces can still work without the optional runtime.


Version 2 adds the bounded phone-live-v1 journey and deadline providers.
They are supplied by the updated watch companion, use numerical snapshots
from the opted-in phone, and invalidate missing or expired data. Read
[the integration and privacy contract](../../docs/LIVE-DATA.md).

Version 3 adds the separately negotiated calendar-window-v2 provider for
bounded numeric calendar event boundaries and native START/END timelines.
