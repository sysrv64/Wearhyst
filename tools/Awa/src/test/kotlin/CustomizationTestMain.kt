// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.awa

import java.io.File
import studio.sysrv.wearos.catalogue.*

fun main() {
    val path = File(requireNotNull(System.getenv("WEARHYST_CATALOGUE_FILE")))
    val key = File(requireNotNull(System.getenv("WEARHYST_CATALOGUE_PUBLIC_KEY"))).readBytes()
    CollectionFile.load(path, key).use { store ->
        var native = 0
        var list = 0
        store.faces.forEach { face ->
            val raw = store.catalog.loadRawFace(face.id, store)
            val xml = raw.resources.single { it.path == "res/raw/watchface.xml" }.bytes
            val spec = FaceCustomization.inspect(xml)
            check(
                face.palette == spec.palette &&
                    face.listPalettes == spec.listPalettes &&
                    face.slotSpecs == spec.slots
            ) {
                "Signed metadata != actual WFF: ${face.id}"
            }
            check(FaceCustomization.edit(xml, face, Options(), 4) === xml)
            check(
                face
                    .normalizedOptions(Options(icons = face.slots.associateWith { AS_DESIGNED }))
                    .icons
                    .isEmpty()
            )
            val empty =
                face.slotSpecs
                    .filter {
                        it.defaultProvider == "EMPTY" &&
                            "EMPTY" in it.types &&
                            it.liveProvider == null
                    }
                    .associate { it.id to "EMPTY" }
            if (empty.isNotEmpty())
                check(FaceCustomization.edit(xml, face, Options(icons = empty), 4) === xml)
            face.slotSpecs
                .filter { it.liveProvider != null }
                .forEach { slot ->
                    val provider = requireNotNull(slot.liveProvider)
                    check(
                        face.providerChoices(slot.id, 4, emptySet()) == listOf(AS_DESIGNED, "EMPTY")
                    )
                    check(
                        face.providerChoices(
                            slot.id,
                            4,
                            setOf(
                                PHONE_LIVE_CAPABILITY,
                                CALENDAR_WINDOW_CAPABILITY,
                                WAYMARK_ROUTE_CAPABILITY,
                            ),
                        ) == listOf(AS_DESIGNED, "EMPTY", provider)
                    )
                    val off =
                        FaceCustomization.edit(
                            xml,
                            face,
                            Options(icons = mapOf(slot.id to "EMPTY")),
                            4,
                        )
                    val componentClass =
                        when (provider) {
                            WEARHYST_JOURNEY -> "JourneyDataSource"
                            WEARHYST_DEADLINE -> "DeadlineDataSource"
                            WEARHYST_CALENDAR_WINDOW -> "CalendarWindowDataSource"
                            WEARHYST_WAYMARK_ROUTE -> "WaymarkRouteDataSource"
                            else -> error("Unexpected live provider")
                        }
                    check(
                        !off.decodeToString()
                            .contains("studio.sysrv.wearhyst.runtime.$componentClass")
                    )
                }
            face.palette?.let { palette ->
                native++
                val default = palette.presets.single { it.id == palette.defaultId }
                val changed =
                    default.colors.mapIndexed { index, value ->
                        if (index == 0) "#123ABC" else value
                    }
                val additions =
                    listOf(
                            List(default.colors.size) { "#092F5A" },
                            List(default.colors.size) { "#2ACAFE" },
                        )
                        .take(palette.capacity())
                val removed = setOfNotNull(palette.presets.lastOrNull { it.removable }?.id)
                val options =
                    face.normalizedOptions(
                        Options(
                            palettes = additions,
                            presetColors = mapOf(default.id to changed),
                            removedPresets = removed,
                            selectedPreset = if (additions.size == 2) "awa_3" else null,
                            paletteIds = if (additions.size == 2) listOf(1, 3) else emptyList(),
                        )
                    )
                val result = FaceCustomization.edit(xml, face, options, 4).decodeToString()
                check(
                    result.contains("id=\"${default.id}\"") &&
                        result.contains(changed.joinToString(" "))
                )
                check("awa_tone" !in result)
                if (additions.size == 2)
                    check("id=\"awa_3\"" in result && "defaultValue=\"awa_3\"" in result)
                check(
                    default.id !in
                        face
                            .normalizedOptions(Options(removedPresets = setOf(default.id)))
                            .removedPresets
                )
                check(
                    face
                        .normalizedOptions(Options(palettes = listOf(default.colors)))
                        .palettes
                        .isEmpty()
                )
            }
            if (face.listPalettes.isNotEmpty()) {
                list++
                val selections =
                    face.listPalettes
                        .mapNotNull { g ->
                            g.presets.firstOrNull { it.id != g.defaultId }?.let { g.id to it.id }
                        }
                        .toMap()
                val removed =
                    face.listPalettes
                        .mapNotNull { g ->
                            g.presets
                                .lastOrNull { it.removable && it.id != selections[g.id] }
                                ?.let { g.id to setOf(it.id) }
                        }
                        .toMap()
                val edited =
                    FaceCustomization.edit(
                        xml,
                        face,
                        Options(listSelections = selections, listRemovals = removed),
                        4,
                    )
                val spec2 = FaceCustomization.inspect(edited)
                for (g in spec2.listPalettes) {
                    check(
                        g.defaultId ==
                            (selections[g.id]
                                ?: face.listPalettes.single { it.id == g.id }.defaultId)
                    )
                    check(g.presets.none { it.id in removed[g.id].orEmpty() })
                }
            }
            face.slotSpecs
                .firstOrNull {
                    "SHORT_TEXT" in it.types && ("EMPTY" in it.types || it.defaultProvider != null)
                }
                ?.let { slot ->
                    check(WEARHYST_COUNTDOWN !in face.providerChoices(slot.id, 4))
                    check(
                        WEARHYST_COUNTDOWN in
                            face.providerChoices(slot.id, 4, setOf(COUNTDOWN_CAPABILITY))
                    )
                    val options = Options(icons = mapOf(slot.id to WEARHYST_COUNTDOWN))
                    check(face.normalizedOptions(options, 4, emptySet()).icons.isEmpty())
                    check(runCatching { FaceCustomization.edit(xml, face, options, 4) }.isFailure)
                    val edited =
                        FaceCustomization.edit(xml, face, options, 4, setOf(COUNTDOWN_CAPABILITY))
                            .decodeToString()
                    check(
                        "primaryProvider=\"studio.sysrv.wearhyst/studio.sysrv.wearhyst.runtime.CountdownDataSource\"" in
                            edited
                    )
                    check("defaultSystemProvider=\"WEARHYST_COUNTDOWN\"" !in edited)
                }
        }
        println(
            "PASS ${store.faces.size} actual signed catalogue faces, $native editable native color groups, $list faces with authored list presets"
        )
    }
    println(
        "PASS default-preserving identity, built-in edit/reset/remove, distinct custom colors and IDs, real slot choices, capability-gated runtime"
    )
}
