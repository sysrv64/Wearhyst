// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import javax.imageio.ImageIO
import studio.sysrv.fastwwf.pack.ResourceBlob

/**
 * Verify the optional signed output-side Tuck derivation manifest. Source bytes remain in the
 * original authoring build; the publisher checks both sides before signing. A signed digest alone
 * is not proof of an unknown input's pixels.
 */
object TuckProofVerifier {
    data class Row(
        val face: String,
        val source: String,
        val output: String,
        val inputSha: String,
        val outputSha: String,
        val inputBytes: Long,
        val outputBytes: Long,
        val rgbaSha: String,
    )

    private val shaPattern = Regex("[a-f0-9]{64}")
    private val resource = Regex("res/drawable(?:-nodpi)?/[a-z][a-z0-9_]*\\.(png|webp)")

    private fun hash(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            "%02x".format(it.toInt() and 255)
        }

    fun parse(bytes: ByteArray): List<Row> {
        require(bytes.size in 6..4 * 1024 * 1024)
        val s =
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        require(s.endsWith('\n') && s.none { it.isISOControl() && it != '\t' && it != '\n' })
        val rows = s.dropLast(1).split('\n')
        require(rows.first() == "TUCK1" && rows.size in 1..12001)
        var previous = ""
        val seen = mutableSetOf<Pair<String, String>>()
        return rows.drop(1).map { line ->
            val t = line.split('\t')
            require(t.size == 8)
            require(t[0].matches(Regex("[a-z0-9][a-z0-9_-]{0,63}")))
            require(
                resource.matches(t[1]) &&
                    resource.matches(t[2]) &&
                    t[1].endsWith(".png") &&
                    t[1].substringBeforeLast('.') == t[2].substringBeforeLast('.')
            )
            require(
                !t[1].substringAfterLast('/').startsWith("preview") &&
                    !t[1].substringAfterLast('/').startsWith("editor_")
            )
            require(
                t[3].matches(shaPattern) &&
                    t[4].matches(shaPattern) &&
                    t[7].matches(shaPattern) &&
                    t[3] != t[4]
            )
            val key = t[0] + "\t" + t[1]
            require(key > previous)
            previous = key
            require(seen.add(t[0] to t[2]))
            val a = t[5].toLong()
            val b = t[6].toLong()
            require(
                a in 1..32L * 1024 * 1024 &&
                    b in 1 until a &&
                    a.toString() == t[5] &&
                    b.toString() == t[6]
            )
            Row(t[0], t[1], t[2], t[3], t[4], a, b, t[7])
        }
    }

    private fun little(b: ByteArray, i: Int): Long =
        (0..3).sumOf { (b[i + it].toLong() and 255) shl (8 * it) }

    private fun losslessWebp(b: ByteArray): Boolean {
        if (
            b.size < 26 ||
                String(b, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                little(b, 4) != b.size.toLong() - 8 ||
                String(b, 8, 8, Charsets.US_ASCII) != "WEBPVP8L"
        )
            return false
        val n = little(b, 16)
        return n >= 5 &&
            20 + n + (n and 1) == b.size.toLong() &&
            b[20].toInt() and 255 == 0x2f &&
            (n % 2 == 0L || b.last() == 0.toByte())
    }

    private fun rgba(bytes: ByteArray): String? {
        ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { stream ->
            if (stream == null) return null
            val readers = ImageIO.getImageReaders(stream)
            if (!readers.hasNext()) return null
            val reader = readers.next()
            try {
                reader.input = stream
                val w = reader.getWidth(0)
                val h = reader.getHeight(0)
                require(
                    w in 1..4096 &&
                        h in 1..4096 &&
                        w.toLong() * h <= 4194304 &&
                        reader.getNumImages(true) == 1
                ) {
                    "Image dimensions or animation outside proof scope"
                }
                val image = reader.read(0) ?: return null
                val d = MessageDigest.getInstance("SHA-256")
                val row = IntArray(w)
                val buf = ByteArray(w * 4)
                for (y in 0 until h) {
                    image.getRGB(0, y, w, 1, row, 0, w)
                    for (x in 0 until w) {
                        val p = row[x]
                        buf[x * 4] = (p ushr 16).toByte()
                        buf[x * 4 + 1] = (p ushr 8).toByte()
                        buf[x * 4 + 2] = p.toByte()
                        buf[x * 4 + 3] = (p ushr 24).toByte()
                    }
                    d.update(buf)
                }
                return d.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            } finally {
                reader.dispose()
            }
        }
    }

    fun verify(face: String, rows: List<Row>, files: List<ResourceBlob>): List<Finding> {
        val findings = mutableListOf<Finding>()
        val by = files.associateBy { it.path }
        for (row in rows) {
            try {
                require(row.face == face)
                val bytes = by[row.output]?.bytes ?: error("Missing optimized output resource")
                require(bytes.size.toLong() == row.outputBytes && hash(bytes) == row.outputSha) {
                    "Signed output identity differs from bundled resource"
                }
                if (row.output != row.source)
                    require(row.source !in by && losslessWebp(bytes)) {
                        "PNG retained or candidate is not standalone lossless WebP"
                    }
                else
                    require(
                        bytes.size >= 8 &&
                            bytes
                                .copyOfRange(0, 8)
                                .contentEquals(
                                    byteArrayOf(
                                        0x89.toByte(),
                                        0x50,
                                        0x4e,
                                        0x47,
                                        0x0d,
                                        0x0a,
                                        0x1a,
                                        0x0a,
                                    )
                                )
                    ) {
                        "PNG output has invalid signature"
                    }
                val rgbaHash = rgba(bytes)
                if (rgbaHash == null)
                    findings +=
                        Finding(
                            Severity.BLOCKED,
                            "TUCK_PROOF_DECODER",
                            "$face:${row.output}",
                            "No independent decoder; signed byte identity checked only",
                        )
                else require(rgbaHash == row.rgbaSha) { "Decoded RGBA does not match signed proof" }
            } catch (ex: Exception) {
                findings +=
                    Finding(
                        Severity.ERROR,
                        "TUCK_PROOF_INVALID",
                        "$face:${row.output}",
                        ex.message ?: "Invalid optimizer proof",
                    )
            }
        }
        if (rows.isNotEmpty() && findings.none { it.severity != Severity.INFO })
            findings +=
                Finding(
                    Severity.INFO,
                    "TUCK_PROOF_OUTPUT_BOUND",
                    face,
                    "${rows.size} optimized output resources match signed bytes and decoded RGBA. Original input equivalence remains publisher-stage evidence.",
                )
        return findings
    }
}
