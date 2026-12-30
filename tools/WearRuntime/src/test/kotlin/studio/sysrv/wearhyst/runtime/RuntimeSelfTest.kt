// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst.runtime

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

fun main() {
    var tests = 0
    fun verify(test: Boolean, label: String) {
        check(test) { label }
        tests++
    }
    val s = Instant.parse("2026-12-28T09:15:00Z")
    val day = 24 * 3600L
    val countdown = checkNotNull(Countdown.create(s, s.plusSeconds(day)))
    verify(countdown.remainingSeconds(s) == day, "initial full")
    verify(countdown.remainingPercent(s) == 100f, "initial percent")
    verify(countdown.remainingSeconds(s.plusSeconds(day / 2)) == day / 2, "half remaining")
    verify(countdown.remainingPercent(s.plusSeconds(day / 2)) == 50f, "half percentage")
    verify(countdown.remainingPercent(s.minusSeconds(day)) == 100f, "clock set back clamps")
    verify(countdown.remainingPercent(s.plusSeconds(day)) == 0f, "target reached")
    verify(countdown.remainingPercent(s.plusSeconds(day * 100)) == 0f, "expired remains zero")
    verify(countdown.remainingSeconds(Instant.MIN) == day, "extreme past bounded")
    verify(countdown.remainingSeconds(Instant.MAX) == 0L, "extreme future bounded")
    verify(Countdown.create(s, s.minusSeconds(1)) == null, "past event rejected")
    verify(Countdown.create(s, s.plusSeconds(59)) == null, "under a minute rejected")
    verify(Countdown.create(s, s.plusSeconds(60)) != null, "minimum accepted")
    verify(Countdown.create(s, s.plusSeconds(30 * day)) != null, "maximum accepted")
    verify(Countdown.create(s, s.plusSeconds(30 * day + 1)) == null, "excessive duration rejected")
    verify(
        Countdown.create(Instant.MIN, Instant.MIN.plusSeconds(day)) == null,
        "invalid prior epoch",
    )
    verify(
        Countdown.create(Instant.MAX.minusSeconds(day), Instant.MAX) == null,
        "invalid future epoch",
    )
    verify(
        Countdown.decode(countdown.encode())?.encode() == countdown.encode(),
        "versioned persistence round trip",
    )
    for (bad in
        listOf(
            null,
            "",
            "2:123:456",
            "1:9223372036854775807:0",
            "1:0:0",
            "1:1:2:3",
            "1:" + "9".repeat(1000),
            "1:nan:0",
            "1:1798449300:1798449301",
        )) {
        verify(Countdown.decode(bad) == null, "invalid storage rejected")
    }
    val zone = ZoneId.of("Europe/Berlin")
    verify(
        Countdown.resolveLocal(LocalDateTime.parse("2026-03-29T02:30:00"), zone) == null,
        "DST gap",
    )
    verify(
        Countdown.resolveLocal(LocalDateTime.parse("2026-10-25T02:30:00"), zone) == null,
        "DST overlap",
    )
    verify(
        Countdown.resolveLocal(LocalDateTime.parse("2026-12-28T10:15:00"), zone) == s,
        "normal local event",
    )
    // IANA rules may differ on an older JDK/firmware; the model intentionally
    // uses the device's current zone database instead of embedding political offsets.
    val almaty = ZoneId.of("Asia/Almaty")
    val deviceLocal = LocalDateTime.ofInstant(s, almaty)
    verify(Countdown.resolveLocal(deviceLocal, almaty) == s, "absolute instant stable across zones")
    verify(
        Countdown.resolveLocal(
            LocalDateTime.parse("2026-12-28T14:15:00"),
            java.time.ZoneOffset.ofHours(5),
        ) == s,
        "explicit UTC+5 local time maps to the absolute instant",
    )
    verify(
        WearRuntimeRegistry.capabilities
            .single { it.id == WearRuntimeRegistry.CAPABILITY_ID }
            .types == WearRuntimeRegistry.DataType.entries.toSet(),
        "only implemented types advertised",
    )
    verify(
        WearRuntimeRegistry.capabilities
            .single { it.id == WearRuntimeRegistry.CAPABILITY_ID }
            .component == "studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.CountdownDataSource",
        "allowlisted provider",
    )
    verify(
        WearRuntimeRegistry.capabilities
            .filter { it.id == "phone-live-v1" }
            .map { it.component }
            .toSet() ==
            setOf(
                "studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.JourneyDataSource",
                "studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.DeadlineDataSource",
            ),
        "fixed live providers",
    )
    verify(
        WearRuntimeRegistry.capabilities
            .single { it.id == "calendar-window-v2" }
            .let {
                it.component ==
                    "studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.CalendarWindowDataSource" &&
                    it.types == setOf(WearRuntimeRegistry.DataType.RANGED_VALUE)
            },
        "calendar window fixed ranged capability",
    )
    verify(
        WearRuntimeRegistry.capabilities
            .single { it.id == "waymark-route-v2" }
            .let {
                it.component ==
                    "studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.WaymarkRouteDataSource" &&
                    it.types == setOf(WearRuntimeRegistry.DataType.RANGED_VALUE)
            },
        "Waymark fixed ranged capability",
    )
    // Exhaustively test integral time values over shortest timer + sampled longest timer range.
    val short = checkNotNull(Countdown.create(s, s.plusSeconds(60)))
    var previous = 100f
    for (elapsed in -2L..62L) {
        val expected = (100.0 * (60 - elapsed).coerceIn(0, 60) / 60).toFloat()
        val actual = short.remainingPercent(s.plusSeconds(elapsed))
        verify(
            actual == expected && actual <= previous && actual in 0f..100f,
            "short range monotonic",
        )
        previous = actual
    }
    val long = checkNotNull(Countdown.create(s, s.plusSeconds(30 * day)))
    previous = 100f
    for (elapsed in 0..30 * day step 60) {
        val actual = long.remainingPercent(s.plusSeconds(elapsed))
        verify(actual <= previous && actual in 0f..100f, "long range monotonic")
        previous = actual
    }
    println("Wear Runtime host self-test: $tests assertions passed")
}
