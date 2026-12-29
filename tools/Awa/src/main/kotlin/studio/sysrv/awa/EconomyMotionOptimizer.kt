// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.awa

import java.security.MessageDigest

/**
 * Optional build-time decorative workload reduction, never a timekeeping rewrite. Only audited
 * authenticated native profiles are eligible; unknown bytes and unexpected customized geometry are
 * returned unchanged. Catalogue assets are never mutated.
 *
 * No change to the device's requested frame rate, and no battery/FPS guarantee.
 */
internal object EconomyMotionOptimizer {
    private val sourceHashes =
        mapOf(
            "downlink" to "7ae466778567772615fcd2ebaabd977eba547b098aafa39c6db7a3cadeb9f18f",
            "crosslight" to "5e96a2ecdd5c15a5868349a47c53693842c781c0d83c28f44cfeab4f8f8d2423",
            "pluck" to "cf74eb2b5e5dfdf9526dac0623d57d1abe065313dbcdb4faba267aebd6657155",
            "overtone" to "3a48fcee1895de3fa71dbfa3f7be68ebf35831b0892e3bb964062d6c3f6fe362",
            "floret-bloom" to "0f315b43f9da4be6939a440abc2fcfda2175058216c3fcb136624a9817ec5215",
        )

    private fun sha(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            "%02x".format(it.toInt() and 255)
        }

    fun supports(faceId: String, wff: Int) = wff in 4..5 && faceId in sourceHashes

    fun optimize(
        originalLowered: ByteArray,
        customized: ByteArray,
        faceId: String,
        wff: Int,
        enabled: Boolean,
    ): ByteArray {
        if (!enabled || !supports(faceId, wff)) return customized
        if (sourceHashes[faceId] != sha(originalLowered)) return customized
        // The customized tree has been produced by Awa's trusted, bounded writer;
        // verify each exact pattern again instead of re-parsing/re-serializing all XML.
        val result = rewriteVerified(customized.decodeToString(), faceId) ?: return customized
        return result.encodeToByteArray()
    }

    // Tests exercise the small structural contracts independently of a signed
    // catalogue. Production must always enter through optimize() above.
    internal fun rewriteVerified(xml: String, faceId: String): String? =
        when (faceId) {
            "downlink" -> subsampleSequence(xml, "orbit_", 3, 96, 4, "orbit_009")
            "crosslight" -> crosslight(xml)
            "pluck" -> pluck(xml)
            "overtone" -> overtone(xml)
            "floret-bloom" -> BloomEconomy.rewrite(xml)
            else -> null
        }

    private val sequence =
        Regex("<SequenceImages[^>]*>[^<]*(?:<Image[^>]*>(?:</Image>)?[^<]*)+</SequenceImages>")
    private val image = Regex("<Image resource=\"([a-z0-9_]+)\"\\s*(?:/>|></Image>)")

    /**
     * The orbiting satellite is artistic. Keeping alternate frames at half the authored cadence preserves loop
     * duration, phase origin and playback control.
     */
    private fun subsampleSequence(
        xml: String,
        prefix: String,
        digits: Int,
        frameCount: Int,
        frameRate: Int,
        thumbnail: String,
    ): String? {
        if (xml.indexOf("<SequenceImages") != xml.lastIndexOf("<SequenceImages")) return null
        val match = sequence.find(xml) ?: return null
        val block = match.value
        val open = "<SequenceImages frameRate=\"$frameRate\" thumbnail=\"$thumbnail\">"
        if (!block.startsWith(open)) return null
        val frames = image.findAll(block).toList()
        if (frames.size != frameCount) return null
        val body = block.removePrefix(open).removeSuffix("</SequenceImages>")
        if (image.replace(body, "").isNotBlank()) return null
        for ((i, frame) in frames.withIndex()) {
            if (frame.groupValues[1] != prefix + i.toString().padStart(digits, '0')) return null
        }
        val replacement = buildString {
            append(open.replace("frameRate=\"$frameRate\"", "frameRate=\"${frameRate / 2}\""))
            frames.filterIndexed { i, _ -> i % 2 == 0 }.forEach { append(it.value) }
            append("</SequenceImages>")
        }
        return xml.replaceRange(match.range, replacement)
    }

    private fun occurrences(text: String, needle: String): Int {
        var count = 0
        var start = 0
        while (true) {
            val offset = text.indexOf(needle, start)
            if (offset < 0) return count
            count++
            start = offset + needle.length
        }
    }

    private val groupTag = Regex("</?Group\\b[^>]*>")

    private fun groupEnd(xml: String, start: Int): Int? {
        var depth = 0
        for (match in groupTag.findAll(xml, start)) {
            if (match.range.first == start && match.value.startsWith("</")) return null
            if (match.value.startsWith("</")) depth-- else if (!match.value.endsWith("/>")) depth++
            if (depth == 0) return match.range.last + 1
        }
        return null
    }

    private val topGradient =
        Regex(
            "(?s)<PartDraw x=\"0\" y=\"0\" width=\"480\" height=\"208\" alpha=\"41\">.*?</PartDraw>"
        )

