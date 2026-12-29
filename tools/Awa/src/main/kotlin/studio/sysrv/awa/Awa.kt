// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.awa

import java.io.*
import java.util.zip.*
import studio.sysrv.fastwwf.pack.*
import studio.sysrv.wearopt.Tuck
import studio.sysrv.wearos.toolkit.*

fun Design.target(watch: WatchProfile, forceWff: Int? = null) =
    ProfileSelector.select(
        watch,
        entry.candidates(),
        watch.deployment != Deployment.WATCH_FACE_PUSH,
        forceWff,
    )

fun Design.packageFor(watch: WatchProfile) =
    if (watch.deployment == Deployment.WATCH_FACE_PUSH) pkg
    else pkg.replace(".watchfacepush.", ".local.")

data class Device(val cores: Int, val lowRam: Boolean, val hot: () -> Boolean)

data class Options(
    val palettes: List<List<String>> = emptyList(),
    val icons: Map<Int, String> = emptyMap(),
    val presetColors: Map<String, List<String>> = emptyMap(),
    val removedPresets: Set<String> = emptySet(),
    val selectedPreset: String? = null,
    val listSelections: Map<String, String> = emptyMap(),
    val listRemovals: Map<String, Set<String>> = emptyMap(),
    // Empty means IDs 1..palettes.size (legacy). Keep holes when a palette
    // is removed: awa_3 stays awa_3, never reindexes to another stored choice.
    val paletteIds: List<Int> = emptyList(),
)

/**
 * The release supplies only the binary resource table and compiled XML metadata. Awa builds the
 * actual APK from verified raw inputs after FastWWF and Tuck.
 */
