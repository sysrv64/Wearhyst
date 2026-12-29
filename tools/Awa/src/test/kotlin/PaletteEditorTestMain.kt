// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.awa

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import studio.sysrv.wearos.catalogue.*

private fun config(xml: ByteArray, tag: String, id: String): Element {
    val db =
        DocumentBuilderFactory.newInstance()
            .apply {
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }
            .newDocumentBuilder()
    val group = db.parse(xml.inputStream()).getElementsByTagName(tag)
    return (0 until group.length)
        .map { group.item(it) as Element }
        .single { it.getAttribute("id") == id }
}

private fun options(group: Element) =
    (0 until group.childNodes.length).map { group.childNodes.item(it) }.filterIsInstance<Element>()

private fun PaletteMutation.good(): Options {
    check(issue == null) { "unexpected palette mutation failure: $issue" }
    return options
}

private fun PaletteEditorModel.next(face: Design, result: PaletteMutation) =
    PaletteEditorModel(face, result.good())

private fun customColors(size: Int, seed: Int) =
    List(size) { i ->
        "#" + (seed + i * 12301).and(0xffffff).toString(16).uppercase().padStart(6, '0')
    }

fun main() {
    val path = File(requireNotNull(System.getenv("WEARHYST_CATALOGUE_FILE")))
    val key = File(requireNotNull(System.getenv("WEARHYST_CATALOGUE_PUBLIC_KEY"))).readBytes()
    CollectionFile.load(path, key).use { store ->
        var native = 0
        var authored = 0
        var checks = 0
        store.faces.forEach { face ->
            val xml =
                store.catalog
                    .loadRawFace(face.id, store)
                    .resources
                    .single { it.path == "res/raw/watchface.xml" }
                    .bytes
            val initial = PaletteEditorModel(face, Options())
            face.palette?.let { palette ->
                native++
                val other = palette.presets.firstOrNull { it.id != palette.defaultId }
                if (other != null) {
                    val selected = initial.next(face, initial.select(other.id))
                    check(selected.selectedId == other.id)
                    val rewritten = FaceCustomization.edit(xml, face, selected.options, 4)
                    check(
                        config(rewritten, "ColorConfiguration", palette.id)
                            .getAttribute("defaultValue") == other.id
                    )
                    checks += 2
                    check(selected.select(palette.defaultId).good().selectedPreset == null)
                    checks++
                    // Simulate opening a color dialog, canceling the proposed
                    // mutation, then explicitly committing it. Draft evaluation
                    // must never mutate the saved/selected palette by itself.
                    val nonDefaultTarget = PaletteTarget.BuiltIn(other.id)
                    val proposed = customColors(other.colors.size, 0x41c786)
                    val draft = selected.applyColors(nonDefaultTarget, proposed)
                    check(draft.issue == null)
                    check(
                        selected.options.presetColors.isEmpty() &&
                            selected.rows.single { it.target == nonDefaultTarget }.colors ==
                                other.colors
                    )
                    val committed = selected.next(face, draft)
                    check(committed.options.selectedPreset == other.id)
                    val actual =
                        config(
                            FaceCustomization.edit(xml, face, committed.options, 4),
                            "ColorConfiguration",
                            palette.id,
                        )
                    check(actual.getAttribute("defaultValue") == other.id)
                    check(
                        options(actual)
                            .single { it.getAttribute("id") == other.id }
                            .getAttribute("colors") == proposed.joinToString(" ")
                    )
                    val reset = committed.next(face, committed.reset(nonDefaultTarget))
                    check(reset.options.presetColors.isEmpty() && reset.selectedId == other.id)
                    checks += 6
                }
                val target = PaletteTarget.BuiltIn(palette.defaultId)
                val editedColors = customColors(palette.defaultColors.size, 0x31a57c)
                val edit = initial.next(face, initial.applyColors(target, editedColors))
                check(edit.rows.single { it.target == target }.colors == editedColors)
                val edited = FaceCustomization.edit(xml, face, edit.options, 4)
                check(
                    options(config(edited, "ColorConfiguration", palette.id))
                        .single {
                            it.getAttribute("id") == palette.defaultId
                        }
                        .getAttribute("colors") == editedColors.joinToString(" ")
                )
                check(edit.reset(target).good().presetColors.isEmpty())
                checks += 3
                check(initial.applyColors(target, listOf("#000")).issue == PaletteEditIssue.INVALID)
                checks++
                check(initial.remove(target).issue == PaletteEditIssue.INVALID)
                checks++
                if (initial.nextCustom != null) {
                    val add = requireNotNull(initial.nextCustom)
                    check(
                        initial.applyColors(add, palette.defaultColors).issue ==
                            PaletteEditIssue.DUPLICATE
                    )
                    val custom =
                        initial.next(
                            face,
                            initial.applyColors(
                                add,
                                customColors(palette.defaultColors.size, 0x7a45a1),
                            ),
                        )
                    check(custom.selectedId == "awa_1")
                    val xml2 = FaceCustomization.edit(xml, face, custom.options, 4)
                    val group = config(xml2, "ColorConfiguration", palette.id)
                    check(group.getAttribute("defaultValue") == "awa_1")
                    check(
                        options(group)
                            .single { it.getAttribute("id") == "awa_1" }
                            .getAttribute("colors") ==
                            customColors(palette.defaultColors.size, 0x7a45a1).joinToString(" ")
                    )
                    check(custom.remove(add).good().selectedPreset == null)
                    checks += 5
                    if (custom.nextCustom != null) {
                        val add2 = requireNotNull(custom.nextCustom)
                        val second =
                            custom.next(
                                face,
                                custom.applyColors(
                                    add2,
                                    customColors(palette.defaultColors.size, 0x5a7ff2),
                                ),
                            )
                        val hole = second.next(face, second.remove(add))
                        check(hole.options.paletteIds == listOf(2) && hole.selectedId == "awa_2")
                        val rebound =
                            hole.next(
                                face,
                                hole.applyColors(
                                    requireNotNull(hole.nextCustom),
                                    customColors(palette.defaultColors.size, 0x3b55cc),
                                ),
                            )
                        check(
                            rebound.rows.any {
                                it.id == "awa_2" &&
                                    it.colors == customColors(palette.defaultColors.size, 0x5a7ff2)
                            }
                        )
                        check(
                            rebound
                                .applyColors(
                                    target,
                                    customColors(palette.defaultColors.size, 0x5a7ff2),
                                )
                                .issue == PaletteEditIssue.DUPLICATE
                        )
                        check(rebound.resetPalettes().good() == Options())
                        checks += 4
                    }
                }
            }
            face.listPalettes.forEach { group ->
                authored++
                val option = group.presets.firstOrNull { it.removable } ?: return@forEach
                val selected = initial.next(face, initial.selectAuthored(group.id, option.id))
                check(selected.options.listSelections[group.id] == option.id)
                val xml2 = FaceCustomization.edit(xml, face, selected.options, 4)
                check(
                    config(xml2, "ListConfiguration", group.id).getAttribute("defaultValue") ==
                        option.id
                )
                val hidden = selected.next(face, selected.removeAuthored(group.id, option.id))
                check(group.id !in hidden.options.listSelections)
                check(hidden.selectAuthored(group.id, option.id).issue == PaletteEditIssue.INVALID)
                val xml3 = FaceCustomization.edit(xml, face, hidden.options, 4)
                check(
                    options(config(xml3, "ListConfiguration", group.id)).none {
                        it.getAttribute("id") == option.id
                    }
                )
                check(hidden.resetAuthored(group.id).good() == initial.options)
                checks += 6
            }
        }
        println(
            "PASS $checks assertions against ${store.faces.size} signed face XML trees: $native bound color configurations, $authored authored palette groups"
        )
    }
}
