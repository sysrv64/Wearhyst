# Wear Runtime

Apache-2.0 reusable, precompiled companion runtime. Watch Face Format packages remain declarative resource-only packages; this module is compiled and signed in the existing watch companion, **not** in an Awa-generated WFF APK.

## Version 1
`local-countdown-v1` is a local, no-permission complication provider. It offers:
- `SHORT_TEXT`: native Wear OS `TimeDifferenceComplicationText` with minute resolution, no polling.
- `RANGED_VALUE`: native dynamic platform time, signed duration remaining divided by original duration, clamped to 0–100; the system evaluates the expression. No static, stale live gauge is generated. Unsupported dynamic values invalidate rather than invent a reading.
- A localized date/time editor on the watch. Configuration is opt-in. Choose a date/time 1 minute–30 days in the future in the system watch face complication picker. Tap an already configured complication to edit it. Absolute instant survives timezone changes; skipped/ambiguous local times are explicitly rejected. Expiry clamps to zero.
- Fixed versioned registry, bounded private persistence by OS complication instance ID (the face+slot tuple). Expired inactive records can be reclaimed when 512 slots are reached. Configuration is never imported from the catalogue.
- No permissions requested; service binding is restricted to the Wear OS complication system. The exported chooser activity validates trusted for-result caller, provider and supported type. The tap activity is private and receives an immutable pending intent. No remote data, alarm, worker, wake lock, downloaded executable, or arbitrary expression evaluator.

## Local countdown capability and WFF integration
Watch companion status advertises the integer `WearRuntimeRegistry.VERSION` and the live capability list `RuntimeAvailability.capabilities(context)`. The local countdown uses its fixed registry component (component name `studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.CountdownDataSource`). Capability detection checks watch hardware, enabled application/service, expected exported service and protected binding permission; it does not prove the user has configured a slot. A phone lacking the advertised capability should preserve the original native/default-empty WFF provider. Runtime-aware compilation may explicitly select this allowlisted component only when supported, with existing system fallback retained. Never make it a global mandatory default; users must configure a target locally in the system chooser. Do not auto-download, compile or execute third-party Kotlin or DEX on a watch.

## Version 2: phone live data

The separate phone-live-v1 capability is reported only when both manifest
services are installed and enabled. Journey accepts reported navigation
progress or explicitly labeled estimated elapsed travel time; Deadline uses
arrival or the next timed calendar event. The phone chooses and authorizes
its target, and the watch binds the first useful matching-signature RPC to
that phone. The wire format, size, expiry, privacy controls and limitations
are described in [Live data](../../../docs/LIVE-DATA.md). The original local
countdown remains available as a separate provider; it is not forced on
live-data faces.

Keep existing native WFF expressions wherever they suffice.

## Build
Library included as `:wear-runtime`. AndroidX Watchface complications data source 1.3.0 and ProtoLayout expression 1.0.0. API 34 minimum for dynamic-value support; actual watch app has its own minimum SDK. Gradle host check: `./gradlew :wear-runtime:testDebugUnitTest`. Model self-test also runs with plain Kotlin 2.5.0 and JDK 21 (Countdown.kt, WearRuntimeRegistry.kt, LiveWire.kt and RuntimeSelfTest.kt).

Official references:
- https://developer.android.com/reference/kotlin/androidx/wear/watchface/complications/datasource/ComplicationDataSourceService
- https://developer.android.com/reference/kotlin/androidx/wear/watchface/complications/data/TimeDifferenceComplicationText
- https://developer.android.com/reference/kotlin/androidx/wear/watchface/complications/data/RangedValueComplicationData
- https://developer.android.com/reference/androidx/wear/protolayout/expression/DynamicBuilders.DynamicInstant
- https://developer.android.com/jetpack/androidx/releases/wear-watchface

Physical watch verification is still required for system chooser behavior, round-screen Date/TimePicker rendering, WFF renderer support of dynamic ranged values, ambient throttling, watch firmware behavior and actual power impact. There is no device-test claim.

The optional calendar-window-v2 capability requires the installed, enabled,
binding-permission-protected CalendarWindowDataSource and known watch boot
count, as well as the legacy phone-live-v1 pair. This provider exposes only
RANGED_VALUE (0–86400 seconds remaining; fixed START/END title; watch-local HH:mm target text) for authored
`live_calendar_window` semantic slots with EMPTY fallback. It uses native
time validity and timeline entries, cannot read arbitrary calendar fields
on the watch, and does not infer route/event associations. See [live data](../../../docs/LIVE-DATA.md).
