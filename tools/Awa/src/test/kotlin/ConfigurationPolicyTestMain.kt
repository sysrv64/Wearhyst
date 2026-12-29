// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.awa

import java.io.File
import java.util.Base64
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import studio.sysrv.wearos.catalogue.BundleDescriptor
import studio.sysrv.wearos.catalogue.CatalogueEntry
import studio.sysrv.wearos.catalogue.PreviewDescriptor

private fun label(value: String?) =
    Base64.getUrlEncoder().withoutPadding().encodeToString(value.orEmpty().toByteArray())

private fun spec(bytes: ByteArray) = FaceCustomization.inspect(bytes)

private fun design(id: String, bytes: ByteArray): Design {
    val actual = spec(bytes)
    val hash = "0".repeat(64)
    return Design(
        CatalogueEntry(
            id,
            id,
            "test.example.$id",
            1,
            "1.0",
            4,
            36,
            36,
            hash,
            hash,
            emptyList(),
            BundleDescriptor("bundle.zip", hash, 32L, 1, 32L),
            PreviewDescriptor("preview.png", hash, 32L, 1, 1, "image/png"),
        ),
        false,
        actual.palette,
        actual.slots,
        actual.listPalettes,
    )
}

private fun group(bytes: ByteArray, tag: String, id: String): Element {
    val document =
        DocumentBuilderFactory.newInstance()
            .apply { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            .newDocumentBuilder()
            .parse(bytes.inputStream())
    val nodes = document.getElementsByTagName(tag)
    return (0 until nodes.length)
        .map { nodes.item(it) as Element }
        .single { it.getAttribute("id") == id }
}

private fun fixture(expression: String, other: String = ""): ByteArray {
    val escaped = expression.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")
    return """
        <WatchFace width="480" height="480">
          <UserConfigurations>
            <ColorConfiguration id="accent" displayName="Accent" defaultValue="default">
              <ColorOption id="default" colors="#123456 #ABCDEF" displayName="Default"/>
              <ColorOption id="ocean" colors="#0000FF #00AABB" displayName="Ocean"/>
            </ColorConfiguration>
            <ListConfiguration id="region" displayName="Region" defaultValue="auto">
              <ListOption id="auto" displayName="Automatic"/>
              <ListOption id="almaty" displayName="Almaty"/>
              <ListOption id="london" displayName="London"/>
            </ListConfiguration>
            <ListConfiguration id="theme" displayName="Theme" defaultValue="authored">
              <ListOption id="authored" displayName="Authored"/>
              <ListOption id="alternate" displayName="Alternate"/>
              <ListOption id="custom_accents" displayName="Custom accents"/>
            </ListConfiguration>
          </UserConfigurations>
          <Scene>
            <PartDraw x="0" y="0" width="480" height="480">
              <Rectangle x="0" y="0" width="480" height="480">
                <Fill color="#FFFFFF"><Transform target="color" value="$escaped"/></Fill>
              </Rectangle>
            </PartDraw>
            <Condition><Expressions>
              <Expression name="region">[CONFIGURATION.region] == "almaty"</Expression>
              <Expression name="theme">[CONFIGURATION.theme] == "custom_accents"</Expression>
            </Expressions></Condition>
            $other
          </Scene>
        </WatchFace>
    """
        .trimIndent()
        .toByteArray()
}

private fun assertPublisherMetadata(root: File, rows: File) {
    var native = 0
    var groups = 0
    var slots = 0
    val failures = mutableListOf<String>()
    for (line in rows.readLines()) {
        val (folder, metadata) = line.split('\t', limit = 2)
        val fields = metadata.split('|')
        val id = fields[0]
        val actual = spec(root.resolve("$folder/res/raw/watchface.xml").readBytes())
        val colors = actual.palette?.defaultColors?.size ?: 0
        native += if (colors > 0) 1 else 0
        groups += actual.listPalettes.size
        slots += actual.slots.size
        val palette =
            actual.palette
                ?.let { p ->
                    p.id +
                        ":" +
                        p.defaultId +
                        ":" +
                        p.presets.joinToString(";") { value ->
                            "${value.id}~${label(value.displayName)}~${if (value.removable) 1 else 0}~" +
                                value.colors.joinToString(",")
                        }
                }
                .orEmpty()
        val lists =
            actual.listPalettes.joinToString("/") { group ->
                "${group.id}:${label(group.displayName)}:${group.defaultId}:" +
                    group.presets.joinToString(";") { value ->
                        "${value.id}~${label(value.displayName)}~${if (value.removable) 1 else 0}"
                    }
            }
        val slotRows =
            actual.slots.joinToString(";") {
                "${it.id}:${it.types.sorted().joinToString("+")}:${it.defaultProvider.orEmpty()}:${label(it.displayName)}"
            }
        if (
            fields[2] != colors.toString() ||
                fields[5] != palette ||
                fields[6] != slotRows ||
                fields[7] != lists
        )
            failures +=
                "$id: native=${fields[2] == colors.toString() && fields[5] == palette}, slots=${fields[6] == slotRows}, lists=${fields[7] == lists}"
    }
    check(failures.isEmpty()) {
        "Publisher/runtime metadata mismatch: ${failures.joinToString("; ")}"
    }
    println(
        "PASS Python publisher/Kotlin runtime metadata parity: ${rows.readLines().size} faces, $native native palettes, $groups list groups, $slots slots"
    )
}

fun main(args: Array<String>) {
    val root = File(args[0])
    val publisher = File(args[1])
    var cases = 0
    val failures = mutableListOf<String>()
    fun verify(name: String, block: () -> Unit) {
        cases++
        try {
            block()
            println("PASS $name")
        } catch (e: Throwable) {
            failures += "$name: ${e.message}"
            println("FAIL $name: ${e.message}")
        }
    }
    val ternary = "[DAY] > 0 ? [CONFIGURATION.accent.0] : [CONFIGURATION.accent.1]"
    val original = fixture(ternary)
    val face = design("testface", original)
    verify("actual Inlay native conditional result roles") {
        val xml = root.resolve("Inlay/res/raw/watchface.xml").readBytes()
        val inlay = design("inlay", xml)
        val palette = checkNotNull(inlay.palette)
        check(palette.defaultColors.size == 4)
        check(palette.presets.size >= 4)
        val editedColors = listOf("#112233", "#223344", "#334455", "#445566")
        val edited =
            PaletteEditorModel(inlay, Options())
                .applyColors(
                    PaletteTarget.BuiltIn(palette.defaultId),
                    editedColors,
                )
        check(edited.issue == null)
        val updated = FaceCustomization.edit(xml, inlay, edited.options, 4)
        val actual = group(updated, "ColorConfiguration", palette.id)
        val option = actual.getElementsByTagName("ColorOption").item(0) as Element
        check(option.getAttribute("colors") == editedColors.joinToString(" "))
        check(String(updated).contains("[CONFIGURATION.palette.0]"))
    }
    verify("general region choices are selectable but nonremovable") {
        val region = face.listPalettes.single { it.id == "region" }
        check(!region.isPalette && region.presets.none { it.removable })
        val model = PaletteEditorModel(face, Options())
        check(model.removeAuthored("region", "london").issue == PaletteEditIssue.INVALID)
        val opted = model.selectAuthored("region", "london")
        check(opted.issue == null && opted.options.listSelections["region"] == "london")
        val rewritten = FaceCustomization.edit(original, face, opted.options, 4)
        val actual = group(rewritten, "ListConfiguration", "region")
        check(actual.getAttribute("defaultValue") == "london")
        check(actual.getElementsByTagName("ListOption").length == 3)
        val hostile = Options(listRemovals = mapOf("region" to setOf("almaty")))
        check(face.normalizedOptions(hostile).listRemovals.isEmpty())
        check(runCatching { FaceCustomization.edit(original, face, hostile, 4) }.isFailure)
    }
    verify("hybrid custom_accents remains selectable and nonremovable") {
        val theme = face.listPalettes.single { it.id == "theme" }
        check(theme.isPalette && theme.presets.single { it.id == "custom_accents" }.removable.not())
        check(theme.presets.single { it.id == "alternate" }.removable)
        val model = PaletteEditorModel(face, Options())
        check(model.removeAuthored("theme", "custom_accents").issue == PaletteEditIssue.INVALID)
        val selected = model.selectAuthored("theme", "custom_accents")
        check(
            selected.issue == null && selected.options.listSelections["theme"] == "custom_accents"
        )
        check(
            group(
                    FaceCustomization.edit(original, face, selected.options, 4),
                    "ListConfiguration",
                    "theme",
                )
                .getAttribute("defaultValue") == "custom_accents"
        )
        val rejected = Options(listRemovals = mapOf("theme" to setOf("custom_accents")))
        check(face.normalizedOptions(rejected).listRemovals.isEmpty())
    }
    verify(
        "reset palette preserves region selection and general changes do not alter palette signature"
    ) {
        val options =
            Options(
                selectedPreset = "ocean",
                listSelections = mapOf("theme" to "custom_accents", "region" to "london"),
                listRemovals = mapOf("theme" to setOf("alternate")),
            )
        val reset = PaletteEditorModel(face, options).resetPalettes()
        check(reset.issue == null)
        check(reset.options.listSelections == mapOf("region" to "london"))
        check(reset.options.selectedPreset == null && reset.options.listRemovals.isEmpty())
        val changedRegion =
            face.copy(
                listPalettes =
                    face.listPalettes.map {
                        if (it.id == "region")
                            it.copy(presets = it.presets + ListPreset("tokyo", "Tokyo", false))
                        else it
                    }
            )
        check(face.paletteSignature == changedRegion.paletteSignature)
        val edited = FaceCustomization.edit(original, face, reset.options, 4)
        check(group(edited, "ListConfiguration", "region").getAttribute("defaultValue") == "london")
        check(
            group(edited, "ListConfiguration", "theme").getAttribute("defaultValue") == "authored"
        )
    }
    verify("palette direct conditional leaves bind every role") {
        check(spec(original).palette?.defaultColors == listOf("#123456", "#ABCDEF"))
    }
    verify("reject extra role reference in non-color arithmetic") {
        val extra =
            """<PartDraw><Transform target="x" value="[CONFIGURATION.accent.0] + 1"/></PartDraw>"""
        check(spec(fixture(ternary, extra)).palette == null)
    }
    verify("reject role reference in conditional predicate") {
        val predicate =
            "[CONFIGURATION.accent.0] > 0 ? [CONFIGURATION.accent.0] : [CONFIGURATION.accent.1]"
        check(spec(fixture(predicate)).palette == null)
    }
    verify("accept nested ternaries, parenthesized result leaves and safe constant colors") {
        val nested =
            "([DAY] > 0 ? ([CONFIGURATION.accent.0]) : " +
                "([DAY] > 1 ? ([CONFIGURATION.accent.1]) : colorRgb(5, 25, 90)))"
        check(spec(fixture(nested)).palette != null)
        val quoted =
            "[DAY] > 0 ? ([CONFIGURATION.accent.0]) : " +
                "[DAY] > 1 ? ([CONFIGURATION.accent.1]) : \"#112233\""
        check(spec(fixture(quoted)).palette != null)
    }
    verify("reject arithmetic in a ternary result branch") {
        val malformed = "[DAY] > 0 ? [CONFIGURATION.accent.0] + 1 : [CONFIGURATION.accent.1]"
        check(spec(fixture(malformed)).palette == null)
    }
    verify("reject unbalanced and over-deep conditional trees") {
        check(spec(fixture("($ternary")).palette == null)
        val deep = "(".repeat(33) + ternary + ")".repeat(33)
        check(spec(fixture(deep)).palette == null)
    }
    verify("reject conditional wrapped in arithmetic (must be color result)") {
        check(spec(fixture("($ternary) + 1")).palette == null)
    }
    verify("reject conditional passed to numeric function") {
        check(spec(fixture("floor($ternary)")).palette == null)
    }
    verify("reject a fake conditional inside a string") {
        check(
            spec(fixture("\"? [CONFIGURATION.accent.0] : [CONFIGURATION.accent.1] )\"")).palette ==
                null
        )
    }
    verify("publisher metadata matches runtime for all current source snapshots") {
        assertPublisherMetadata(root, publisher)
    }
    println("${cases - failures.size}/$cases focused configuration checks passed.")
    check(failures.isEmpty()) { failures.joinToString("\n") }
}
