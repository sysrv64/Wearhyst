// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

/**
 * Separate viewport for each catalogue filter. Keys refer to stable catalogue IDs,
 * not screen coordinates or transient adapter indexes.
 */
internal enum class CatalogueFilter {
    ALL, DIGITAL, ANALOG, INSTALLED;

    companion object {
        fun saved(name: String?) = entries.firstOrNull { it.name == name } ?: ALL
    }
}

internal const val CATALOGUE_HEADER_KEY = "catalogue-header"
internal const val CATALOGUE_EMPTY_KEY = "catalogue-empty"
internal fun catalogueGroupKey(analog: Boolean) = if (analog) "catalogue-analog-group" else "catalogue-digital-group"

/** The namespace prevents a future face ID from colliding with the fixed header/group keys. */
internal fun catalogueFaceKey(id: String) = "face:$id"

internal fun catalogueItemKeys(digital: List<String>, analog: List<String>): List<String> = buildList {
    add(CATALOGUE_HEADER_KEY)
    if (digital.isEmpty() && analog.isEmpty()) add(CATALOGUE_EMPTY_KEY)
    if (digital.isNotEmpty()) {
        add(catalogueGroupKey(false))
        digital.forEach { add(catalogueFaceKey(it)) }
    }
    if (analog.isNotEmpty()) {
        add(catalogueGroupKey(true))
        analog.forEach { add(catalogueFaceKey(it)) }
    }
}

internal data class CatalogueViewport(
    val key: String? = null,
    val index: Int = 0,
    val offset: Int = 0,
) {
    fun sanitized() = CatalogueViewport(
        key?.takeIf { it.length in 1..192 },
        index.coerceIn(0, 4096),
        offset.coerceIn(0, 1_000_000),
    )

    fun resolve(keys: List<String>): CatalogueViewport {
        val saved = sanitized()
        if (keys.isEmpty()) return CatalogueViewport()
        val matching = saved.key?.let(keys::indexOf)?.takeIf { it >= 0 }
        // When a particular face disappears, keep the nearest available row but
        // drop the pixel offset from the old row (its height could be different).
        val target = matching ?: saved.index.coerceAtMost(keys.lastIndex)
        val knownRow = matching != null || (saved.key == null && target == saved.index)
        return CatalogueViewport(keys[target], target, if (knownRow) saved.offset else 0)
    }
}
