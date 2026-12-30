// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.awa

import java.io.*
import java.security.*
import java.security.spec.X509EncodedKeySpec
import java.util.zip.ZipFile
import studio.sysrv.wearos.catalogue.*

private val nameId = Regex("[A-Za-z0-9_.-]{1,80}")
private val providerName = Regex("[A-Z_]{1,40}")

private fun token(value: String): String =
    value.also { require(nameId.matches(it)) { "Invalid identifier token: $it" } }

private fun decodeLabel(value: String): String {
    require(value.length <= 1024 && value.matches(Regex("[A-Za-z0-9_-]*"))) {
        "Invalid encoded label"
    }
    val bytes = java.util.Base64.getUrlDecoder().decode(value)
    val text =
        java.nio.charset.StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes))
            .toString()
    require(text.length <= 256 && text.none(Char::isISOControl)) {
        "Decoded label exceeds limit or contains control characters"
    }
    return text
}

data class Design(
    val entry: CatalogueEntry,
    val analog: Boolean,
    val palette: PaletteSpec?,
    val slotSpecs: List<SlotSpec>,
    val listPalettes: List<ListPaletteSpec> = emptyList(),
    val labels: Map<String, String> = emptyMap(),
    val summary: String? = null,
) {
    val id
        get() = entry.id

    val pkg
        get() = "studio.sysrv.wearhyst.watchfacepush." + id.replace('-', '_')

    val colors
        get() = palette?.defaultColors?.size ?: 0

    val slots
        get() = slotSpecs.map { it.id }

    val paletteSignature: String
        get() =
            (palette?.signature ?: "") +
                "|" +
                listPalettes
                    .filter { it.isPalette }
                    .joinToString("/") { g ->
                        g.id +
                            ":" +
                            g.defaultId +
                            ":" +
                            g.presets.joinToString(";") { it.id + ":" + it.removable }
                    }

    fun label(resource: String) =
        labels[resource.removePrefix("@string/")]?.takeIf(String::isNotBlank) ?: resource
}

private fun nativePalette(encoded: String): PaletteSpec? {
    if (encoded.isEmpty()) return null
    val fields = encoded.split(':', limit = 3)
    require(fields.size == 3) { "Invalid palette metadata field count" }
    val id = token(fields[0])
    val default = token(fields[1])
    val choices =
        fields[2].split(';').map { row ->
            val items = row.split('~')
            require(items.size == 4 && items[2] in setOf("0", "1")) {
                "Invalid palette preset row in '$id'"
            }
            PalettePreset(
                token(items[0]),
                decodeLabel(items[1]),
                requireNotNull(parseRgbList(items[3].replace(',', ' '))) {
                    "Invalid palette RGB list in '$id'"
                },
                items[2] == "1",
            )
        }
    require(choices.size in 1..100) { "Palette '$id' preset count out of range (${choices.size})" }
    require(choices.map { it.id }.distinct().size == choices.size) {
        "Duplicate palette preset id in '$id'"
    }
    require(choices.singleOrNull { it.id == default }?.removable == false) {
        "Invalid default palette preset '$default' in '$id'"
    }
    require(choices.map { it.colors.size }.distinct().size == 1) {
        "Inconsistent palette color channel count in '$id'"
    }
    return PaletteSpec(id, default, choices)
}

private fun listPalettes(encoded: String): List<ListPaletteSpec> {
    if (encoded.isEmpty()) return emptyList()
    return encoded
        .split('/')
        .map { group ->
            val fields = group.split(':', limit = 4)
            require(fields.size == 4) { "Invalid list configuration field count" }
            val choices =
                fields[3].split(';').map { row ->
                    val items = row.split('~')
                    require(items.size == 3 && items[2] in setOf("0", "1")) {
                        "Invalid list option row in '${fields[0]}'"
                    }
                    ListPreset(token(items[0]), decodeLabel(items[1]), items[2] == "1")
                }
            require(choices.size in 1..100) {
                "List configuration '${fields[0]}' option count out of range (${choices.size})"
            }
            require(choices.map { it.id }.distinct().size == choices.size) {
                "Duplicate option id in list configuration '${fields[0]}'"
            }
            require(choices.singleOrNull { it.id == fields[2] }?.removable == false) {
                "Invalid default option '${fields[2]}' in list configuration '${fields[0]}'"
            }
            ListPaletteSpec(token(fields[0]), decodeLabel(fields[1]), token(fields[2]), choices)
                .also { spec ->
                    require(spec.isPalette || choices.none { it.removable }) {
                        "Non-palette list configuration '${spec.id}' has removable options"
                    }
                }
        }
        .also {
            require(it.size <= 64) { "Too many list configuration groups (${it.size} > 64)" }
            require(it.map { g -> g.id }.distinct().size == it.size) {
                "Duplicate list configuration group id"
            }
        }
}

