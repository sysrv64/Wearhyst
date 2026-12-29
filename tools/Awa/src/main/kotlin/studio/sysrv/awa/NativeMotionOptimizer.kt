// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.awa

import java.security.MessageDigest

/**
 * Exact, source-bound reductions after FaceCustomization and before packaging. No generic
 * expression rewrite, no change to timing sources that drive authored motion, no change to the
 * signed catalogue. Unknown source/profile is a no-op. Structural reductions are limited to
 * original native XML profiles.
 */
internal object NativeMotionOptimizer {
    // Revision 12 added three palette options per face, with identical previous options
    // and identical non-configuration XML. Retain the original audited source digests.
    private val supported =
        mapOf(
            "hopper" to setOf(
                "22f02f321eeaa1ff533eb587addb1267fc0c0aafeda111be382e7ca6757df708",
                "27c7d2d1c7cce445a4b944cefe7fed906b5feded05a8eb567cb97fd622d79123",
            ),
            "pluck" to setOf(
                "7f9e7ed5b7eb93864fa3403f2f56f3d1e66acf4eacac818f58ed2101e3946f79",
                "cf74eb2b5e5dfdf9526dac0623d57d1abe065313dbcdb4faba267aebd6657155",
            ),
        )

    private fun sha(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            "%02x".format(it.toInt() and 255)
        }

    fun optimize(
        originalLowered: ByteArray,
        customized: ByteArray,
        faceId: String,
        wff: Int,
    ): ByteArray {
        if (wff !in 4..5) return customized
        val expected = supported[faceId] ?: return customized
        if (sha(originalLowered) !in expected) return customized
        // The original was verified against signed profile bytes before editing;
        // the customized tree comes only from the trusted Awa streaming writer.
        val text = customized.decodeToString()
        val output =
            when (faceId) {
                "pluck" -> pluck(text)
                "hopper" -> hopper(text)
                else -> null
            } ?: return customized
        return output.encodeToByteArray()
    }

    private fun pluck(xml: String): String? {
        val old = "floor([REFERENCE.lsec])"
        // lsec is [SECOND]+[MILLISECOND]/1000 (0<=MILLISECOND<1000).
        // Integer index/visibility/length computations can use SECOND directly.
        if (
            xml.windowedCount(old) != 134 ||
                xml.windowedCount("value=\"[SECOND]+[MILLISECOND]/1000\"") != 1
        )
            return null
        return xml.replace(old, "[SECOND]")
    }

    private fun String.windowedCount(part: String): Int {
        var n = 0
        var i = 0
        while (true) {
            val j = indexOf(part, i)
            if (j < 0) return n
            n++
            i = j + part.length
        }
    }

    // Normalize only short, source-bound conditional blocks. Awa's XML writer
    // changes empty elements from self-closing to explicit open/close tags.
    private val whitespace = Regex(">\\s+<")
    private val ending = Regex("\\s*/>")
    private val emptyLeaf = Regex("<(Fill|Transform)([^<>]*)></\\1>")

    private fun normalizedBlock(value: String) =
        emptyLeaf.replace(ending.replace(whitespace.replace(value, "><"), "/>")) {
            "<" + it.groupValues[1] + it.groupValues[2] + "/>"
        }

    private fun expectedBlock(j: Int): String {
        val y = "[REFERENCE.hop_y$j]"
        val x = "[REFERENCE.hop_x$j]"
        return buildString {
            append("<Condition><Expressions>")
            append("<Expression name=\"supply\">$y&lt;-46</Expression>")
            append("<Expression name=\"transit\">$y&gt;=-46&amp;&amp;$y&lt;50</Expression>")
            append("<Expression name=\"arrived\">$y&gt;=50</Expression></Expressions>")
            for ((branch, role) in listOf("supply" to 4, "transit" to 1, "arrived" to 0)) {
                append(
                    "<Compare expression=\"$branch\"><PartDraw x=\"0\" y=\"0\" width=\"480\" height=\"480\">"
                )
                append("<Ellipse x=\"230.4\" y=\"230.4\" width=\"19.2\" height=\"19.2\">")
                append("<Fill color=\"[CONFIGURATION.palette.$role]\"/>")
                append("<Transform target=\"x\" value=\"230.4+$x\"/>")
                append("<Transform target=\"y\" value=\"230.4+$y*(1-2*([MINUTE]%2))\"/>")
                append("</Ellipse></PartDraw></Compare>")
            }
            append("</Condition>")
        }
    }

    private fun singleBall(j: Int): String {
        val y = "[REFERENCE.hop_y$j]"
        val x = "[REFERENCE.hop_x$j]"
        return "<PartDraw x=\"0\" y=\"0\" width=\"480\" height=\"480\">" +
            "<Ellipse x=\"230.4\" y=\"230.4\" width=\"19.2\" height=\"19.2\">" +
            "<Fill color=\"[CONFIGURATION.palette.0]\">" +
            "<Transform target=\"color\" value=\"$y&lt;-46 ? [CONFIGURATION.palette.4] : ($y&lt;50 ? [CONFIGURATION.palette.1] : [CONFIGURATION.palette.0])\"/>" +
            "</Fill><Transform target=\"x\" value=\"230.4+$x\"/>" +
            "<Transform target=\"y\" value=\"230.4+$y*(1-2*([MINUTE]%2))\"/>" +
            "</Ellipse></PartDraw>"
    }

    private fun hopper(xml: String): String? {
        // Every finite position belongs to precisely one original palette role.
        // Keep the native path references unchanged and collapse the three
        // identical branch geometries to a single actual draw.
        val out = StringBuilder(xml.length)
        var cursor = 0
        for (j in 0 until 60) {
            val group = xml.indexOf("<Group name=\"ActiveBall_$j\"", cursor)
            if (group < 0) return null
            val start = xml.indexOf("<Condition>", group)
            val endTag = xml.indexOf("</Condition>", start)
            if (start < 0 || endTag < 0 || endTag - start > 8192) return null
            val end = endTag + "</Condition>".length
            if (normalizedBlock(xml.substring(start, end)) != expectedBlock(j)) return null
            out.append(xml, cursor, start).append(singleBall(j))
            cursor = end
        }
        out.append(xml, cursor, xml.length)
        return out.toString()
    }
}
