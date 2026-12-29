// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.ZipFile
import studio.sysrv.awa.CollectionFile
import studio.sysrv.fastwwf.Compiler
import studio.sysrv.fastwwf.DataProfile
import studio.sysrv.fastwwf.LoweringOptions
import studio.sysrv.fastwwf.WffVersion
import studio.sysrv.wearopt.Tuck
import studio.sysrv.wearos.catalogue.VerificationStatus
import studio.sysrv.wearos.toolkit.ManifestProfiles

/**
 * Independent consumer of the producer's WEARBUILD1 wire receipt. It reopens the authenticated WHC
 * and built APK and reconstructs expected byte identities. Receipts are diagnostic attestations,
 * not signatures or screenshot evidence.
 */
object PipelineReceiptVerifier {
    private val hex = Regex("[0-9a-f]{64}")
    private val safe = Regex("[A-Za-z0-9_./-]{1,240}")
    private val keys =
        listOf(
            "face",
            "indexSha256",
            "wff",
            "fidelity",
            "expectedLoweredXmlSha256",
            "loweredXmlSha256",
            "customizedXmlSha256",
            "optimizedImages",
            "route",
            "apkSha256",
            "apkBytes",
            "package",
            "versionCode",
        )
    private val stages = listOf("source", "optimized", "packedInput")
    private const val maxBytes = 128L * 1024 * 1024
    private const val xmlPath = "res/raw/watchface.xml"
    private const val profilePath = "assets/fastwwf-profile.tsv"

    private fun sha(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            "%02x".format(it.toInt() and 255)
        }

    private fun digest(path: Path): String {
        require(Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.size(path) in 1..maxBytes)
        val d = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
            val b = ByteArray(65536)
            while (true) {
                val n = input.read(b)
                if (n < 0) break
                d.update(b, 0, n)
            }
        }
        return d.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private data class Entry(val bytes: Long, val hash: String)

    private data class Stage(val manifest: Entry, val files: Map<String, Entry>)

    private data class Receipt(
        val fields: Map<String, String>,
        val stage: Map<String, Stage>,
        val actual: Map<String, Entry>,
    )

    private fun e(bytes: ByteArray) = Entry(bytes.size.toLong(), sha(bytes))

    private fun canonicalNum(v: String, max: Long): Long {
        require(v.matches(Regex("0|[1-9][0-9]{0,11}"))) { "Invalid canonical integer" }
        return v.toLong().also { require(it <= max) }
    }

    private fun path(v: String): String = v.also {
        require(
            it.matches(safe) && it.split('/').all { x -> x.isNotEmpty() && x != "." && x != ".." }
        ) {
            "Unsafe receipt path"
        }
    }

    private fun entry(size: String, hash: String) =
        Entry(canonicalNum(size, 64L * 1024 * 1024), hash.also { require(it.matches(hex)) })

