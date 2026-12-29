// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.zip.ZipFile
import studio.sysrv.awa.MAX_STYLE_BYTES
import studio.sysrv.awa.parseCatalogueDescriptions
import studio.sysrv.awa.parseCatalogueStyles
import studio.sysrv.wearos.catalogue.CatalogueTransport
import studio.sysrv.wearos.catalogue.VerifiedCatalogue

/**
 * Strongly authenticate the entire WHC before handing its data to other checkers. Never extract
 * caller-controlled paths; each bundle receives a fresh temp filename.
 */
object WhcVerifier {
    private val nameRegex = Regex("[A-Za-z0-9_./-]{1,240}")
    private val hashRegex = Regex("[a-f0-9]{64}")

    private fun sha(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            "%02x".format(it.toInt() and 255)
        }

    private fun text(bytes: ByteArray) =
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()

    fun verify(
        file: Path,
        publicKey: Path?,
        minimumRevision: Long = 1,
        scenarioBudget: Int = 128,
        scene: Boolean = true,
    ): List<Finding> {
        val findings = mutableListOf<Finding>()
        require(minimumRevision > 0 && scenarioBudget in 1..4096)
        fun finding(s: Severity, c: String, l: String, m: String, w: String? = null) {
            if (findings.size < 20000) findings += Finding(s, c, l, m, w)
        }
        if (publicKey == null || !Files.isRegularFile(publicKey, LinkOption.NOFOLLOW_LINKS)) {
            finding(
                Severity.BLOCKED,
                "WHC_TRUST_ROOT",
                file.toString(),
                "An independent trusted public DER key is required",
            )
            return findings
        }
        try {
            require(
                Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) &&
                    Files.size(file) in 128..201326592
            ) {
                "WHC byte limit"
            }
            require(Files.size(publicKey) in 32..4096) { "Invalid DER size" }
            ZipFile(file.toFile()).use { zip ->
                val entries = zip.entries().asSequence().toList()
                require(
                    entries.size in 4..4096 && entries.map { it.name }.toSet().size == entries.size
                ) {
                    "Invalid or duplicate WHC entries"
                }
                require(
                    entries.map { it.name.lowercase(java.util.Locale.ROOT) }.toSet().size ==
                        entries.size
                ) {
                    "Case-colliding WHC entries"
                }
                val by = entries.associateBy { it.name }
                require(
                    entries.all { e ->
                        !e.isDirectory &&
                            e.size in 1..(32L shl 20) &&
                            e.name.matches(nameRegex) &&
                            e.name.split('/').all { it.isNotEmpty() && it != "." && it != ".." } &&
                            e.method in setOf(0, 8)
                    }
                ) {
                    "Unsafe WHC path, entry or size"
                }
                require(entries.sumOf { it.size } <= 201326592L) { "WHC expansion budget" }
                fun read(name: String, max: Int = 32 shl 20): ByteArray {
                    val e = by[name] ?: error("Missing $name")
                    require(e.size in 1..max.toLong()) { "Entry exceeds bound: $name" }
                    return zip.getInputStream(e).use { stream ->
                        val b = stream.readNBytes(e.size.toInt())
                        require(b.size == e.size.toInt() && stream.read() == -1) {
                            "Entry length mismatch"
                        }
                        b
                    }
                }
                val inventory = read("WHC1", 512 shl 10)
                val cert =
                    KeyFactory.getInstance("EC")
                        .generatePublic(X509EncodedKeySpec(Files.readAllBytes(publicKey)))
                require(
                    Signature.getInstance("SHA256withECDSA").run {
                        initVerify(cert)
                        update(inventory)
                        verify(read("signature.der", 128))
                    }
                ) {
                    "Bad WHC signature; wrong key or tampered data"
                }
                val lines = text(inventory).split('\n')
                require(
                    lines.last() == "" && lines.first().matches(Regex("WHC1 [1-9][0-9]{0,18}"))
                ) {
                    "Malformed signed inventory"
                }
                val revision = lines.first().substringAfter(' ').toLong()
                require(revision >= minimumRevision) {
                    "Catalogue rollback: $revision < $minimumRevision"
                }
                val hashes = linkedMapOf<String, String>()
                for (line in lines.drop(1).dropLast(1)) {
                    require(
                        line.length > 65 &&
                            line[64] == ' ' &&
                            line.substring(0, 64).matches(hashRegex)
                    ) {
                        "Malformed digest row"
                    }
                    val key = line.substring(65)
                    require(
                        key in by &&
                            key != "WHC1" &&
                            key != "signature.der" &&
                            hashes.put(key, line.substring(0, 64)) == null
                    ) {
                        "Duplicate or invalid digest row"
                    }
                }
                require(hashes.keys + setOf("WHC1", "signature.der") == by.keys) {
                    "Inventory/ZIP file-set mismatch"
                }
                require(hashes.keys.toList() == hashes.keys.sorted()) {
                    "Noncanonical inventory ordering"
                }
                // Validate every byte before reading any metadata as trusted.
                for ((key, hash) in hashes) require(sha(read(key)) == hash) {
                    "Digest mismatch: $key"
                }
                finding(
                    Severity.INFO,
                    "WHC_AUTHENTICATED",
                    file.toString(),
                    "Owner signature and all ${hashes.size} object digests verified; revision $revision",
                )
                val transport = CatalogueTransport { name ->
                    require(name in hashes)
                    ByteArrayInputStream(read(name))
                }
                require(
                    text(read("index.sha256", 256)).trim() ==
                        hashes.getValue("index.json") + "  index.json"
                ) {
                    "Index convenience checksum differs from signed inventory"
                }
                val index = VerifiedCatalogue.open(transport, hashes.getValue("index.json"))
                require(index.entries.isNotEmpty()) { "Empty verified catalogue" }
                val bundlePaths = index.entries.map { it.bundle.relativePath }.toSet()
                val previewPaths = index.entries.map { it.preview.relativePath }.toSet()
                require(
                    hashes.keys.filter { it.startsWith("bundles/") }.toSet() == bundlePaths &&
                        hashes.keys.filter { it.startsWith("previews/") }.toSet() == previewPaths
                ) {
                    "Orphan or missing signed faces/previews"
                }
                val metadata = text(read("faces.tsv", 2 shl 20)).trimEnd().lines()
                require(
                    metadata.map { it.substringBefore('|') }.toSet() ==
                        index.entries.map { it.id }.toSet() && metadata.size == index.entries.size
                ) {
                    "faces.tsv/index face identity mismatch"
                }
                val allowed = mutableSetOf("index.json", "index.sha256", "faces.tsv")
                val faceIds = index.entries.map { it.id }.toSet()
                if ("styles.tsv" in hashes) {
                    allowed += "styles.tsv"
                    val styles = parseCatalogueStyles(read("styles.tsv", MAX_STYLE_BYTES), faceIds)
                    finding(
                        Severity.INFO,
                        "WHC_STYLES_BOUND",
                        file.toString(),
                        "${styles.size} authenticated catalogue style groups; no application enum dependency",
                    )
                }
                if ("descriptions.tsv" in hashes) {
                    allowed += "descriptions.tsv"
                    val descriptions =
                        parseCatalogueDescriptions(
                            read("descriptions.tsv", MAX_STYLE_BYTES),
                            faceIds,
                        )
                    finding(
                        Severity.INFO,
                        "WHC_DESCRIPTIONS_BOUND",
                        file.toString(),
                        "${descriptions.size} authenticated catalogue face summaries",
                    )
                }
                val tuck =
                    if ("tuck-proof.tsv" in hashes) {
                        allowed += "tuck-proof.tsv"
                        TuckProofVerifier.parse(read("tuck-proof.tsv", 4 shl 20))
                            .groupBy { it.face }
                            .also {
                                require(it.keys.all { key -> index.find(key) != null }) {
                                    "Optimizer proof references unknown face"
                                }
                            }
                    } else emptyMap()
                for (face in index.entries) {
                    allowed += face.bundle.relativePath
                    allowed += face.preview.relativePath
                    val preview = index.loadPreview(face.id, transport)
                    val temp = Files.createTempFile("verity-bundle-", ".zip")
                    try {
                        Files.write(temp, read(face.bundle.relativePath))
                        val asset =
                            ZipFile(temp.toFile()).use { raw ->
                                val entries =
                                    raw.entries()
                                        .asSequence()
                                        .filter { it.name == "res/drawable-nodpi/preview.png" }
                                        .toList()
                                val one =
                                    entries.singleOrNull()
                                        ?: error(
                                            "Missing/ambiguous packaged preview for ${face.id}"
                                        )
                                require(one.size in 1..(4L shl 20)) { "Preview exceeds bounds" }
                                raw.getInputStream(one).use { stream ->
                                    stream.readNBytes(one.size.toInt()).also {
                                        require(it.size == one.size.toInt() && stream.read() == -1)
                                    }
                                }
                            }
                        if (!MessageDigest.isEqual(preview, asset)) {
                            finding(
                                Severity.ERROR,
                                "STALE_CATALOGUE_PREVIEW",
                                face.id,
                                "Signed catalogue preview bytes differ from bundled WatchFaceInfo drawable",
                            )
                            error("Stale preview violates catalogue contract: ${face.id}")
                        }
                        finding(
                            Severity.INFO,
                            "PREVIEW_BYTES_BOUND",
                            face.id,
                            "Catalogue PNG equals bundled preview; runtime picker rendering remains unverified",
                        )
                        PackageVerifier.verify(
                                temp,
                                PackageLimits(
                                    requireGeneratedAssets = false,
                                    requireCredits = true,
                                ),
                            )
                            .forEach { findings += it.copy(location = "${face.id}:${it.location}") }
                    } finally {
                        Files.deleteIfExists(temp)
                    }
                    val data = index.loadRawFace(face.id, transport)
                    findings +=
                        TuckProofVerifier.verify(face.id, tuck[face.id].orEmpty(), data.resources)
                    val originalCredits =
                        data.resources.filter { it.path.endsWith("/CREDITS-ORIGINAL.md") }
                    if (originalCredits.isEmpty())
                        finding(
                            Severity.ERROR,
                            "ORIGINAL_CREDITS_ABSENT",
                            face.id,
                            "No indexed original concept credits",
                        )
                    for (prefix in
                        listOf(
                            "adb/${face.id}/2/",
                            "adb/${face.id}/3/",
                            "adb/${face.id}/4/",
                            "adb/${face.id}/5/",
                            "link/${face.id}/4/",
                            "link/${face.id}/5/",
                        )) {
                        val children = hashes.keys.filter { it.startsWith(prefix) }
                        require(
                            children.contains(prefix + "AndroidManifest.xml") &&
                                children.contains(prefix + "resources.arsc")
                        ) {
                            "Missing prelinked resources: $prefix"
                        }
                        require(
                            children.all {
                                it.removePrefix(prefix) in
                                    setOf("AndroidManifest.xml", "resources.arsc") ||
                                    it.removePrefix(prefix).startsWith("res/xml/")
                            }
                        ) {
                            "Unexpected linked item: $prefix"
                        }
                        allowed += children
                    }
                    if (scene) {
                        val xml = data.resources.single { it.path == "res/raw/watchface.xml" }.bytes
                        SceneVerifier.verify(xml, scenarioBudget).forEach { f ->
                            if (findings.size < 20000)
                                findings += f.copy(location = "${face.id}:${f.location}")
                        }
                    }
                }
                require(allowed == hashes.keys) { "Unexpected signed WHC entries" }
                if (!scene)
                    findings +=
                        Finding(
                            Severity.BLOCKED,
                            "WHC_SCENE_NOT_RUN",
                            file.toString(),
                            "Scene analysis explicitly disabled; structural proof only",
                        )
                if (findings.size >= 20000)
                    findings +=
                        Finding(
                            Severity.BLOCKED,
                            "WHC_FINDING_LIMIT",
                            file.toString(),
                            "Finding budget reached; results incomplete",
                        )
                finding(
                    Severity.INFO,
                    "WHC_FACES",
                    file.toString(),
                    "${index.entries.size} verified indexed bundles and preview resources",
                )
            }
        } catch (e: Exception) {
            findings +=
                Finding(
                    Severity.ERROR,
                    "WHC_INVALID",
                    file.toString(),
                    e.message?.take(500) ?: e.javaClass.simpleName,
                )
        }
        return findings
    }
}