    private fun crosslight(xml: String): String? {
        val start = xml.indexOf("<Group name=\"Active\"")
        if (start == -1) return null
        val end = groupEnd(xml, start) ?: return null
        val active = xml.substring(start, end)
        val gradients = topGradient.findAll(active).toList()
        if (gradients.size != 5 || topGradient.findAll(xml).count() != 5) return null
        // Keep the complete continuous folded-glass sweep, crossing edges and
        // radial highlights. Remove only the very weak (alpha 41) upper-strip
        // gradient overlay, one fewer large-area draw in the selected palette.
        for (match in gradients) {
            val block = match.value
            if (
                occurrences(block, "<LinearGradient ") != 1 ||
                    occurrences(block, "<Transform ") != 2 ||
                    occurrences(block, "[SECOND_MILLISECOND]") != 4 ||
                    occurrences(block, "target=\"startX\"") != 1 ||
                    occurrences(block, "target=\"endX\"") != 1 ||
                    occurrences(
                        block,
                        "<Rectangle x=\"0\" y=\"0\" width=\"480\" height=\"208\">",
                    ) != 1 ||
                    occurrences(block, "<Fill color=\"#FFFFFFFF\">") != 1
            )
                return null
        }
        return xml.replaceRange(start, end, topGradient.replace(active, ""))
    }

    private val poseAlpha = Regex("<Transform target=\"alpha\" value=\"[^\"]*\"[^>]*>")
    private val batteryToken = "[BATTERY_PERCENT]"

    private fun batteryInterval(lo: Int, hi: Int) =
        "($batteryToken &gt;= $lo &amp;&amp; $batteryToken " +
            (if (hi == 100) "&lt;= $hi)" else "&lt; $hi)")

    private fun overtone(xml: String): String? {
        // 5 authored palette banks × 11 battery poses. Exactly one nearest
        // battery pose stays visible, with both continuous phase blends intact.
        // All translations, explicit battery indicator and time remain live.
        if (
            occurrences(xml, "<Group name=\"CompactedPoseBank_") != 5 ||
                occurrences(xml, "<Group name=\"PoseBattery_") != 55
        )
            return null
        val out = StringBuilder(xml.length)
        var cursor = 0
        for (palette in 0 until 5) {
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
                val selection = "<Expression name=\"battery_$sample\">$original</Expression>"
                val start = xml.indexOf(selection, cursor)
                if (start < 0) return null
                val groupStart =
                    xml.indexOf("<Group name=\"PoseBattery_${sample}_$palette\"", start)
                if (groupStart !in start until start + selection.length + 300) return null
                val end = groupEnd(xml, groupStart) ?: return null
                val group = xml.substring(groupStart, end)
                val alpha = poseAlpha.findAll(group).toList()
                if (
                    alpha.size != 13 ||
                        alpha.count { batteryToken in it.value } != if (sample == 0) 0 else 13
                )
                    return null
                val nearest =
                    batteryInterval((level - 5).coerceAtLeast(0), (level + 5).coerceAtMost(100))
                out.append(xml, cursor, start)
                out.append(selection.replace(original, nearest))
                out.append(xml, start + selection.length, groupStart)
                // Evaluate only the battery interpolation weights at the
                // selected authored battery sample. Keep phase fractions live.
                out.append(poseAlpha.replace(group) { it.value.replace(batteryToken, "$level") })
                cursor = end
            }
        }
        out.append(xml, cursor, xml.length)
        return out.toString()
    }

    private val segment = Regex("(?s)<PartDraw name=\"Segment_(\\d+)\"[^>]*>.*?</PartDraw>")

    private fun pluck(xml: String): String? {
        // Keep all 16 segments in the actual Major/Minor reed geometry; only
        // the wider translucent Glow duplicates get an 8-segment polyline.
        // Its release, force, opacity, endpoints, time and calendar are untouched.
        val out = StringBuilder(xml.length)
        var cursor = 0
        for (reed in 0 until 7) {
            val glow = xml.indexOf("<Group name=\"Glow\"", cursor)
            if (glow < 0) return null
            val glowEnd = groupEnd(xml, glow) ?: return null
            val curvedStart = xml.indexOf("<Group name=\"Curved\"", glow)
            if (curvedStart !in glow until glowEnd) return null
            val curvedEnd = groupEnd(xml, curvedStart) ?: return null
            if (curvedEnd > glowEnd) return null
            val curved = xml.substring(curvedStart, curvedEnd)
            val segments = segment.findAll(curved).toList()
            if (segments.size != 16) return null
            for ((i, s) in segments.withIndex()) {
                if (s.groupValues[1] != i.toString()) return null
                for ((axis, target, vertex) in
                    listOf(
                        Triple("x", "startX", i),
                        Triple("y", "startY", i),
                        Triple("x", "endX", i + 1),
                        Triple("y", "endY", i + 1),
                    )) {
                    val exact = "target=\"$target\" value=\"[REFERENCE.lr$reed$axis$vertex]\""
                    if (occurrences(s.value, exact) != 1) return null
                }
                val cap = if (i == 0 || i == 15) "BUTT" else "SQUARE"
                if (occurrences(s.value, "cap=\"$cap\"") != 1) return null
            }
            out.append(xml, cursor, curvedStart + segments.first().range.first)
            for (i in 0 until 16 step 2) {
                val merged =
                    segments[i]
                        .value
                        .replace(
                            "target=\"endX\" value=\"[REFERENCE.lr${reed}x${i + 1}]\"",
                            "target=\"endX\" value=\"[REFERENCE.lr${reed}x${i + 2}]\"",
                        )
                        .replace(
                            "target=\"endY\" value=\"[REFERENCE.lr${reed}y${i + 1}]\"",
                            "target=\"endY\" value=\"[REFERENCE.lr${reed}y${i + 2}]\"",
                        )
                        .let { if (i == 14) it.replace("cap=\"SQUARE\"", "cap=\"BUTT\"") else it }
                out.append(merged)
            }
            cursor = curvedStart + segments.last().range.last + 1
        }
        if (xml.indexOf("<Group name=\"Glow\"", cursor) >= 0) return null
        out.append(xml, cursor, xml.length)
        return out.toString()
    }
}
