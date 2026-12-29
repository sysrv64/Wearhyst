// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import javax.imageio.ImageIO
import studio.sysrv.fastwwf.pack.ResourceBlob

object TuckProofVerifierTest {
    @JvmStatic
    fun main(args: Array<String>) {
        fun h(b: ByteArray) =
            MessageDigest.getInstance("SHA-256").digest(b).joinToString("") {
                "%02x".format(it.toInt() and 255)
            }
        val im = BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB)
        im.setRGB(0, 0, 0x00123456)
        im.setRGB(1, 0, 0xffabcdef.toInt())
        val png = ByteArrayOutputStream().also { check(ImageIO.write(im, "png", it)) }.toByteArray()
        val rgba =
            byteArrayOf(
                0x12,
                0x34,
                0x56,
                0,
                0xab.toByte(),
                0xcd.toByte(),
                0xef.toByte(),
                0xff.toByte(),
            )
        val path = "res/drawable-nodpi/art.png"
        val row =
            "example\t$path\t$path\t${"a".repeat(64)}\t${h(png)}\t${png.size+100}\t${png.size}\t${h(rgba)}\n"
        val proof = "TUCK1\n$row".toByteArray()
        val parsed = TuckProofVerifier.parse(proof)
        val files = listOf(ResourceBlob(path, png))
        check(
            TuckProofVerifier.verify("example", parsed, files).single().code ==
                "TUCK_PROOF_OUTPUT_BOUND"
        )
        for (invalid in
            listOf(
                "TUCK1\n$row$row",
                "TUCK1\n" + row.replace("art.png", "preview.png"),
                "TUCK1\n" + row.replace("example\t", "bad/face\t"),
                "TUCK1\n" + row.replace("\t${png.size+100}\t", "\t1\t"),
            )) {
            check(runCatching { TuckProofVerifier.parse(invalid.toByteArray()) }.isFailure)
        }
        val bad = parsed.single().copy(rgbaSha = "0".repeat(64))
        check(
            TuckProofVerifier.verify("example", listOf(bad), files).single().severity ==
                Severity.ERROR
        )
        check(
            TuckProofVerifier.verify("example", parsed, emptyList()).single().severity ==
                Severity.ERROR
        )
        check(TuckProofVerifier.parse("TUCK1\n".toByteArray()).isEmpty())
        println(
            "TuckProofVerifierTest: 8 checks passed (transparent channels, parsing, digest and missing resource)"
        )
    }
}
