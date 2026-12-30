# Live watch data

Wearhyst's optional live-data feature is disabled by default. It uses the
existing matching-signer Wear OS Data Layer connection to a selected,
confirmed Watch Face Push companion. Watch Face Push installs and manages
resource-only faces; it does **not** transmit arbitrary runtime data into
WFF. The system complication API is the runtime boundary.

## Sources

- **Navigation:** select one navigator and explicitly grant notification
  access in Android settings. The app processes only that package's ongoing
  navigation notification. Determinate progress and explicit countdown
  chronometers are supported when supplied by the navigator. A conservative
  English Google Maps ETA-summary fallback requires an explicit matching
  duration, distance and arrival clock. Unsupported notifications yield no
  data, not a guessed route. ETA-derived elapsed time is an estimate from
  the first observed notification, not geographic position or distance.
- **Calendar:** optionally grant read-calendar access. Query the next timed
  event in visible calendars within 24 hours, excluding all-day, cancelled
  or declined events. With the separately advertised calendar-window-v2
  capability, a second bounded numeric query selects an active event (earliest
  ending if several overlap), or the next visible timed event. This window is
  limited to events up to 24 hours long; at most 512 candidate rows are
  considered and truncated observations are rejected. No event title, location
  or account is requested.
- **Watch:** Journey exposes 0–100 reported or labeled estimated-time
  progress; Deadline exposes actual time remaining to navigation arrival or,
  if that is unavailable, the next timed calendar event. The displayed countdown
  is evaluated by Wear OS; the one-hour gauge is clamped, not repeated.
  Passage, Turnpoint and Pli have dedicated native slots with an empty
  fallback. Other compatible complication slots can opt in. CalendarWindow is
  a separate dedicated RANGED_VALUE source (0–86400 seconds remaining),
  with fixed START/END title and target watch-local HH:mm text. A native timeline
  switches at an event's actual start while the data lease permits. At the
  event end or lease expiry it becomes EMPTY/no data, not a fabricated next
  event. A best-effort boundary refresh runs when the phone process stays
  alive; existing periodic/content-change jobs refresh after process death.
  System clock/time-zone changes request a new local complication reading.
  Navigation and calendar are never implicitly associated.

## Privacy and transport

The original 56-byte WLV1 RPC remains byte-compatible. A separately negotiated
80-byte WLV2 RPC adds only event window lease/start/end. Both use one replay-
and node-checked inbox; a newer V1 packet (including clear) replaces the
previous V2 observation. The phone sends V2 only to its confirmed selected
watch advertising calendar-window-v2. No peer capability or source reading
is persisted by the phone. Both protocols contain only numerical times and progress.
It carries no notification text, address, route geometry, calendar name,
event title, credentials, or arbitrary code. A snapshot replaces the
previous one. It is sent to one explicitly enabled matching-signer phone/watch
connection rather than broadcast through Data Items. Google Play services
may relay the RPC through Google-owned infrastructure. No data is sent
unless the user enables sync and the relevant source access.

The phone does not persist source readings. Its private settings store the
enabled target and source selections. The watch keeps at most one bounded
private numeric snapshot and the sender binding. Disabling sync attempts a
clear RPC; pausing on the watch locally clears its snapshot immediately.
Resetting the phone link on the watch is explicit. Older/replayed,
out-of-window, malformed, differently bound or paused packets are rejected.
Navigation expires after at most three minutes and calendar after at most
twenty minutes; a calendar-window lease also requires the same known watch
boot count and coherent monotonic/wall times. Any reboot/clock inconsistency
invalidates the window rather than renewing it. Wear OS complication valid-time ranges prevent stale
rendering if the phone disconnects. Foreground status is an acknowledgment,
not proof that a navigator has supplied data. Refresh jobs may be delayed by
Android and expired readings stay empty.

No accessibility service, root access, arbitrary notification monitoring
logic, downloaded executable code, or APK rebuild is needed for each update.
The setup guide explains the finite, system-owned installation slots and
the distinction between an APK and live data. Live data does not consume a
separate Watch Face Push slot.

## Verification

The shared codec/model and provider-selection policy have host regression
tests. The physical watch's renderer, Data Layer connection, navigator
notifications, complication chooser, battery consumption and update cadence
must be verified on actual supported devices. No universal navigator
compatibility is claimed.

Official references:
- [Wear OS complication data sources](https://developer.android.com/training/wearables/complications/exposing-data)
- [WFF complication slots](https://developer.android.com/training/wearables/wff/complications)
- [Data Layer overview and security](https://developer.android.com/training/wearables/data/overview)
- [Android Calendar Provider](https://developer.android.com/identity/providers/calendar-provider)
- [Android progress notifications](https://developer.android.com/about/versions/16/features/progress-centric-notifications)

## Waymark: user-attested walking route

The selected navigator and the next calendar appointment are independent observations. They never become a walking route to an appointment merely because the two timestamps coexist. In Live watch data settings, with both opt-ins and a presently confirmed Waymark-capable companion, the manager displays only the future event start/end and a fresh ETA. The user must explicitly attest that **the selected ongoing navigation is a walking route to that exact appointment**. Generic notification fields cannot establish destination or transportation mode. Multiple possible ongoing navigation notifications or tied next-event start times suppress the confirmation. No event titles, destinations, coordinates, route notification contents or IDs are written to disk or sent to the watch.

The consent object is process-local. A selected navigator, its notification revision, arrival, event boundaries, watch target, permissions, or local time-zone/clock change clears the consent. A notification update or calendar content-change event clears it even if timestamps still match. The user must confirm again. App death, watch-loss notification, failed delivery, and explicit Clear do not restore consent automatically. System connection loss can prevent delivery of the clear; the last valid observation has a hard bounded lease. The companion also invalidates its in-memory route lease on a bound peer loss and clock/zone change; after watch process death existing persisted timestamps alone cannot revive a route. Native complication data may be cached by the platform only until its bounded validity endpoint.

The dedicated capability **waymark-route-v2** requires phone-live-v1 and calendar-window-v2. It uses **/wearhyst/live-v2/waymark**, a fixed 96-byte big-endian WLR2 packet. Bytes 4 through 79 preserve the WLV2 numerical fields; two trailing 64-bit values are route expiration and exact event end. WLV1 (56 bytes), WLV2 (80 bytes), their paths, and replay/single-bound-node enforcement are unchanged. The route expiry is no later than either source lease, the selected notification's original freshness limit, actual estimated arrival or event start. Two zeros explicitly clear the association.

WaymarkRouteDataSource is RANGED_VALUE only. It emits the fixed nonlocalized title WM2, min 0, max 1439, value = event minute of day and text = arrival minute of day rounded UP, interpreted in the actual watch-local zone. A route spanning ambiguous local-minute arithmetic or a DST/offset transition produces NoData. There is no distance, bearing, route progress or simulated destination. The daily Waymark fallback is always available.

The source checks validate identity changes, expiry, midnight, DST, malformed wire packets, v1/v2 compatibility and provider eligibility. These checks do not establish physical-device delivery/notification timing; the watch's actual complication editor and OEM handling of invalidation/validity must be tested on hardware.
