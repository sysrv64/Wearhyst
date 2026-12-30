// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import org.w3c.dom.Element

/**
 * Semantic WFF 2+ preset references. A Flavor selects existing settings and provider defaults; it
 * does not declare another user configuration or another scene slot. See
 * https://developer.android.com/reference/wear-os/wff/user-configuration/flavor .
 */
internal object FlavorSupport {
    private fun children(element: Element): List<Element> =
        (0 until element.childNodes.length).mapNotNull { element.childNodes.item(it) as? Element }

    private fun descendants(element: Element): Sequence<Element> = sequence {
        val pending = ArrayDeque<Element>()
        pending.addLast(element)
        while (pending.isNotEmpty()) {
            val next = pending.removeLast()
            yield(next)
            children(next).asReversed().forEach(pending::addLast)
        }
    }

    fun definitions(root: Element): List<Element> =
        children(root)
            .filter { it.tagName == "UserConfigurations" }
            .flatMap(::children)
            .filter { it.tagName != "Flavors" }

    fun sceneSlots(root: Element): List<Element> =
        children(root)
            .filter { it.tagName == "Scene" }
            .asSequence()
            .flatMap(::descendants)
            .filter { it.tagName == "ComplicationSlot" }
            .toList()

    data class Preset(
        val id: String,
        val options: Map<String, String>,
        val policies: Map<String, Element>,
    )

    data class Presets(val default: Preset, val all: List<Preset>)

    fun read(root: Element): Presets? {
        val containers =
            children(root)
                .filter { it.tagName == "UserConfigurations" }
                .flatMap(::children)
                .filter { it.tagName == "Flavors" }
        if (containers.isEmpty()) return null
        require(containers.size == 1) { "Expected one Flavors declaration" }
        val container = containers.single()
        val configs =
            definitions(root).filter {
                it.tagName in
                    setOf("BooleanConfiguration", "ColorConfiguration", "ListConfiguration")
            }
        val optionsById = configs.associate { config ->
            val options =
                if (config.tagName == "BooleanConfiguration") {
                    setOf("TRUE", "FALSE")
                } else {
                    val optionTag =
                        if (config.tagName == "ColorConfiguration") "ColorOption" else "ListOption"
                    children(config)
                        .filter { it.tagName == optionTag }
                        .map { it.getAttribute("id") }
                        .toSet()
                }
            config.getAttribute("id") to options
        }
        require(optionsById.size == configs.size) { "Ambiguous Flavor configuration reference" }
        val slots = sceneSlots(root)
        val slotsById = slots.associateBy { it.getAttribute("slotId") }
        require(slotsById.size == slots.size) { "Ambiguous Flavor scene slot reference" }
        val flavorElements = children(container)
        require(flavorElements.size in 1..20 && flavorElements.all { it.tagName == "Flavor" }) {
            "Flavors must contain 1..20 Flavor declarations"
        }
        val presets = flavorElements.map { flavor ->
            val id = flavor.getAttribute("id")
            require(id.isNotBlank() && flavor.getAttribute("displayName").isNotBlank()) {
                "Flavor requires id and displayName"
            }
            val chosen = linkedMapOf<String, String>()
            val policies = linkedMapOf<String, Element>()
            val selectedSlots = mutableSetOf<String>()
            val entries = children(flavor)
            require(entries.size in 1..100) { "Flavor $id exceeds reference limits" }
            for (entry in entries) {
                when (entry.tagName) {
                    "Configuration" -> {
                        val setting = entry.getAttribute("id")
                        val option = entry.getAttribute("optionId")
                        require(
                            setting.isNotBlank() &&
                                option.isNotBlank() &&
                                optionsById[setting]?.contains(option) == true &&
                                chosen.put(setting, option) == null
                        ) {
                            "Flavor $id has an unknown or duplicate configuration/option: $setting=$option"
                        }
                        require(children(entry).isEmpty()) {
                            "Flavor configuration cannot contain children"
                        }
                    }
                    "ComplicationSlot" -> {
                        val slotId = entry.getAttribute("slotId")
                        val slot = slotsById[slotId]
                        require(
                            slotId.toIntOrNull()?.let { it >= 0 } == true &&
                                slot != null &&
                                selectedSlots.add(slotId)
                        ) {
                            "Flavor $id has an unknown or duplicate scene slot: $slotId"
                        }
                        val policyElements = children(entry)
                        require(
                            policyElements.size <= 1 &&
                                policyElements.all {
                                    it.tagName == "DefaultProviderPolicy"
                                }
                        ) {
                            "Flavor $id slot $slotId may only specify a DefaultProviderPolicy"
                        }
                        if (policyElements.isNotEmpty()) {
                            val policy = policyElements.single()
                            require(children(policy).isEmpty()) {
                                "Flavor provider policy cannot contain children"
                            }
                            val supported =
                                slot.getAttribute("supportedTypes").split(Regex("\\s+")).toSet()
                            val type = policy.getAttribute("defaultSystemProviderType")
                            require(
                                policy.getAttribute("defaultSystemProvider").isNotBlank() &&
                                    type.isNotBlank() &&
                                    (type == "EMPTY" || type in supported)
                            ) {
                                "Flavor $id slot $slotId has an unsupported default provider type: $type"
                            }
                            for (provider in listOf("primaryProvider", "secondaryProvider")) {
                                val providerType = policy.getAttribute(provider + "Type")
                                if (providerType.isNotEmpty()) {
                                    require(providerType == "EMPTY" || providerType in supported) {
                                        "Flavor $id slot $slotId has unsupported $provider type: $providerType"
                                    }
                                }
                            }
                            policies[slotId] = policy
                        }
                    }
                    else ->
                        throw IllegalArgumentException(
                            "Unexpected child of Flavor $id: ${entry.tagName}"
                        )
                }
            }
            require(chosen.isNotEmpty()) { "Flavor $id must select at least one configuration" }
            Preset(id, chosen, policies)
        }
        val ids = presets.map { it.id }
        require(ids.distinct().size == ids.size) { "Duplicate Flavor id" }
        val default =
            presets.singleOrNull { it.id == container.getAttribute("defaultValue") }
                ?: throw IllegalArgumentException(
                    "Flavors defaultValue must identify an existing Flavor"
                )
        return Presets(default, presets)
    }
}
