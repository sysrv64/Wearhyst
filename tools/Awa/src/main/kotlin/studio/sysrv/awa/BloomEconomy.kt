// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.awa

/**
 * Half-sample only the one-hour, 1.16-second Floret Bloom contour transition. The real clock, hand
 * bearings, steady/AOD shapes and complication data stay untouched. Use the same frame reference
 * for the spark contour math so its radius tracks the displayed contour.
 *
 * Called exclusively after the parent optimizer authenticates the full original native source
 * digest and Awa's bounded customization.
 */
internal object BloomEconomy {
    private const val fullFrame = "clamp(floor([REFERENCE.progress]*48+.5),0,48)"
    private const val halfFrame = "clamp(2*floor([REFERENCE.progress]*24+.5),0,48)"
    private val morph =
        Regex(
            """<PartImage\b[^>]*>\s*<Image resource="bloom_m([0-9]+)_([0-9]+)"\s*(?:/>|></Image>)\s*</PartImage>"""
        )

    fun rewrite(xml: String): String? {
        if (xml.indexOf(fullFrame) < 0 || xml.indexOf(fullFrame) != xml.lastIndexOf(fullFrame))
            return null
        val masks = linkedMapOf<Pair<Int, Int>, String>()
        for (match in morph.findAll(xml)) {
            val hour = match.groupValues[1].toIntOrNull() ?: return null
            val frame = match.groupValues[2].toIntOrNull() ?: return null
            if (hour !in 1..12 || frame !in 1..47 || masks.put(hour to frame, match.value) != null)
                return null
        }
        if (masks.size != 12 * 47) return null
        for (hour in 1..12) for (frame in 1..47) if (hour to frame !in masks) return null

        // Every odd frame is unreachable with halfFrame. Replace its drawable
        // and the matching native crop geometry; the original decision tree
        // remains schema-valid but only 23 intermediate resources per hour
        // can be referenced. Do not delete packaged resources from the signed
        // Android resource table. The device's referenced image bank shrinks;
        // APK byte size may remain unchanged.
        return morph
            .replace(xml) { match ->
                val hour = match.groupValues[1].toInt()
                val frame = match.groupValues[2].toInt()
                val even = if (frame % 2 == 0) frame else (frame + 1).coerceAtMost(46)
                masks.getValue(hour to even)
            }
            .replace(fullFrame, halfFrame)
    }
}
