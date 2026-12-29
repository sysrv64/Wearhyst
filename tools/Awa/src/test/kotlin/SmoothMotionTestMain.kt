// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.awa

import java.io.ByteArrayInputStream
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import studio.sysrv.fastwwf.Compiler
import studio.sysrv.fastwwf.DataProfile
import studio.sysrv.fastwwf.LoweringOptions
import studio.sysrv.fastwwf.WffVersion
import studio.sysrv.wearos.toolkit.WatchProfile

/**
 * Test only: parse signed catalogue's complete tree and verify exact element changes, not just byte
 * substring replacement or aggregate counts.
 */
private fun parse(xml: ByteArray): Element =
    DocumentBuilderFactory.newInstance()
        .apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            isExpandEntityReferences = false
        }
        .newDocumentBuilder()
        .parse(ByteArrayInputStream(xml))
        .documentElement

private fun children(n: Element): List<Element> =
    (0 until n.childNodes.length).map { n.childNodes.item(it) }.filterIsInstance<Element>()

private fun compare(a: Element, b: Element, hidden: Boolean = false): Int {
    check(a.tagName == b.tagName)
    check(a.attributes.length == b.attributes.length)
    val active =
        hidden ||
            (a.tagName == "Group" &&
                children(a).any {
                    it.tagName == "Variant" &&
                        it.getAttribute("mode") == "AMBIENT" &&
                        it.getAttribute("target") == "alpha" &&
                        it.getAttribute("value") == "0"
                })
    var changed = 0
    for (i in 0 until a.attributes.length) {
        val attr = a.attributes.item(i)
        val v = b.getAttribute(attr.nodeName)
        if (v != attr.nodeValue) {
            check(active && a.tagName == "Transform" && attr.nodeName == "value")
            check(v == attr.nodeValue.replace("[SECOND]", "[SECOND_MILLISECOND]"))
            changed++
        }
    }
    val at =
        (0 until a.childNodes.length)
            .map { a.childNodes.item(it) }
            .filter { it.nodeType in setOf(Node.TEXT_NODE, Node.CDATA_SECTION_NODE) }
            .joinToString("") { it.nodeValue }
            .trim()
    val bt =
        (0 until b.childNodes.length)
            .map { b.childNodes.item(it) }
            .filter { it.nodeType in setOf(Node.TEXT_NODE, Node.CDATA_SECTION_NODE) }
            .joinToString("") { it.nodeValue }
            .trim()
    check(at == bt)
    val ac = children(a)
    val bc = children(b)
    check(ac.size == bc.size)
    for (i in ac.indices) changed += compare(ac[i], bc[i], active)
    return changed
}

