// SPDX-License-Identifier: Apache-2.0
import java.io.File
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import studio.sysrv.awa.*
import studio.sysrv.fastwwf.pack.*
import studio.sysrv.wearos.toolkit.*

private fun editedOptions(f: Design, watch: WatchProfile, forceWff: Int? = null): Options {
    val wff = requireNotNull(f.target(watch, forceWff)).wff
    val palette = f.palette
    val edited = palette?.presets?.firstOrNull()
    val removed = palette?.presets?.lastOrNull { it.removable && it.id != edited?.id }
    val newColors =
        palette
            ?.let { p ->
                listOf(
                        List(p.defaultColors.size) { "#345678" },
                        List(p.defaultColors.size) { "#7AD5AB" },
                    )
                    .filter { colors -> p.presets.none { it.colors == colors } }
                    .take(p.capacity(setOfNotNull(removed?.id)))
            }
            .orEmpty()
    val listSelected =
        f.listPalettes
            .mapNotNull { g ->
                val selected =
                    if (g.id == "palette" && palette?.id == "accent_palette") {
                        g.presets.firstOrNull { it.id == "custom_accents" }
                            ?: g.presets.firstOrNull { it.id != g.defaultId }
                    } else g.presets.firstOrNull { it.id != g.defaultId }
                selected?.let { g.id to it.id }
            }
            .toMap()
    val listRemoved =
        f.listPalettes
            .mapNotNull { g ->
                g.presets
                    .lastOrNull { it.removable && it.id != listSelected[g.id] }
                    ?.let { g.id to setOf(it.id) }
            }
            .toMap()
    val slots =
        f.slotSpecs
            .mapNotNull { spec ->
                val choices = f.providerChoices(spec.id, wff, watch.runtimeCapabilities)
                val provider =
                    when {
                        WEARHYST_COUNTDOWN in choices -> WEARHYST_COUNTDOWN
                        "WATCH_BATTERY" in choices -> "WATCH_BATTERY"
                        else -> choices.firstOrNull { it != AS_DESIGNED && it != "EMPTY" }
                    }
                provider?.let { spec.id to it }
            }
            .toMap()
    return f.normalizedOptions(
        Options(
            palettes = newColors,
            icons = slots,
            presetColors =
                edited
                    ?.let {
                        mapOf(
                            it.id to it.colors.mapIndexed { i, x -> if (i == 0) "#13579B" else x }
                        )
                    }
                    .orEmpty(),
            removedPresets = setOfNotNull(removed?.id),
            selectedPreset = if (newColors.size == 2) "awa_3" else null,
            listSelections = listSelected,
            listRemovals = listRemoved,
            // Verify stable IDs with a gap when two custom options are present.
            paletteIds = if (newColors.size == 2) listOf(1, 3) else emptyList(),
        ),
        wff,
        watch.runtimeCapabilities,
    )
}

