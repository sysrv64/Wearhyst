package studio.sysrv.verity

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO

object PackageVerifierTest {
    private const val manifest =
        """<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="studio.test"><uses-feature android:name="android.hardware.type.watch" android:required="true"/><application android:hasCode="false"><property android:name="com.google.wear.watchface.format.version" android:value="4"/></application></manifest>"""
    private const val face =
        """<WatchFace width="480" height="480"><Scene><PartImage><Image resource="preview"/><Variant mode="AMBIENT" target="alpha" value="0"/></PartImage></Scene></WatchFace>"""
    private const val info =
        """<WatchFaceInfo><Preview value="@drawable/preview"/></WatchFaceInfo>"""
    private val png: ByteArray =
        ByteArrayOutputStream()
            .also { out ->
                val image = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)
                image.setRGB(0, 0, 0x80402010.toInt())
                ImageIO.write(image, "PNG", out)
            }
            .toByteArray()

    private fun base() =
        linkedMapOf(
            "AndroidManifest.xml" to manifest.toByteArray(),
            "res/raw/watchface.xml" to face.toByteArray(),
            "res/xml/watch_face_info.xml" to info.toByteArray(),
            "res/drawable-nodpi/preview.png" to png,
        )

    private fun write(root: Path, name: String, values: Map<String, ByteArray>): Path {
        val target = root.resolve(name)
        ZipOutputStream(Files.newOutputStream(target)).use { z ->
            values.forEach { (k, v) ->
                z.putNextEntry(ZipEntry(k))
                z.write(v)
                z.closeEntry()
            }
        }
        return target
    }

    private fun codes(path: Path, limit: PackageLimits = PackageLimits()) =
        PackageVerifier.verify(path, limit).map { it.code }

    private fun hash(b: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") {
            "%02x".format(it.toInt() and 255)
        }

    @JvmStatic
    fun main(args: Array<String>) {
        val tmp = Files.createTempDirectory("verity-package-tests-")
        var n = 0
        fun verify(ok: Boolean, name: String) {
            check(ok) { name }
            n++
        }
        try {
            val good = write(tmp, "good.zip", base())
            verify(codes(good).isEmpty(), "Valid source ZIP")
            verify(
                "UNSAFE_PATH" in
                    codes(write(tmp, "traverse.zip", base() + ("../evil" to byteArrayOf(1)))),
                "Traversal",
            )
            verify(
                "UNSAFE_PATH" in
                    codes(write(tmp, "windows.zip", base() + ("C:\\evil" to byteArrayOf(1)))),
                "Windows path",
            )
            verify(
                "DUPLICATE_ENTRY" in
                    codes(
                        write(
                            tmp,
                            "collision.zip",
                            base() + ("RES/raw/watchface.xml" to byteArrayOf(1)),
                        )
                    ),
                "Case collision",
            )
            verify(
                "PATH_COLLISION" in
                    codes(write(tmp, "parent.zip", base() + ("res" to byteArrayOf(1)))),
                "File/directory collision",
            )
            verify(
                "EXECUTABLE_CONTENT" in
                    codes(write(tmp, "code.apk", base() + ("classes.dex" to byteArrayOf(1)))),
                "Runtime code",
            )
            verify(
                "MISSING_RESOURCE" in
                    codes(write(tmp, "missing.zip", base() - "res/drawable-nodpi/preview.png")),
                "Missing image",
            )
            val bitmapFace =
                face.replace(
                    "<Scene>",
                    """<BitmapFonts><BitmapFont name="dial"><Character name="0" width="1" height="1" resource="preview"/><Word name="10" resource="preview" width="1" height="1"/></BitmapFont></BitmapFonts><Scene>""",
                )
            verify(
                codes(
                        write(
                            tmp,
                            "bitmap-good.zip",
                            base() + ("res/raw/watchface.xml" to bitmapFace.toByteArray()),
                        )
                    )
                    .isEmpty(),
                "Bitmap resource references present",
            )
            for (tag in
                listOf(
                    "Character name=\"0\" width=\"1\" height=\"1\" resource=\"preview\"",
                    "Word name=\"10\" resource=\"preview\"",
                )) {
                val broken = bitmapFace.replace(tag, tag.replace("preview", "nonexistent"))
                verify(
                    "MISSING_RESOURCE" in
                        codes(
                            write(
                                tmp,
                                "bitmap-missing-${tag.substringBefore(' ')}.zip",
                                base() + ("res/raw/watchface.xml" to broken.toByteArray()),
                            )
                        ),
                    "Missing bitmap resource",
                )
            }
            val xx =
                """<!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><WatchFace>&e;</WatchFace>"""
            verify(
                "XML_INVALID" in
                    codes(
                        write(
                            tmp,
                            "xxe.zip",
                            base() + ("res/raw/watchface.xml" to xx.toByteArray()),
                        )
                    ),
                "XXE",
            )
            verify("ENTRY_LIMIT" in codes(good, PackageLimits(maxEntryBytes = 20)), "Entry limit")
            verify(
                "TOTAL_LIMIT" in codes(good, PackageLimits(maxTotalBytes = 50)) ||
                    "ENTRY_LIMIT" in codes(good, PackageLimits(maxTotalBytes = 50)),
                "Total limit",
            )
            verify(
                "ENTRY_COUNT" in codes(good, PackageLimits(maxEntries = 1)) ||
                    "PACKAGE_INVALID" in codes(good, PackageLimits(maxEntries = 1)),
                "Count limit",
            )
            val rgba = hash(byteArrayOf(0x40, 0x20, 0x10, 0x80.toByte()))
            fun assetHash(hex: String) =
                """{"schema":1,"files":[{"path":"res/drawable-nodpi/preview.png","width":1,"height":1,"rgba_sha256":"$hex"}]}"""
                    .toByteArray()
            verify(
                codes(
                        write(
                            tmp,
                            "assets-good.zip",
                            base() + ("generated-assets.json" to assetHash(rgba)),
                        )
                    )
                    .isEmpty(),
                "RGBA hash exact",
            )
            verify(
                "ASSET_RGBA_HASH" in
                    codes(
                        write(
                            tmp,
                            "assets-bad.zip",
                            base() + ("generated-assets.json" to assetHash("0".repeat(64))),
                        )
                    ),
                "RGBA drift",
            )
            verify(
                "ASSET_MANIFEST" in
                    codes(
                        write(
                            tmp,
                            "duplicate-json.zip",
                            base() +
                                ("generated-assets.json" to
                                    """{"files":[],"files":[]}""".toByteArray()),
                        )
                    ),
                "Duplicate JSON keys",
            )
            verify(
                "AOD_UNPROVEN" in
                    codes(
                        write(
                            tmp,
                            "no-ambient.zip",
                            base() +
                                ("res/raw/watchface.xml" to
                                    face
                                        .replace(
                                            """<Variant mode="AMBIENT" target="alpha" value="0"/>""",
                                            "",
                                        )
                                        .toByteArray()),
                        )
                    ),
                "Explicit ambient contract",
            )
            verify(
                "CREDITS_MISSING" in codes(good, PackageLimits(requireCredits = true)),
                "Credits required",
            )
            verify(
                PackageVerifier.verifyCredit(good, "AndroidManifest.xml", manifest.toByteArray())
                    .isEmpty(),
                "Exact credit verification",
            )
            verify(
                PackageVerifier.verifyCredit(good, "AndroidManifest.xml", byteArrayOf(1))
                    .single()
                    .code == "CREDIT_MISMATCH",
                "Altered baseline",
            )
            verify(
                PackageVerifier.verifyOfficial(good, 4, OfficialTools()).all {
                    it.severity == Severity.BLOCKED
                },
                "Absent official binaries fail closed",
            )
            // Set Unix mode bits in first central-directory header: archive contains a symlink.
            val malicious = Files.readAllBytes(good)
            val offset =
                (0..malicious.size - 46).first { i ->
                    malicious[i] == 0x50.toByte() &&
                        malicious[i + 1] == 0x4b.toByte() &&
                        malicious[i + 2] == 1.toByte() &&
                        malicious[i + 3] == 2.toByte()
                }
            malicious[offset + 5] = 3
            malicious[offset + 41] = 0xa0.toByte()
            val symlink = tmp.resolve("symlink.zip")
            Files.write(symlink, malicious)
            verify("ZIP_SPECIAL_ENTRY" in codes(symlink), "Unix symlink header")
            println("PackageVerifier: $n tests passed")
        } finally {
            Files.walk(tmp).use {
                it.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
            }
        }
    }
}
