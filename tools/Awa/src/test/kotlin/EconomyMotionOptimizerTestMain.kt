// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.awa

private fun fixtureSequence(
    prefix: String,
    width: Int,
    count: Int,
    fps: Int,
    thumb: String,
): String = buildString {
    append("<WatchFace><Scene><Group name=\"Active\"><PartAnimatedImage>")
    append("<SequenceImages frameRate=\"$fps\" thumbnail=\"$thumb\">")
    repeat(count) { i ->
        val resource = prefix + i.toString().padStart(width, '0')
        append("<Image resource=\"$resource\"")
        append(if (i % 2 == 0) "/>" else "></Image>")
    }
    append("</SequenceImages></PartAnimatedImage></Group></Scene></WatchFace>")
}

private fun glowFixture(): String = buildString {
    append("<WatchFace><Scene><Group name=\"Active\">")
    repeat(7) { reed ->
        append("<Group name=\"Reed_$reed\"><Group name=\"Major\"/><Group name=\"Minor\"/>")
        append("<Group name=\"Glow\"><Group name=\"Curved\">")
        repeat(16) { i ->
            val cap = if (i == 0 || i == 15) "BUTT" else "SQUARE"
            append("<PartDraw name=\"Segment_$i\"><Line>")
            for ((axis, target, vertex) in
                listOf(
                    Triple("x", "startX", i),
                    Triple("y", "startY", i),
                    Triple("x", "endX", i + 1),
                    Triple("y", "endY", i + 1),
                )) {
                append("<Transform target=\"$target\" value=\"[REFERENCE.lr$reed$axis$vertex]\"/>")
            }
            append("<Stroke cap=\"$cap\"/></Line></PartDraw>")
        }
        append("</Group></Group></Group>")
    }
    append("</Group><Group name=\"Ambient\"><PartDraw/></Group></Scene></WatchFace>")
}

private fun batteryInterval(lo: Int, hi: Int) =
    "([BATTERY_PERCENT] &gt;= $lo &amp;&amp; [BATTERY_PERCENT] " +
        (if (hi == 100) "&lt;= $hi)" else "&lt; $hi)")

private fun overtoneFixture(): String = buildString {
    append("<WatchFace><Scene><Group name=\"Active\">")
    for (palette in 0 until 5) {
        append("<Group name=\"CompactedPoseBank_$palette\">")
        for (sample in 0..10) {
            val level = sample * 10
            val original =
                when (sample) {
                    0 -> batteryInterval(0, 10)
                    10 -> batteryInterval(90, 100)
                    else ->
                        batteryInterval(level - 10, level) +
                            " || " +
                            batteryInterval(level, level + 10)
                }
            append(
                "<Condition><Expressions><Expression name=\"battery_$sample\">$original</Expression></Expressions>"
            )
            append(
                "<Compare expression=\"battery_$sample\"><Group name=\"PoseBattery_${sample}_$palette\">"
            )
            repeat(13) {
                append("<Transform target=\"x\" value=\"[BATTERY_PERCENT]\"/>")
                val value =
                    if (sample == 0) "[SECOND_MILLISECOND]"
                    else "[BATTERY_PERCENT]*[SECOND_MILLISECOND]"
                append("<Transform target=\"alpha\" value=\"$value\"/>")
            }
            append("</Group></Compare></Condition>")
        }
        append("</Group>")
    }
    append("</Group><Group name=\"Ambient\"/></Scene></WatchFace>")
}