class Awa(private val device: Device) {
    fun build(
        store: CollectionFile,
        face: Design,
        options: Options,
        watch: WatchProfile,
        identity: SigningIdentity,
        out: File,
        progress: BuildProgress,
        cancel: Cancellation,
        smoothMotion: Boolean = false,
        forceWff: Int? = null,
        economyBuild: Boolean = false,
    ): BuiltFace {
        val route = if (watch.deployment == Deployment.WATCH_FACE_PUSH) "link" else "adb"
        val wff = requireNotNull(face.target(watch, forceWff)).wff
        require(wff in 2..5)
        val path = "$route/${face.id}/$wff/"
        val expectedLinked = mutableMapOf<String, String>()
        val linker = ResourceCompiler { raw ->
            val buffer = ByteArrayOutputStream()
            ZipOutputStream(buffer).use { zip ->
                fun put(name: String, data: ByteArray, stored: Boolean = false) {
                    if (
                        name == "AndroidManifest.xml" ||
                            name == "resources.arsc" ||
                            name.startsWith("res/xml/")
                    ) {
                        check(
                            expectedLinked.put(
                                name,
                                java.security.MessageDigest.getInstance("SHA-256")
                                    .digest(data)
                                    .joinToString("") {
                                        (it.toInt() and 255).toString(16).padStart(2, '0')
                                    },
                            ) == null
                        )
                    }
                    val e = ZipEntry(name)
                    e.time = 1609459200000L
                    if (stored) {
                        e.method = ZipEntry.STORED
                        e.size = data.size.toLong()
                        e.compressedSize = e.size
                        e.crc = CRC32().apply { update(data) }.value
                        // ZipOutputStream does not align stored resources. Preserve fast
                        // storage while padding local headers using a well-formed ZIP
                        // alignment extra field (4-byte TLV header + 1..3 padding bytes).
                        val offset =
                            buffer.size().toLong() + 30 + name.toByteArray(Charsets.UTF_8).size
                        val pad = ((4 - offset % 4) % 4).toInt()
                        if (pad != 0)
                            e.extra =
                                ByteArray(4 + pad).apply {
                                    this[0] = 0x35
                                    this[1] = 0xD9.toByte()
                                    this[2] = pad.toByte()
                                    this[3] = 0
                                }
                    }
                    zip.putNextEntry(e)
                    zip.write(data)
                    zip.closeEntry()
                }
                // The resource table and all other STORED payloads are four-byte aligned.
                put("resources.arsc", store.bytes(path + "resources.arsc"), true)
                put("AndroidManifest.xml", store.bytes(path + "AndroidManifest.xml"))
                zip.setLevel(if (device.lowRam || device.hot() || device.cores < 4) 1 else 6)
                for (blob in raw.resources) {
                    val name = blob.path
                    if (name.startsWith("res/values")) continue
                    put(
                        name,
                        if (name.startsWith("res/xml/")) store.bytes(path + name) else blob.bytes,
                        name.endsWith(".png"),
                    )
                }
            }
            buffer.toByteArray()
        }
        var pngBudget = if (device.lowRam || device.cores <= 4) 4 else 12
        val builder =
            FaceBuilder(
                PhoneCompiler(linker),
                preparePackage = { raw ->
                    val manifest =
                        raw.androidManifest
                            .decodeToString()
                            .replace(face.entry.packageId, face.packageFor(watch))
                    // Preserve license text under res/raw because Push forbids assets/.
                    val notices = ByteArrayOutputStream()
                    for (item in raw.resources.filter { it.path.startsWith("assets/") }) {
                        notices.write(("\n---- " + item.path + " ----\n").toByteArray())
                        notices.write(item.bytes)
                    }
                    RawFace(
                        manifest.toByteArray(),
                        raw.resources
                            .filter { it.path.startsWith("res/") }
                            .map { res ->
                                when {
                                    res.path == "res/raw/watchface.xml" -> {
                                        val customized =
                                            FaceCustomization.edit(
                                                res.bytes,
                                                face,
                                                options,
                                                wff,
                                                watch.runtimeCapabilities,
                                                smoothMotion && !economyBuild,
                                            )
                                        val exactOptimized =
                                            NativeMotionOptimizer.optimize(
                                                res.bytes,
                                                customized,
                                                face.id,
                                                wff,
                                            )
                                        ResourceBlob(
                                            res.path,
                                            EconomyMotionOptimizer.optimize(
                                                res.bytes,
                                                exactOptimized,
                                                face.id,
                                                wff,
                                                economyBuild,
                                            ),
                                        )
                                    }
                                    res.path.startsWith("res/drawable-nodpi/") ->
                                        res.copy(path = res.path.replace("nodpi/", "nodpi-v4/"))
                                    else -> res
                                }
                            } + ResourceBlob("res/raw/awa_licenses.txt", notices.toByteArray()),
                    )
                },
                imageOptimizer =
                    ImageOptimizer { bytes, opt ->
                        Tuck.optimizePng(
                            bytes,
                            opt.copy(
                                maxPixels = if (pngBudget-- > 0) 65536 else 1,
                                maxWorkingBytes =
                                    minOf(
                                        opt.maxWorkingBytes,
                                        if (device.lowRam || device.hot()) 4L shl 20
                                        else 48L shl 20,
                                    ),
                            ),
                        )
                    },
                verifyLinked = { apk ->
                    require(
                        apk.packageName == face.packageFor(watch) &&
                            apk.versionCode == face.entry.versionCode
                    ) {
                        "Signed package identity does not match selected design"
                    }
                    require(
                        expectedLinked.keys ==
                            apk.entries
                                .map { it.path }
                                .filter {
                                    it == "AndroidManifest.xml" ||
                                        it == "resources.arsc" ||
                                        it.startsWith("res/xml/")
                                }
                                .toSet()
                    )
                    require(
                        expectedLinked.all { (name, hash) ->
                            apk.entries.single { it.path == name }.sha256 == hash
                        }
                    ) {
                        "Signed APK changed authenticated linked resource"
                    }
                },
            )
        return builder.buildFromCatalogue(
            store.catalog,
            face.id,
            store,
            watch,
            identity,
            out,
            BuildPolicy(
                forceWff = wff,
                acceptDegradedProfile = watch.deployment != Deployment.WATCH_FACE_PUSH,
            ),
            progress,
            cancel,
        )
    }
}