private fun slotSpecs(encoded: String): List<SlotSpec> {
    if (encoded.isEmpty()) return emptyList()
    return encoded
        .split(';')
        .map { row ->
            val items = row.split(':')
            require(items.size == 4) { "Invalid complication slot metadata" }
            val id = items[0].toInt()
            val types = items[1].split('+').filter(String::isNotEmpty).toSet()
            val provider = items[2].ifEmpty { null }
            require(
                id >= 0 &&
                    types.isNotEmpty() &&
                    types.all(providerName::matches) &&
                    (provider == null || providerName.matches(provider))
            ) { "Invalid complication slot '$id' specification" }
            SlotSpec(id, types, provider, decodeLabel(items[3]).ifEmpty { null })
        }
        .also {
            require(it.size <= 32) { "Too many complication slots (${it.size} > 32)" }
            require(it.map { slot -> slot.id }.distinct().size == it.size) {
                "Duplicate complication slot id"
            }
        }
}

private fun labels(encoded: String): Map<String, String> {
    if (encoded.isEmpty()) return emptyMap()
    return encoded
        .split(';')
        .associate { row ->
            val items = row.split('~')
            require(items.size == 2) { "Invalid string label row" }
            token(items[0]) to decodeLabel(items[1])
        }
        .also { require(it.size <= 512) { "Too many string labels (${it.size} > 512)" } }
}

private fun ByteArray.digest() =
    MessageDigest.getInstance("SHA-256").digest(this).joinToString("") {
        (it.toInt() and 255).toString(16).padStart(2, '0')
    }