    private fun readReceipt(p: Path): Receipt {
        require(Files.isRegularFile(p, NOFOLLOW_LINKS) && Files.size(p) in 100..8L * 1024 * 1024) {
            "Receipt size or input invalid"
        }
        val text =
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(Files.readAllBytes(p)))
                .toString()
        require(
            text.endsWith('\n') && text.none { it.isISOControl() && it != '\t' && it != '\n' }
        ) {
            "Noncanonical receipt text"
        }
        val lines = text.dropLast(1).split('\n')
        require(lines.size in 17..17000 && lines.first() == "WEARBUILD1") {
            "Unsupported or oversized receipt"
        }
        var at = 1
        val fields = linkedMapOf<String, String>()
        for (key in keys) {
            val row = lines[at++].split('\t')
            require(row.size == 2 && row[0] == key && row[1].isNotEmpty()) {
                "Missing or unordered receipt field $key"
            }
            fields[key] = row[1]
        }
        for (key in
            listOf(
                "indexSha256",
                "expectedLoweredXmlSha256",
                "loweredXmlSha256",
                "customizedXmlSha256",
                "apkSha256",
            )) require(hex.matches(fields.getValue(key))) { "Invalid digest field $key" }
        require(fields.getValue("face").matches(Regex("[a-z0-9][a-z0-9_-]{0,63}")))
        require(
            fields.getValue("wff") in setOf("2", "3", "4", "5") &&
                fields.getValue("fidelity") in setOf("EXACT", "DEGRADED")
        )
        require(fields.getValue("route") in setOf("WATCH_FACE_PUSH", "USER_AUTHORIZED_INSTALL"))
        require(
            fields
                .getValue("package")
                .matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")) &&
                fields.getValue("package").length <= 128
        )
        require(
            canonicalNum(fields.getValue("apkBytes"), maxBytes) > 0 &&
                canonicalNum(fields.getValue("versionCode"), Int.MAX_VALUE.toLong()) > 0
        )
        canonicalNum(fields.getValue("optimizedImages"), 4096)
        fun rows(prefix: String, stage: String? = null): Map<String, Entry> {
            val out = linkedMapOf<String, Entry>()
            var last = ""
            var total = 0L
            while (at < lines.size && lines[at].startsWith("$prefix\t")) {
                val t = lines[at++].split('\t')
                val i = if (stage == null) 1 else 2
                require(t.size == i + 3 && (stage == null || t[1] == stage)) {
                    "Invalid resource-stage row"
                }
                val pth = path(t[i])
                require(pth > last && out.size < 4098) {
                    "Duplicate, unordered or excessive resource paths"
                }
                last = pth
                val ent = entry(t[i + 1], t[i + 2])
                total += ent.bytes
                require(total <= maxBytes)
                out[pth] = ent
            }
            require(
                out.isNotEmpty() &&
                    out.keys.map { it.lowercase(java.util.Locale.ROOT) }.toSet().size == out.size
            ) {
                "Empty or collision-prone stage inventory"
            }
            return out
        }
        val stage = linkedMapOf<String, Stage>()
        for (name in stages) {
            val t = lines[at++].split('\t')
            require(
                t.size == 5 &&
                    t[0] == "stage" &&
                    t[1] == name &&
                    hex.matches(t[2]) &&
                    hex.matches(t[4])
            )
            val size = canonicalNum(t[3], maxBytes)
            val files = rows("resource", name)
            val mn = size - files.values.sumOf { it.bytes }
            require(mn in 1..(256L * 1024))
            val canonical = buildString {
                append("manifest\t$mn\t${t[2]}\n")
                for ((p, v) in files) append("$p\t${v.bytes}\t${v.hash}\n")
            }
            require(sha(canonical.toByteArray(Charsets.UTF_8)) == t[4]) {
                "Receipt inventory digest invalid: $name"
            }
            stage[name] = Stage(Entry(mn, t[2]), files)
        }
        val actual = rows("apkEntry")
        require(at == lines.size) { "Trailing receipt content" }
        return Receipt(fields, stage, actual)
    }

    internal fun checkOne(apk: Path, receiptPath: Path, source: CollectionFile): List<Finding> {
        val findings = mutableListOf<Finding>()
        try {
            val r = readReceipt(receiptPath)
            val f = r.fields
            fun field(k: String) = f.getValue(k)
            val face =
                source.faces.singleOrNull { it.id == field("face") } ?: error("Unknown signed face")
            val wff = field("wff").toInt()
            val route = if (field("route") == "WATCH_FACE_PUSH") "link" else "adb"
            require(route != "link" || wff >= 4) { "Push route requires WFF4+" }
            val expectedPkg =
                if (route == "link") face.pkg else face.pkg.replace(".watchfacepush.", ".local.")
            require(
                field("package") == expectedPkg &&
                    field("versionCode").toInt() == face.entry.versionCode
            ) {
                "Package/version receipt differs from signed catalogue"
            }
            require(field("indexSha256") == source.catalog.indexSha256) {
                "Receipt belongs to a different authenticated index"
            }
            val compat = face.entry.compatibility.single { it.wffVersion == wff }
            require(apk.fileName.toString() == "${face.id}-${compat.apiLevel}.apk") {
                "Filename must identify the actual explicit face/API profile"
            }
            val fidelity =
                when (compat.status) {
                    VerificationStatus.VERIFIED_EXACT -> "EXACT"
                    VerificationStatus.VERIFIED_DEGRADED -> "DEGRADED"
                    else -> error("Signed profile unavailable")
                }
            require(
                fidelity == field("fidelity") &&
                    compat.xmlSha256 == field("expectedLoweredXmlSha256") &&
                    compat.xmlSha256 == field("loweredXmlSha256")
            ) {
                "Wrong signed fidelity/profile digest"
            }
            val raw = source.catalog.loadRawFace(face.id, source)
            val original = raw.resources.associate { it.path to it.bytes }
            val sourceStage = Stage(e(raw.androidManifest), original.mapValues { e(it.value) })
            require(sourceStage == r.stage.getValue("source")) {
                "Source stage differs from authenticated raw bundle"
            }
            val profile =
                if (wff < 4) original[profilePath]?.let { DataProfile.parse(it) } else null
            val lowered =
                Compiler.lower(
                    original.getValue(xmlPath),
                    WffVersion.fromNumber(wff),
                    LoweringOptions(allowLossy = fidelity == "DEGRADED", profile = profile),
                )
            val loweredXml = lowered.xml
            require(
                lowered.success &&
                    loweredXml != null &&
                    sha(loweredXml) == field("loweredXmlSha256") &&
                    (fidelity != "EXACT" || lowered.exact)
            ) {
                "FastWWF output no longer reproduces signed profile"
            }
            val optimized = r.stage.getValue("optimized")
            val packed = r.stage.getValue("packedInput")
            val adapted = ManifestProfiles.adapt(raw.androidManifest, wff)
            if (optimized.manifest != e(adapted))
                findings +=
                    Finding(
                        Severity.BLOCKED,
                        "RECEIPT_HOST_MANIFEST_SERIALIZATION",
                        face.id,
                        "Manifest byte serialization differs on this host; binary manifest still checked against signed object.",
                    )
            val expectedPackedManifest =
                adapted.decodeToString().replace(face.entry.packageId, expectedPkg).toByteArray()
            if (packed.manifest != e(expectedPackedManifest))
                findings +=
                    Finding(
                        Severity.BLOCKED,
                        "RECEIPT_PACKED_MANIFEST_SERIALIZATION",
                        face.id,
                        "Prepared manifest serialization differs on this host; signed binary manifest checked separately.",
                    )
            require(optimized.files.keys == original.keys - profilePath) {
                "Unexpected addition/removal before package preparation"
            }
            require(optimized.files.getValue(xmlPath) == e(loweredXml)) {
                "Optimized stage XML does not match signed lowered output"
            }
            require(
                Files.isRegularFile(apk, NOFOLLOW_LINKS) &&
                    Files.size(apk) == field("apkBytes").toLong() &&
                    digest(apk) == field("apkSha256")
            ) {
                "APK digest/size differs from receipt"
            }
            ZipFile(apk.toFile()).use { z ->
                require(z.size() in 1..4098) { "APK entry count exceeds limit" }
                var total = 0L
                val contents = linkedMapOf<String, Entry>()
                for (a in z.entries().asSequence()) {
                    path(a.name)
                    require(
                        !a.isDirectory &&
                            a.size in 0..(32L * 1024 * 1024) &&
                            a.method in setOf(0, 8)
                    ) {
                        "Unsafe APK entry"
                    }
                    require(a.name !in contents)
                    total += a.size
                    require(total <= maxBytes) { "APK expansion bound" }
                    val data =
                        z.getInputStream(a).use {
                            it.readNBytes(a.size.toInt()).also { b ->
                                require(b.size.toLong() == a.size && it.read() == -1)
                            }
                        }
                    contents[a.name] = e(data)
                }
                require(contents == r.actual) { "APK entries differ from recorded identities" }
                fun read(n: String): ByteArray {
                    val en = z.getEntry(n) ?: error("APK resource missing: $n")
                    return z.getInputStream(en).use {
                        it.readNBytes(en.size.toInt()).also { b ->
                            require(b.size.toLong() == en.size && it.read() == -1)
                        }
                    }
                }
                fun packedPath(p: String) =
                    if (p.startsWith("res/drawable-nodpi/")) p.replace("nodpi/", "nodpi-v4/") else p
                var changeCount = 0
                for ((p, bytes) in original) {
                    if (p == profilePath || p == xmlPath) continue
                    val now = optimized.files.getValue(p)
                    val before = e(bytes)
                    if (now != before) {
                        require(
                            p.startsWith("res/drawable") &&
                                p.endsWith(".png") &&
                                now.bytes < before.bytes
                        ) {
                            "Unexpected resource change: $p"
                        }
                        val converted = read(packedPath(p))
                        require(e(converted) == now && Tuck.verifyExactPng(bytes, converted)) {
                            "Tuck change not independently proven exact: $p"
                        }
                        changeCount++
                    }
                }
                require(changeCount == field("optimizedImages").toInt()) {
                    "Incorrect Tuck changed count"
                }
                val expected =
                    optimized.files
                        .filterKeys { it.startsWith("res/") }
                        .mapKeys { packedPath(it.key) }
                        .toMutableMap()
                val notice = ByteArrayOutputStream()
                raw.resources
                    .filter { it.path.startsWith("assets/") && it.path != profilePath }
                    .forEach {
                        notice.write(("\n---- " + it.path + " ----\n").toByteArray())
                        notice.write(it.bytes)
                    }
                expected["res/raw/awa_licenses.txt"] = e(notice.toByteArray())
                expected[xmlPath] = e(read(xmlPath))
                require(
                    expected == packed.files &&
                        expected.getValue(xmlPath).hash == field("customizedXmlSha256")
                ) {
                    "Awa package preparation altered unexpected resources or XML receipt differs"
                }
                val prefix = "$route/${face.id}/$wff/"
                val expectedApk =
                    expected
                        .filterKeys { !it.startsWith("res/values") }
                        .mapValues { (n, v) ->
                            if (n.startsWith("res/xml/")) e(source.bytes(prefix + n)) else v
                        }
                        .toMutableMap()
                expectedApk["AndroidManifest.xml"] = e(source.bytes(prefix + "AndroidManifest.xml"))
                expectedApk["resources.arsc"] = e(source.bytes(prefix + "resources.arsc"))
                require(expectedApk == contents) {
                    "APK files/table/manifest not exactly derived from bound input and signed linker objects"
                }
            }
            // The XML identity is checked, not the user's intended private customization.
            // Official validators and scene/render checks remain separate explicit stages.
            findings +=
                Finding(
                    Severity.INFO,
                    "RECEIPT_CHAIN_BOUND",
                    apk.fileName.toString(),
                    "Authenticated catalogue -> WFF$wff $fidelity -> Tuck exact PNG -> prepared resources -> exact linked APK entries; receipt not a signature or device proof.",
                    field("apkSha256"),
                )
        } catch (ex: Exception) {
            findings +=
                Finding(
                    Severity.ERROR,
                    "RECEIPT_CHAIN_INVALID",
                    apk.fileName.toString(),
                    ex.message ?: ex.javaClass.simpleName,
                )
        }
        return findings
    }

    fun matrix(
        directory: Path,
        whc: Path,
        key: Path,
        minRevision: Long,
        official: OfficialTools?,
        requireComplete: Boolean = true,
        toolLock: Path? = null,
        sceneBudget: Int = 0,
    ): List<Finding> {
        require(sceneBudget in 0..4096)
        require(
            Files.isDirectory(directory, NOFOLLOW_LINKS) &&
                Files.isRegularFile(whc, NOFOLLOW_LINKS) &&
                Files.isRegularFile(key, NOFOLLOW_LINKS) &&
                Files.size(key) in 32..4096
        )
        val files = Files.list(directory).use { it.limit(1100).toList() }
        require(files.size < 1100)
        val apks = files.filter { it.fileName.toString().endsWith(".apk") }.sorted()
        val receipts = files.filter { it.fileName.toString().endsWith(".receipt.tsv") }
        require(apks.isNotEmpty() && apks.size <= 1024)
        val findings = mutableListOf<Finding>()
        val expectedReceipts =
            apks.map { it.fileName.toString().removeSuffix(".apk") + ".receipt.tsv" }.toSet()
        if (receipts.map { it.fileName.toString() }.toSet() != expectedReceipts)
            findings +=
                Finding(
                    Severity.ERROR,
                    "RECEIPT_MATRIX_PAIRING",
                    directory.toString(),
                    "Missing or orphan receipt",
                )
        val trust = official?.let { ToolTrust.check(it, null, toolLock) }.orEmpty()
        findings += trust
        val approved = mutableListOf<Pair<Path, Receipt>>()
        CollectionFile.load(whc.toFile(), Files.readAllBytes(key)).use { store ->
            require(store.revision >= minRevision) { "Catalogue revision rollback" }
            store.verifyAll()
            if (store.hasSignedObject("tuck-proof.tsv")) {
                val grouped =
                    TuckProofVerifier.parse(store.bytes("tuck-proof.tsv")).groupBy { it.face }
                require(grouped.keys.all { store.catalog.find(it) != null }) {
                    "Tuck proof references unknown face"
                }
                for ((id, rows) in grouped) {
                    val raw = store.catalog.loadRawFace(id, store)
                    findings += TuckProofVerifier.verify(id, rows, raw.resources)
                }
            }
            val expected =
                store.faces
                    .flatMap { face ->
                        face.entry.compatibility
                            .filter {
                                it.status in
                                    setOf(
                                        VerificationStatus.VERIFIED_EXACT,
                                        VerificationStatus.VERIFIED_DEGRADED,
                                    )
                            }
                            .map { "${face.id}-${it.apiLevel}.apk" }
                    }
                    .toSet()
            val actual = apks.map { it.fileName.toString() }.toSet()
            if (requireComplete && actual != expected)
                findings +=
                    Finding(
                        Severity.BLOCKED,
                        "RECEIPT_MATRIX_COVERAGE",
                        directory.toString(),
                        "Requested full explicit WFF2–5 matrix differs from available signed profiles. Missing ${(expected-actual).size}; unexpected ${(actual-expected).size}.",
                    )
            for (apk in apks) {
                val rp =
                    directory.resolve(apk.fileName.toString().removeSuffix(".apk") + ".receipt.tsv")
                val result = checkOne(apk, rp, store)
                findings += result
                if (
                    result.any { it.code == "RECEIPT_CHAIN_BOUND" } &&
                        result.none { it.severity == Severity.ERROR }
                )
                    approved += apk to readReceipt(rp)
            }
        }
        if (official != null && trust.none { it.severity != Severity.INFO } || sceneBudget > 0) {
            // Reuse only successfully bound artifacts. Official validators are isolated
            // subprocesses; bounded concurrency limits closed-tool resource contention.
            val pool = java.util.concurrent.Executors.newFixedThreadPool(3)
            try {
                val tasks = approved.map { (apk, record) ->
                    pool.submit(
                        java.util.concurrent.Callable<List<Finding>> {
                            val checked = mutableListOf<Finding>()
                            try {
                                require(digest(apk) == record.fields.getValue("apkSha256")) {
                                    "APK changed after receipt proof"
                                }
                                if (
                                    official != null && trust.none { it.severity != Severity.INFO }
                                ) {
                                    val o =
                                        PackageVerifier.verifyOfficial(
                                            apk,
                                            record.fields.getValue("wff").toInt(),
                                            official,
                                        )
                                    checked +=
                                        if (
                                            record.fields.getValue("route") ==
                                                "USER_AUTHORIZED_INSTALL"
                                        )
                                            o.filterNot { it.code == "OFFICIAL_PUSH" }
                                        else o
                                }
                                if (sceneBudget > 0) {
                                    val actualXml =
                                        ZipFile(apk.toFile()).use { z ->
                                            val en = z.getEntry(xmlPath) ?: error("Missing WFF XML")
                                            require(en.size in 1..(16L shl 20))
                                            z.getInputStream(en).use {
                                                it.readNBytes(en.size.toInt()).also { b ->
                                                    require(
                                                        b.size.toLong() == en.size &&
                                                            it.read() == -1
                                                    )
                                                }
                                            }
                                        }
                                    require(
                                        sha(actualXml) ==
                                            record.fields.getValue("customizedXmlSha256")
                                    )
                                    checked +=
                                        SceneVerifier.verify(actualXml, sceneBudget).map {
                                            it.copy(
                                                location =
                                                    apk.fileName.toString() + ":" + it.location
                                            )
                                        }
                                }
                                require(digest(apk) == record.fields.getValue("apkSha256")) {
                                    "APK changed during validation"
                                }
                            } catch (ex: Exception) {
                                checked +=
                                    Finding(
                                        Severity.ERROR,
                                        "RECEIPT_VALIDATION_INPUT",
                                        apk.fileName.toString(),
                                        ex.message ?: "Validation input changed",
                                    )
                            }
                            checked
                        }
                    )
                }
                for (task in tasks) findings += task.get()
            } finally {
                pool.shutdownNow()
            }
        }
        if (sceneBudget == 0)
            findings +=
                Finding(
                    Severity.INFO,
                    "RECEIPT_SCENE_SCOPE",
                    directory.toString(),
                    "Scene semantic analysis not requested; receipt result only covers byte provenance and requested external checks.",
                )
        if (official == null)
            findings +=
                Finding(
                    Severity.BLOCKED,
                    "RECEIPT_OFFICIAL_NOT_RUN",
                    directory.toString(),
                    "Byte-chain verified separately; APK signature/alignment/schema/memory/Push validation not requested.",
                )
        findings +=
            Finding(
                Severity.INFO,
                "RECEIPT_MATRIX",
                directory.toString(),
                "${apks.size} actual APK/receipt pairs checked. No device or user-intent claim.",
            )
        return findings
    }
}
