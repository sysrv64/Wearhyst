/* SPDX-License-Identifier: Apache-2.0 */
package studio.sysrv.fastwwf

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Base64
import org.w3c.dom.Document
import org.w3c.dom.Element

/**
 * Data-only, fingerprint-bound profile reader. The file is declarative, not loaded/executed code.
 * Caller must authenticate its provenance and audit equivalence; the compiler verifies exact
 * source/old-expression checksums and structural invariants, not mathematical equivalence of
 * arbitrary data.
 *
 * UTF-8 TSV: FASTWWF_PROFILE<TAB>1<TAB>sourceSha256<TAB>base64(name) R <ref> <old expression hash>
 * <base64 replacement> E <old expression hash> <base64 replacement> X <intermediate XML hash>
 * <base64 XML> (exclusive structural payload).
 */
class DataProfile
private constructor(
    val sourceSha256: String,
    val name: String,
    private val refs: Map<String, Rewrite>,
    private val expressions: Map<String, String>,
    private val intermediate: ByteArray?,
) : CompatibilityProfile {
    private data class Rewrite(val oldSha256: String, val value: String)

    override fun supports(sourceSha256: String, target: WffVersion): Boolean =
        target.number < 4 && this.sourceSha256 == sourceSha256

    override fun rewrite(
        document: Document,
        sourceSha256: String,
        target: WffVersion,
    ): ProfileApplication {
        require(supports(sourceSha256, target)) { "Profile does not match source fingerprint" }
        val root = document.documentElement
        if (intermediate != null) {
            val session = Session(target, LoweringOptions())
            val modified = SecureXml.parse(intermediate, session).documentElement
            require(structuralInventory(root) == structuralInventory(modified)) {
                "Structural profile changes settings, slot definitions, metadata, or asset inventory"
            }
            document.replaceChild(document.importNode(modified, true), root)
            return ProfileApplication(
                sourceSha256,
                name,
                "Applied trusted source-bound intermediate XML.",
                true,
                1,
            )
        }
        var count = 0
        for (ref in root.descendants().filter { it.tagName == "Reference" }) {
            val rewrite = refs[ref.attr("name")] ?: continue
            val owner = ref.up() ?: error("Profile Reference has no owner")
            val tr =
                owner.children("Transform").singleOrNull { it.attr("target") == ref.attr("source") }
                    ?: error("Profile Reference source transform missing")
            val old = tr.attr("value") ?: error("Profile source expression missing")
            require(digest(old.toByteArray(Charsets.UTF_8)) == rewrite.oldSha256) {
                "Reference expression hash mismatch"
            }
            tr.setAttribute("value", rewrite.value)
            count++
        }
        require(count == refs.size) { "Profile Reference inventory mismatch" }
        val used = mutableSetOf<String>()
        if (expressions.isNotEmpty())
            for (e in root.descendants()) {
                for (i in 0 until e.attributes.length) {
                    val at = e.attributes.item(i)
                    val key = digest(at.nodeValue.toByteArray(Charsets.UTF_8))
                    if (key in expressions) {
                        at.nodeValue = expressions.getValue(key)
                        used += key
                    }
                }
                if (e.tagName == "Expression") {
                    val key = digest(e.textContent.toByteArray(Charsets.UTF_8))
                    if (key in expressions) {
                        e.textContent = expressions.getValue(key)
                        used += key
                    }
                }
            }
        require(used.size == expressions.size) { "Profile expression inventory mismatch" }
        return ProfileApplication(
            sourceSha256,
            name,
            "Applied $count fingerprinted reference rules and ${used.size} expression rules.",
            true,
            count + used.size,
        )
    }

    private fun structuralInventory(root: Element): List<String> {
        fun attrs(e: Element) =
            (0 until e.attributes.length)
                .map { e.attributes.item(it) }
                .sortedBy { it.nodeName }
                .joinToString("|") { it.nodeName + "=" + it.nodeValue }
        fun tree(e: Element): String =
            e.tagName +
                "[" +
                attrs(e) +
                "]" +
                e.children().joinToString("{", "}") { tree(it) } +
                if (e.children().isEmpty()) e.textContent.trim() else ""
        val settings = root.children("UserConfigurations").map(::tree)
        val metadata = root.children("Metadata").map(::tree)
        val slots =
            root
                .children("Scene")
                .flatMap { it.descendants() }
                .filter { it.tagName == "ComplicationSlot" }
                .map {
                    attrs(it) +
                        "|" +
                        it.children()
                            .filter { c ->
                                c.tagName.startsWith("Bounding") ||
                                    c.tagName == "DefaultProviderPolicy"
                            }
                            .joinToString("|", transform = ::tree) +
                        it.children("Complication").joinToString("|") { c -> c.attr("type") ?: "" }
                }
        val resources =
            root
                .descendants()
                .flatMap { e ->
                    (0 until e.attributes.length)
                        .map { e.attributes.item(it) }
                        .filter { it.nodeName in setOf("resource", "thumbnail", "icon", "family") }
                        .map { it.nodeName + "=" + it.nodeValue }
                }
                .sorted()
        return listOf(attrs(root)) + settings + metadata + slots + resources
    }

    companion object {
        private const val MAX_BYTES = 8 * 1024 * 1024
        private val sha = Regex("[0-9a-f]{64}")

        private fun utf8(b: ByteArray) =
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(b))
                .toString()

        @JvmStatic
        fun parse(bytes: ByteArray): DataProfile {
            require(bytes.size <= MAX_BYTES) { "Profile exceeds 8 MiB" }
            val lines =
                utf8(bytes).split('\n').map { it.removeSuffix("\r") }.filter { it.isNotEmpty() }
            require(lines.size in 2..10_001) { "Invalid profile line count" }
            fun decode(text: String): ByteArray =
                Base64.getDecoder().decode(text).also {
                    require(it.size <= MAX_BYTES) { "Profile payload too large" }
                }
            val header = lines[0].split('\t')
            require(
                header.size == 4 &&
                    header[0] == "FASTWWF_PROFILE" &&
                    header[1] == "1" &&
                    sha.matches(header[2])
            ) {
                "Invalid profile header"
            }
            val name = utf8(decode(header[3]))
            require(name.isNotBlank() && name.length <= 256 && !name.contains('\u0000'))
            val refs = LinkedHashMap<String, Rewrite>()
            val expressions = LinkedHashMap<String, String>()
            var intermediate: ByteArray? = null
            fun expr(v: String): String =
                utf8(decode(v)).also {
                    require(it.length in 1..262_144 && !it.contains('\u0000')) {
                        "Invalid profile expression"
                    }
                }
            for (line in lines.drop(1)) {
                val f = line.split('\t')
                when (f.firstOrNull()) {
                    "R" -> {
                        require(
                            f.size == 4 &&
                                f[1].matches(Regex("[A-Za-z0-9_.-]{1,120}")) &&
                                sha.matches(f[2])
                        ) {
                            "Malformed R rule"
                        }
                        require(refs.put(f[1], Rewrite(f[2], expr(f[3]))) == null) {
                            "Duplicate R rule"
                        }
                    }
                    "E" -> {
                        require(f.size == 3 && sha.matches(f[1])) { "Malformed E rule" }
                        require(expressions.put(f[1], expr(f[2])) == null) { "Duplicate E rule" }
                    }
                    "X" -> {
                        require(f.size == 3 && sha.matches(f[1]) && intermediate == null) {
                            "Malformed X rule"
                        }
                        val data = decode(f[2])
                        require(digest(data) == f[1]) { "Intermediate XML hash mismatch" }
                        intermediate = data
                    }
                    else -> throw IllegalArgumentException("Unknown profile operation")
                }
            }
            require(intermediate == null || refs.isEmpty() && expressions.isEmpty()) {
                "Structural payload must be exclusive"
            }
            require(intermediate != null || refs.isNotEmpty() || expressions.isNotEmpty()) {
                "Empty profile"
            }
            return DataProfile(header[2], name, refs.toMap(), expressions.toMap(), intermediate)
        }
    }
}