/** WHC1 never extracts paths. Only names bound by the signed inventory are addressable. */
class CollectionFile private constructor(private val zip: ZipFile, key: ByteArray) :
    Closeable, CatalogueTransport {
    companion object {
        fun load(file: File, key: ByteArray): CollectionFile {
            require(file.length() in 128..201326592) {
                "Catalogue archive size out of range (${file.length()} bytes)"
            }
            val zip = ZipFile(file)
            return try {
                CollectionFile(zip, key)
            } catch (e: Throwable) {
                zip.close()
                throw e
            }
        }
    }

    private val hashes = mutableMapOf<String, String>()
    val revision: Long
    val catalog: VerifiedCatalogue
    val faces: List<Design>
    val styles: List<SignedCatalogueStyle>

    private fun read(path: String, max: Int): ByteArray {
        val e = requireNotNull(zip.getEntry(path)) { "Missing archive entry '$path'" }
        require(e.size in 1..max.toLong()) { "Archive entry '$path' size out of range (${e.size})" }
        return DataInputStream(zip.getInputStream(e)).use { input ->
            ByteArray(e.size.toInt()).also {
                input.readFully(it)
                require(input.read() == -1) { "Archive entry '$path' exceeds declared size" }
            }
        }
    }

    fun hasSignedObject(path: String): Boolean = hashes.containsKey(path)

    fun bytes(path: String): ByteArray {
        val sha = hashes.getValue(path)
        return read(path, 32 shl 20).also {
            require(it.digest() == sha) { "SHA-256 mismatch for '$path'" }
        }
    }

    override fun open(relativePath: String) = bytes(relativePath).inputStream()

    override fun close() = zip.close()

    init {
        require(zip.size() in 4..4096) { "Archive entry count out of range (${zip.size()})" }
        val data = read("WHC1", 512 * 1024)
        val signer = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(key))
        require(
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(signer)
                update(data)
                verify(read("signature.der", 128))
            }
        ) { "Catalogue signature verification failed" }
        val lines = data.decodeToString().trimEnd().lines()
        require(lines.first().startsWith("WHC1 ")) { "Invalid WHC1 manifest header" }
        revision = lines.first().substringAfter(' ').toLong()
        require(revision > 0) { "Invalid catalogue revision ($revision)" }
        for (line in lines.drop(1)) {
            val path = line.substringAfter(' ')
            require(path.matches(Regex("[a-zA-Z0-9_./-]{1,240}")) && ".." !in path) {
                "Invalid signed path '$path'"
            }
            require(hashes.put(path, line.substringBefore(' ')) == null) {
                "Duplicate signed path '$path'"
            }
        }
        require(zip.size() == hashes.size + 2) { "Archive entry count does not match WHC1 inventory" }
        require(
            zip.entries().asSequence().map { it.name }.toSet() ==
                hashes.keys + setOf("WHC1", "signature.der")
        ) { "Archive entries do not match WHC1 inventory" }
        catalog = VerifiedCatalogue.open(this, hashes.getValue("index.json"))
        // Extended signed metadata contains exact authored presets and slot
        // contracts. Legacy WHC1 (five fields) is still accepted, but derive
        // the real settings from the authenticated raw XML instead of trusting
        // its old frequency-of-hex-colors synthetic palette guess.
        val descriptions =
            if (hasSignedObject("descriptions.tsv")) {
                val descriptionBytes = read("descriptions.tsv", MAX_STYLE_BYTES)
                require(descriptionBytes.digest() == hashes.getValue("descriptions.tsv")) {
                    "SHA-256 mismatch for 'descriptions.tsv'"
                }
                parseCatalogueDescriptions(descriptionBytes, catalog.entries.map { it.id }.toSet())
            } else emptyMap()
        faces =
            bytes("faces.tsv").decodeToString().trimEnd().lines().map { line ->
                val fields = line.split('|')
                require(fields.size == 5 || fields.size == 9) {
                    "Unsupported catalogue customization metadata"
                }
                val id = fields[0]
                val type = fields[1]
                val entry = requireNotNull(catalog.find(id)) { "Unknown face '$id' in faces.tsv" }
                val oldSlotIds = fields[3].split(',').filter(String::isNotEmpty).map(String::toInt)
                if (fields.size == 5) {
                    val raw = catalog.loadRawFace(id, this)
                    val xml = raw.resources.single { it.path == "res/raw/watchface.xml" }.bytes
                    val strings =
                        raw.resources.singleOrNull { it.path == "res/values/strings.xml" }?.bytes
                    val spec = FaceCustomization.inspect(xml)
                    require(spec.slots.map { it.id } == oldSlotIds) {
                        "Complication slot mismatch for '$id'"
                    }
                    Design(
                        entry,
                        type == "ANALOG",
                        spec.palette,
                        spec.slots,
                        spec.listPalettes,
                        strings?.let(FaceCustomization::labels).orEmpty(),
                        descriptions[id],
                    )
                } else {
                    require(fields[4].isEmpty()) { "Unexpected legacy field for '$id'" }
                    val palette = nativePalette(fields[5])
                    val slots = slotSpecs(fields[6])
                    require(
                        slots.map { it.id } == oldSlotIds &&
                            (palette?.defaultColors?.size ?: 0) == fields[2].toInt()
                    ) { "Customization summary mismatch for '$id'" }
                    Design(
                        entry,
                        type == "ANALOG",
                        palette,
                        slots,
                        listPalettes(fields[7]),
                        labels(fields[8]),
                        descriptions[id],
                    )
                }
            }
        require(faces.map { it.id }.sorted() == catalog.entries.map { it.id }.sorted()) {
            "faces.tsv does not match index.json face IDs"
        }
        // WHC1 extension: all style membership and display names travel in the
        // signature's SHA-256 inventory. Legacy signed files still open normally.
        styles =
            if (hasSignedObject("styles.tsv")) {
                val styleBytes = read("styles.tsv", MAX_STYLE_BYTES)
                require(styleBytes.digest() == hashes.getValue("styles.tsv")) {
                    "SHA-256 mismatch for 'styles.tsv'"
                }
                parseCatalogueStyles(styleBytes, faces.map { it.id }.toSet())
            } else {
                emptyList()
            }
    }

    fun verifyAll() {
        require(hashes.keys.sumOf { zip.getEntry(it).size } <= 256L.shl(20)) {
            "Total uncompressed catalogue size exceeds limit"
        }
        hashes.keys.forEach { bytes(it) }
    }
}
