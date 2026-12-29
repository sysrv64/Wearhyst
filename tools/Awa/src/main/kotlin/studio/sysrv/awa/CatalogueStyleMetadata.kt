// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.awa

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Collections
import java.util.Locale

/** Editorial metadata, not compatibility evidence or an authorization to install. */
data class SignedCatalogueStyle(
    val id: String,
    val english: String,
    val russian: String,
    val chinese: String,
    val faceIds: Set<String>,
) {
    fun label(locale: Locale): String =
        when (locale.language) {
            "ru" -> russian
            "zh" -> chinese
            else -> english
        }
}

private val styleIdPattern = Regex("[a-z][a-z0-9-]{0,31}")
private val base64LabelPattern = Regex("[A-Za-z0-9_-]{1,1024}")
const val MAX_STYLE_BYTES = 512 * 1024

private fun strictUtf8(bytes: ByteArray): String =
    StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes))
        .toString()

private fun decodeStyleLabel(value: String, maxLength: Int = 64): String {
    require(base64LabelPattern.matches(value)) { "Invalid encoded style label" }
    val bytes = Base64.getUrlDecoder().decode(value)
    // Refuse ambiguous encodings and bidi/control characters in a trusted UI label.
    require(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) == value)
    val text = strictUtf8(bytes)
    require(text.length in 1..(maxLength * 2) && text.codePointCount(0, text.length) <= maxLength)
    require(
        text == text.trim() &&
            text.codePoints().noneMatch {
                val category = Character.getType(it)
                category == Character.CONTROL.toInt() ||
                    category == Character.FORMAT.toInt() ||
                    category == Character.SURROGATE.toInt()
            }
    ) {
        "Invalid style label"
    }
    return text
}

/**
 * The caller must provide bytes authenticated by the WHC1 signature and its SHA-256 inventory. A
 * malformed signed style object fails closed; it is never allowed to silently replace valid cached
 * catalogue metadata.
 */
fun parseCatalogueStyles(
    bytes: ByteArray,
    knownFaceIds: Set<String>,
): List<SignedCatalogueStyle> {
    require(bytes.size in 5..MAX_STYLE_BYTES)
    require(knownFaceIds.size in 1..256)
    val text = strictUtf8(bytes)
    require(text.endsWith('\n') && '\r' !in text)
    val rows = text.dropLast(1).split('\n')
    require(rows.first() == "WHS1" && rows.size <= 33)
    val seen = HashSet<String>()
    return Collections.unmodifiableList(
        rows.drop(1).map { row ->
            val fields = row.split('\t')
            require(fields.size == 5)
            val id = fields[0]
            require(styleIdPattern.matches(id) && id != "all" && seen.add(id))
            val members = fields[4].split(',')
            require(members.size in 1..256 && members == members.distinct().sorted())
            require(members.all { it in knownFaceIds })
            SignedCatalogueStyle(
                id,
                decodeStyleLabel(fields[1]),
                decodeStyleLabel(fields[2]),
                decodeStyleLabel(fields[3]),
                Collections.unmodifiableSet(members.toSet()),
            )
        }
    )
}

/** Read optional, authenticated face descriptions without downloading bundles. */
fun parseCatalogueDescriptions(
    bytes: ByteArray,
    knownFaceIds: Set<String>,
): Map<String, String> {
    require(bytes.size in 5..MAX_STYLE_BYTES)
    require(knownFaceIds.size in 1..256)
    val text = strictUtf8(bytes)
    require(text.endsWith('\n') && '\r' !in text)
    val rows = text.dropLast(1).split('\n')
    require(rows.first() == "WHD1" && rows.size == knownFaceIds.size + 1)
    val descriptions = linkedMapOf<String, String>()
    var previous = ""
    for (row in rows.drop(1)) {
        val fields = row.split('\t')
        require(fields.size == 2)
        val id = fields[0]
        require(id in knownFaceIds && id > previous)
        previous = id
        descriptions[id] = decodeStyleLabel(fields[1], 160)
    }
    require(descriptions.keys == knownFaceIds)
    return Collections.unmodifiableMap(descriptions)
}
