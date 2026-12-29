# Economy build (opt-in)

Economy build is off by default. It is applied only during generation of a
watch-face APK from an authenticated catalogue. It never rewrites a catalogue
or installed watch face in place. A user reapplies/reinstalls the selected face
to choose a different build mode.

Economy suppresses Smooth Motion for the current build, without erasing the
saved Smooth Motion preference. Changing either preference invalidates
prepared/resumable build artifacts and pending reinstall tokens; a running
installation cannot change mode underneath its identity checks.

The optimizer is deliberately restricted to reviewed native WFF4/5 source
digests and structural preconditions. Unknown faces, changed layouts,
unsupported profiles and unexpected structures are left alone. WFF2/3 are
not given lossy transformations. No external code, GPS permissions or runtime
service changes are required.

| Native face | Economy change |
|---|---|
| Floret Bloom | 48 contour intervals reduced to 24 during the 1.16 s flower transition; exact steady/AOD masks, continuous hands and spark bearing retained |
| Downlink | Decorative satellite sequence 96 frames at 4/s to 48 at 2/s; 24 s loop duration retained |
| Passage | Walking ornament 16 frames at 8/s to 8 at 4/s; route progress and 2 s loop retained |
| Pluck | Translucent duplicate glow polyline uses 8 rather than 16 segments; actual reed/clock geometry remains native |
| Crosslight | Remove the single weak active upper-gradient overlay for each authored palette; core pendulum sweep and geometry retained |
| Overtone | Decorative ribbon selects nearest battery texture sample and preserves continuous phase interpolation; actual battery data and time retained |

Official WFF SequenceImages uses frame count and frame rate to determine
playback duration (see
https://developer.android.com/reference/wear-os/wff/group/part/animated-image/sequence-image).
The system may still limit delivered frame rate. The mode does not set or
claim a specific hardware FPS.

In a reviewed Economy verification run, the official host memory evaluator for Floret Bloom on the same underlying
linked resource table and original versus Economy XML estimated active memory
at 95,263,040 versus 49,409,940 bytes; ambient remained 810,000 bytes.
The referenced intermediate texture bank reduces 564 to 276 unique masks.
All 26 matched Verity host renders passed; steady active and AOD pixels are
identical, sampled transient worst mean RGB difference 0.551/255 and worst
area with >16 channel delta 0.907%. It is an optional mild sampling change,
not proof of device power draw.

The signed resource table includes original resources; unused assets are not
stripped without rebuilding the resource table, so APK size is not guaranteed
to shrink. Memory evaluator and host geometry measurements are not physical
GPU, frame-time, thermal or battery tests.

## Historical signed WFF4 host memory estimates

| Face | Standard active bytes | Economy active bytes |
|---|---:|---:|
| Floret Bloom | 95,263,040 | 49,409,940 |
| Downlink | 39,566,424 | 25,308,504 |
| Passage | 12,379,788 | 11,855,500 |
| Crosslight | 52,547,196 | 52,547,196 |
| Overtone | 89,634,308 | 89,634,308 |
| Pluck | 4,572,480 | 4,572,480 |

All six ambient estimates remained 810,000 bytes. The three unchanged
memory rows reduce decorative scene work rather than decoded image capacity.
In that verification run, all twelve signed WFF4/5 Economy APKs completed the official schema, memory,
Watch Face Push, package signature, alignment and pipeline receipt checks
without errors, warnings or blocked findings. The tests included Economy
overriding a simultaneously requested Smooth Motion policy. These are
host measurements; installed hardware power/FPS are not yet measured.
