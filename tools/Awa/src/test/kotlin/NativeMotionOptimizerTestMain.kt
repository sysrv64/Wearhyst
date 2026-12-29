// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.awa

import java.io.ByteArrayInputStream
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

private fun parse(bytes: ByteArray): Element =
    DocumentBuilderFactory.newInstance()
        .apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            isExpandEntityReferences = false
        }
        .newDocumentBuilder()
        .parse(ByteArrayInputStream(bytes))
        .documentElement

private fun findGroup(root: Element, name: String): Element {
    val groups = root.getElementsByTagName("Group")
    return (0 until groups.length)
        .map { groups.item(it) as Element }
        .single { it.getAttribute("name") == name }
}

private fun assertTree(a: Element, b: Element) {
    check(a.tagName == b.tagName && a.attributes.length == b.attributes.length)
    for (i in 0 until a.attributes.length) {
        val attr = a.attributes.item(i)
        check(b.getAttribute(attr.nodeName) == attr.nodeValue)
    }
    fun children(n: Element) =
        (0 until n.childNodes.length).map { n.childNodes.item(it) }.filterIsInstance<Element>()
    val ac = children(a)
    val bc = children(b)
    check(ac.size == bc.size)
    if (ac.isEmpty()) check(a.textContent.trim() == b.textContent.trim())
    else ac.indices.forEach { assertTree(ac[it], bc[it]) }
}

fun main() {
    // WFF integer SECOND and MILLISECOND semantics, including frame rollover.
    for (second in 0 until 60) for (millisecond in 0 until 1000) {
        val f = second + millisecond / 1000.0
        check(kotlin.math.floor(f).toInt() == second)
        check(kotlin.math.floor(f.toFloat()).toInt() == second)
    }
    val whc = File(requireNotNull(System.getenv("WEARHYST_CATALOGUE_FILE")))
    val pub = File(requireNotNull(System.getenv("WEARHYST_CATALOGUE_PUBLIC_KEY"))).readBytes()
    CollectionFile.load(whc, pub).use { store ->
        for (face in store.faces.filter { it.id in setOf("hopper", "pluck") }) {
            val xml =
                store.catalog
                    .loadRawFace(face.id, store)
                    .resources
                    .single { it.path == "res/raw/watchface.xml" }
                    .bytes
            for (wff in 2..5) {
                val options = Options()
                val custom = FaceCustomization.edit(xml, face, options, wff)
                val optimized = NativeMotionOptimizer.optimize(xml, custom, face.id, wff)
                if (wff < 4) {
                    check(optimized === custom)
                    continue
                }
                check(optimized !== custom)
                val a = parse(custom)
                val b = parse(optimized)
                val ambient = if (face.id == "hopper") "Ambient" else "Ambient"
                assertTree(findGroup(a, ambient), findGroup(b, ambient))
                if (face.id == "pluck") {
                    assertTree(findGroup(a, "AmbientMath"), findGroup(b, "AmbientMath"))
                    check(
                        a.getElementsByTagName("Transform").length ==
                            b.getElementsByTagName("Transform").length
                    )
                    check(
                        optimized.decodeToString() ==
                            custom.decodeToString().replace("floor([REFERENCE.lsec])", "[SECOND]")
                    )
                } else {
                    for (i in 0 until 60) {
                        val aBall = findGroup(a, "ActiveBall_$i")
                        val bBall = findGroup(b, "ActiveBall_$i")
                        check(aBall.getElementsByTagName("Ellipse").length == 3)
                        check(bBall.getElementsByTagName("Ellipse").length == 1)
                        val aa = aBall.getElementsByTagName("Line")
                        val bb = bBall.getElementsByTagName("Line")
                        check(aa.length == 2 && bb.length == 2)
                        for (j in 0 until aa.length) assertTree(
                            aa.item(j) as Element,
                            bb.item(j) as Element,
                        )
                    }
                    check(
                        a.getElementsByTagName("Ellipse").length -
                            b.getElementsByTagName("Ellipse").length == 120
                    )
                }
                // A newer source without exact proof must be left alone.
                val changed =
                    xml.decodeToString()
                        .replaceFirst("<WatchFace", "<WatchFace ")
                        .encodeToByteArray()
                check(NativeMotionOptimizer.optimize(changed, custom, face.id, wff) === custom)
                // The entire optional rewrite must stay unapplied on structural drift
                // inside the customized tree, even though the original hash is known.
                val needle =
                    if (face.id == "hopper") "[REFERENCE.hop_y59]&lt;-46"
                    else "floor([REFERENCE.lsec])"
                val drift = custom.decodeToString().replaceFirst(needle, "0").encodeToByteArray()
                check(!drift.contentEquals(custom))
                check(NativeMotionOptimizer.optimize(xml, drift, face.id, wff) === drift)
                println(
                    "PASS ${face.id} WFF$wff exact source-bound native optimization, ambient tree unchanged"
                )
            }
        }
    }
    println("PASS 60,000 source clock combinations (Double and Float)")
}