fun main() {
    check(!EconomyMotionOptimizer.supports("passage", 4)) // live data scene contains no gait frames
    check(!EconomyMotionOptimizer.supports("turnpoint", 4))
    check(!EconomyMotionOptimizer.supports("pli", 4))
    val rules =
        listOf(
            Triple("downlink", fixtureSequence("orbit_", 3, 96, 4, "orbit_009"), 48),
        )
    for ((face, xml, count) in rules) {
        val optimized = checkNotNull(EconomyMotionOptimizer.rewriteVerified(xml, face))
        val frames = Regex("<Image resource=\"[^\"]+\"").findAll(optimized).count()
        check(frames == count)
        check("frameRate=\"${if (face == "downlink") 2 else 4}\"" in optimized)
        check(
            EconomyMotionOptimizer.rewriteVerified(
                xml.replaceFirst("resource=", "unknown="),
                face,
            ) == null
        )
        check(EconomyMotionOptimizer.rewriteVerified(optimized, face) == null)
        val raw = xml.encodeToByteArray()
        check(EconomyMotionOptimizer.optimize(raw, raw, face, 4, false) === raw)
        check(EconomyMotionOptimizer.optimize(raw, raw, face, 4, true) === raw) // untrusted hash
        check(EconomyMotionOptimizer.optimize(raw, raw, face, 3, true) === raw)
    }

    val overlay =
        """<PartDraw x="0" y="0" width="480" height="208" alpha="41">
        <Rectangle x="0" y="0" width="480" height="208">
        <Fill color="#FFFFFFFF"><LinearGradient startX="198">
        <Transform target="startX" value="[SECOND_MILLISECOND]+[SECOND_MILLISECOND]"/>
        <Transform target="endX" value="[SECOND_MILLISECOND]+[SECOND_MILLISECOND]"/>
        </LinearGradient></Fill></Rectangle></PartDraw>"""
    val mainSweep = """<Transform target="x" value="[SECOND_MILLISECOND]"/>"""
    val active = "<Group name=\"Active\">" + overlay.repeat(5) + mainSweep + "</Group>"
    val ambient = "<Group name=\"Ambient\"><Text/> </Group>"
    val xml = "<WatchFace><Scene>$active$ambient</Scene></WatchFace>"
    val crosslight = checkNotNull(EconomyMotionOptimizer.rewriteVerified(xml, "crosslight"))
    check(overlay !in crosslight && mainSweep in crosslight && ambient in crosslight)
    check(
        EconomyMotionOptimizer.rewriteVerified(
            xml.replaceFirst("alpha=\"41\"", "alpha=\"42\""),
            "crosslight",
        ) == null
    )

    val pluck = glowFixture()
    val sampled = checkNotNull(EconomyMotionOptimizer.rewriteVerified(pluck, "pluck"))
    check(Regex("<PartDraw name=\"Segment_").findAll(sampled).count() == 56)
    check(Regex("<Group name=\"Major\"/>").findAll(sampled).count() == 7)
    check(Regex("<Group name=\"Minor\"/>").findAll(sampled).count() == 7)
    check("[REFERENCE.lr6x16]" in sampled && "[REFERENCE.lr6x15]" !in sampled)
    check("<Group name=\"Ambient\"><PartDraw/></Group>" in sampled)
    check(
        EconomyMotionOptimizer.rewriteVerified(
            pluck.replaceFirst("[REFERENCE.lr0x1]", "0"),
            "pluck",
        ) == null
    )
    check(EconomyMotionOptimizer.rewriteVerified(pluck, "unknown") == null)
    val overtone = overtoneFixture()
    val poses = checkNotNull(EconomyMotionOptimizer.rewriteVerified(overtone, "overtone"))
    check("name=\"battery_5\">${batteryInterval(45, 55)}" in poses)
    check("name=\"battery_10\">${batteryInterval(95, 100)}" in poses)
    check(
        Regex("target=\"x\" value=\"\\[BATTERY_PERCENT\\]\"").findAll(poses).count() == 5 * 11 * 13
    )
    check("target=\"alpha\" value=\"50*[SECOND_MILLISECOND]\"" in poses)
    check("target=\"alpha\" value=\"[BATTERY_PERCENT]" !in poses)
    check(
        EconomyMotionOptimizer.rewriteVerified(
            overtone.replaceFirst("CompactedPoseBank_0", "Unknown"),
            "overtone",
        ) == null
    )
    // Nearest authored level never differs by more than five percentage points
    // and has an unambiguous 10% boundary on the exact integer device reading.
    for (percentage in 0..100) {
        val selected =
            (0..10).filter { sample ->
                percentage >= (sample * 10 - 5).coerceAtLeast(0) &&
                    (sample == 10 || percentage < sample * 10 + 5)
            }
        check(selected.size == 1 && kotlin.math.abs(selected.single() * 10 - percentage) <= 5)
    }
    val bloom = buildString {
        append("<WatchFace><Scene><Group name=\"Active\">")
        append("<Transform value=\"clamp(floor([REFERENCE.progress]*48+.5),0,48)\"/>")
        for (hour in 1..12) for (frame in 1..47) append(
            "<PartImage x=\"$frame\"><Image resource=\"bloom_m${hour}_$frame\"/></PartImage>"
        )
        append("</Group><Group name=\"Ambient\"/></Scene></WatchFace>")
    }
    val halfBloom = checkNotNull(EconomyMotionOptimizer.rewriteVerified(bloom, "floret-bloom"))
    check("clamp(2*floor([REFERENCE.progress]*24+.5),0,48)" in halfBloom)
    check(
        Regex("resource=\"bloom_m[0-9]+_[0-9]+\"")
            .findAll(halfBloom)
            .map { it.value }
            .toSet()
            .size == 276
    )
    check("<PartImage x=\"2\"><Image resource=\"bloom_m1_2\"/></PartImage>" in halfBloom)
    check(EconomyMotionOptimizer.rewriteVerified(halfBloom, "floret-bloom") == null)
    check(
        EconomyMotionOptimizer.rewriteVerified(
            bloom.replaceFirst("bloom_m1_1", "unknown"),
            "floret-bloom",
        ) == null
    )
    println(
        "PASS Economy: loop duration, structural guard, active-only fold, glow endpoints, OFF and unknown no-op"
    )
}