fun main() {
    val whc = File(requireNotNull(System.getenv("WEARHYST_CATALOGUE_FILE")))
    val pub = File(requireNotNull(System.getenv("WEARHYST_CATALOGUE_PUBLIC_KEY"))).readBytes()
    val expected =
        mapOf(
            "escapement" to 189,
            "folio" to 4,
            "orbit" to 6,
            "nodal" to 3,
            "sling" to 8,
            "sunshift" to 48,
            "flux" to 1,
        )
    CollectionFile.load(whc, pub).use { store ->
        for (face in store.faces) {
            val raw = store.catalog.loadRawFace(face.id, store)
            val xml = raw.resources.single { it.path == "res/raw/watchface.xml" }.bytes
            check(FaceCustomization.edit(xml, face, Options(), 4) === xml)
            val smooth = FaceCustomization.edit(xml, face, Options(), 4, smoothMotion = true)
            val n = expected[face.id] ?: 0
            check(SmoothMotion.supports(face.id) == (n > 0))
            if (n == 0) check(smooth === xml)
            else {
                check(
                    FaceCustomization.edit(smooth, face, Options(), 4, smoothMotion = true) ===
                        smooth
                )
                check(compare(parse(xml), parse(smooth)) == n) {
                    "Changed geometry count mismatch: ${face.id}"
                }
                // If an authored rule changes, fail closed instead of partially
                // changing a paired x/y geometry or a visible AOD group.
                val hiddenDrift =
                    xml.decodeToString()
                        .replace(
                            "mode=\"AMBIENT\" target=\"alpha\" value=\"0\"",
                            "mode=\"AMBIENT\" target=\"alpha\" value=\"255\"",
                        )
                        .toByteArray()
                check(!hiddenDrift.contentEquals(xml))
                check(
                    FaceCustomization.edit(hiddenDrift, face, Options(), 4, smoothMotion = true) ===
                        hiddenDrift
                )
                if (face.id == "escapement" || face.id == "sunshift") {
                    // Never accept a mix of old/new palette geometries. Entire
                    // historical plan variants must match, not loose counts.
                    val rawText = xml.decodeToString()
                    val mixed =
                        when (face.id) {
                            "escapement" ->
                                rawText.replaceFirst(
                                    "(161+158*[SECOND]/60.0)-4.4",
                                    "(161+158*[SECOND_MILLISECOND]/60.0)-4.4",
                                )
                            else ->
                                rawText.replaceFirst("Active_dark_violet", "Unrecognized_violet")
                        }.toByteArray()
                    check(!mixed.contentEquals(xml))
                    check(
                        FaceCustomization.edit(mixed, face, Options(), 4, smoothMotion = true) ===
                            mixed
                    )
                    val extraGroup =
                        rawText
                            .replaceFirst(
                                if (face.id == "escapement") "name=\"Ambient_sage\"" else "name=\"Ambient\"",
                                "name=\"Active_unreviewed\"",
                            )
                            .toByteArray()
                    check(!extraGroup.contentEquals(xml))
                    check(
                        FaceCustomization.edit(
                            extraGroup,
                            face,
                            Options(),
                            4,
                            smoothMotion = true,
                        ) === extraGroup
                    )
                    // Optional externally supplied historical catalogue source
                    // exercises the exact previously audited full XML, rather
                    // than a synthetic approximation. Its original digest is
                    // reported separately; current signed fixture stays mandatory.
                    System.getenv("WEARHYST_LEGACY_SOURCE")?.let { root ->
                        val folder = if (face.id == "escapement") "Escapement" else "Sunshift"
                        val legacy = File(root, "$folder/res/raw/watchface.xml").readBytes()
                        val editedLegacy =
                            FaceCustomization.edit(legacy, face, Options(), 4, smoothMotion = true)
                        val oldCount = if (face.id == "escapement") 186 else 32
                        check(compare(parse(legacy), parse(editedLegacy)) == oldCount)
                        println("PASS legacy source ${face.id}: $oldCount exact changes")
                    }
                }
                if (face.id == "flux") {
                    // The rotating marker is independent from the intentionally stepped
                    // accumulation and rollover beads. Drift in any audited discrete
                    // expression or the marker's named parent prevents optional rewriting.
                    val drifted =
                        xml.decodeToString()
                            .replaceFirst("[SECOND] == 0", "[SECOND] == 1")
                            .toByteArray()
                    check(!drifted.contentEquals(xml))
                    check(
                        FaceCustomization.edit(drifted, face, Options(), 4, smoothMotion = true) ===
                            drifted
                    )
                    val renamed =
                        xml.decodeToString()
                            .replaceFirst("Leading second", "Different marker")
                            .toByteArray()
                    check(!renamed.contentEquals(xml))
                    check(
                        FaceCustomization.edit(renamed, face, Options(), 4, smoothMotion = true) ===
                            renamed
                    )
                }
                // Audit the same lowered profile bytes consumed by Awa's phone APK builder.
                // The native XML test above is independent of this matrix.
                for (wff in 2..5) {
                    val candidate =
                        face.target(WatchProfile(32 + wff, pushApiAvailable = wff >= 4), wff)
                            ?: continue
                    val profile =
                        if (wff < 4)
                            raw.resources
                                .singleOrNull { it.path == "assets/fastwwf-profile.tsv" }
                                ?.let { DataProfile.parse(it.bytes) }
                        else null
                    val lowering =
                        Compiler.lower(
                            xml,
                            WffVersion.fromNumber(wff),
                            LoweringOptions(allowLossy = true, profile = profile),
                        )
                    val lowered = checkNotNull(lowering.xml)
                    check(lowering.success)
                    val modified =
                        FaceCustomization.edit(lowered, face, Options(), wff, smoothMotion = true)
                    val count = SmoothMotion.expectedChanges(face.id, wff)
                    if (count == 0) check(modified === lowered)
                    else {
                        check(compare(parse(lowered), parse(modified)) == count) {
                            "WFF$wff motion audit failed for ${face.id}"
                        }
                        check(
                            FaceCustomization.edit(
                                modified,
                                face,
                                Options(),
                                wff,
                                smoothMotion = true,
                            ) === modified
                        )
                    }
                    println(
                        "PASS ${face.id} WFF$wff: $count targeted active transforms (${candidate.fidelity})"
                    )
                }
            }
            println("PASS ${face.id}: $n targeted active transforms")
        }
    }
}