fun main() {
    val dir = File(requireNotNull(System.getenv("MATRIX_DIR"))).apply { mkdirs() }
    val pass = "temporary".toCharArray()
    val keys = KeyStore.getInstance("PKCS12")
    File(dir, "test.p12").inputStream().use { keys.load(it, pass) }
    val identity =
        SigningIdentity(
            keys.getKey("test", pass) as PrivateKey,
            listOf(keys.getCertificate("test") as X509Certificate),
        )
    val app = File("../../phone/src/main")
    val whc =
        System.getenv("WEARHYST_CATALOGUE_FILE")?.let(::File) ?: File(app, "assets/catalogue.whc")
    val publicKey =
        System.getenv("WEARHYST_CATALOGUE_PUBLIC_KEY")?.let(::File)
            ?: File(app, "res/raw/catalogue_key.der")
    val apis = System.getenv("MATRIX_APIS")?.split(',')?.map(String::toInt) ?: (34..37).toList()
    val smoothMotion = System.getenv("MATRIX_SMOOTH_MOTION") == "1"
    val economyBuild = System.getenv("MATRIX_ECONOMY") == "1"
    val optionMode =
        (System.getenv("MATRIX_OPTIONS") ?: "edited").also {
            require(it in setOf("original", "edited"))
        }
    val forceNative = System.getenv("MATRIX_FORCE_NATIVE_PROFILE") == "1"
    val faceIds = System.getenv("MATRIX_FACE_IDS")?.split(',')?.toSet()
    CollectionFile.load(whc, publicKey.readBytes()).use { c ->
        c.verifyAll()
        var failures = 0
        val probe = c.faces.first { it.target(WatchProfile(37, pushApiAvailable = true)) != null }
        val probeRaw = c.catalog.loadRawFace(probe.id, c)
        val candidate = probe.target(WatchProfile(37, pushApiAvailable = true))!!
        val staleFile = File(dir, "stale-profile-must-not-exist.apk")
        require(!staleFile.exists())
        val stale = runCatching {
            FaceBuilder()
                .build(
                    probeRaw,
                    WatchProfile(37, pushApiAvailable = true),
                    listOf(candidate.copy(expectedXmlSha256 = "0".repeat(64))),
                    identity,
                    staleFile,
                    BuildPolicy(forceWff = candidate.wff, optimizeImages = false),
                )
        }
        check(
            stale.exceptionOrNull()?.message?.contains("differs from signed") == true &&
                !staleFile.exists()
        ) {
            "Stale signed profile must be rejected before linker"
        }
        var tamperChecked = false
        for (api in apis) for (f in c.faces.filter { faceIds == null || it.id in faceIds }) {
            val watch =
                WatchProfile(
                    api,
                    pushApiAvailable = api >= 36,
                    runtimeCapabilities =
                        if (api >= 36) setOf(COUNTDOWN_CAPABILITY) else emptySet(),
                )
            val forceWff = if (forceNative) api - 32 else null
            if (f.target(watch, forceWff) == null) {
                println("SKIP ${f.id} API $api: no verified profile")
                continue
            }
            val dst = File(dir, "${f.id}-$api.apk")
            if (dst.exists()) continue
            try {
                c.catalog.loadPreview(f.id, c)
                val options =
                    if (optionMode == "original") Options() else editedOptions(f, watch, forceWff)
                val b =
                    Awa(Device(4, false) { false })
                        .build(
                            c,
                            f,
                            options,
                            watch,
                            identity,
                            dst,
                            BuildProgress { _, _, _ -> },
                            Cancellation { false },
                            smoothMotion = smoothMotion,
                            forceWff = forceWff,
                            economyBuild = economyBuild,
                        )
                if (economyBuild && b.selectedWff in 4..5) {
                    // Native signed profiles are exact bytes in WFF4/5. Economy
                    // must suppress Smooth Motion for every face, with optional
                    // decoration changes only on explicitly audited current sources.
                    val source =
                        c.catalog
                            .loadRawFace(f.id, c)
                            .resources
                            .single { it.path == "res/raw/watchface.xml" }
                            .bytes
                    val edited =
                        FaceCustomization.edit(
                            source,
                            f,
                            options,
                            b.selectedWff,
                            watch.runtimeCapabilities,
                            smoothMotion = false,
                        )
                    val normal =
                        NativeMotionOptimizer.optimize(
                            source,
                            edited,
                            f.id,
                            b.selectedWff,
                        )
                    val expected =
                        EconomyMotionOptimizer.optimize(
                            source,
                            normal,
                            f.id,
                            b.selectedWff,
                            enabled = true,
                        )
                    val eligible = EconomyMotionOptimizer.supports(f.id, b.selectedWff)
                    check((expected !== normal) == eligible) {
                        "Economy audit stale or unexpected: ${f.id} WFF${b.selectedWff}"
                    }
                    val actual =
                        ZipFile(dst).use { zip ->
                            zip.getInputStream(zip.getEntry("res/raw/watchface.xml")).use {
                                it.readBytes()
                            }
                        }
                    check(actual.contentEquals(expected)) {
                        "Linked Economy XML differs: ${dst.name}"
                    }
                    println("Economy ${f.id} WFF${b.selectedWff}: decorationReduced=$eligible")
                }
                if (!economyBuild && smoothMotion && SmoothMotion.supports(f.id, 4)) {
                    val count =
                        ZipFile(dst).use { z ->
                            z.getInputStream(z.getEntry("res/raw/watchface.xml")).use { input ->
                                val factory =
                                    DocumentBuilderFactory.newInstance().apply {
                                        setFeature(
                                            "http://apache.org/xml/features/disallow-doctype-decl",
                                            true,
                                        )
                                    }
                                val transforms =
                                    factory
                                        .newDocumentBuilder()
                                        .parse(input)
                                        .getElementsByTagName("Transform")
                                (0 until transforms.length).count { i ->
                                    "[SECOND_MILLISECOND]" in
                                        (transforms.item(i) as Element).getAttribute("value")
                                }
                            }
                        }
                    check(count == SmoothMotion.expectedChanges(f.id, b.selectedWff)) {
                        "Motion not applied as audited: ${dst.name} ($count)"
                    }
                }
                check(b.receipt.signedProfileBound && b.receipt.apk.matches(dst))
                val receipt = b.receipt
                if (!tamperChecked) {
                    val changed = File(dir, "tamper-probe.tmp")
                    dst.copyTo(changed, overwrite = false)
                    try {
                        java.io.RandomAccessFile(changed, "rw").use {
                            it.seek(0)
                            it.write(0)
                        }
                        check(!receipt.apk.matches(changed)) { "Receipt accepted changed APK" }
                        tamperChecked = true
                    } finally {
                        changed.delete()
                    }
                }
                val receiptText = receipt.toWire()
                java.nio.file.Files.writeString(
                    File(dir, "${dst.nameWithoutExtension}.receipt.tsv").toPath(),
                    receiptText,
                    java.nio.file.StandardOpenOption.CREATE_NEW,
                    java.nio.file.StandardOpenOption.WRITE,
                )
                println("OK ${dst.name} ${b.selectedWff} ${b.optimizedImages}")
            } catch (e: Exception) {
                println("FAILED ${dst.name} $e")
                if (failures++ == 0) e.printStackTrace()
            }
        }
        check(failures == 0)
    }
}
