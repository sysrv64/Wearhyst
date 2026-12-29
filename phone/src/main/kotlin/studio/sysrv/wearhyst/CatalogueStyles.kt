// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import studio.sysrv.awa.SignedCatalogueStyle
import java.util.Locale

/**
 * A style is a stable dynamic identity, not an Android enum or a compile-time
 * face list. The neutral All filter is the only reserved local identity.
 */
@JvmInline
internal value class CatalogueStyle private constructor(val name: String) {
    companion object {
        val ALL = CatalogueStyle("ALL")
        private val validName = Regex("[A-Z][A-Z0-9-]{0,31}")

        // Uppercase persistence keys preserve the viewport and selection
        // preferences written by older managers.
        fun saved(value: String?): CatalogueStyle {
            val canonical = value?.uppercase(Locale.ROOT) ?: return ALL
            if (!validName.matches(canonical)) return ALL
            return CatalogueStyle(canonical)
        }
    }
}

internal data class CatalogueStyleChip(val style: CatalogueStyle, val definition: SignedCatalogueStyle?) {
    init {
        require(
            if (definition == null) style == CatalogueStyle.ALL
            else style == CatalogueStyle.saved(definition.id) && style != CatalogueStyle.ALL
        )
    }

    fun includes(faceId: String): Boolean =
        style == CatalogueStyle.ALL || definition?.faceIds?.contains(faceId) == true
}

internal fun catalogueStyleChips(styles: List<SignedCatalogueStyle>): List<CatalogueStyleChip> =
    listOf(CatalogueStyleChip(CatalogueStyle.ALL, null)) +
        styles.map { CatalogueStyleChip(CatalogueStyle.saved(it.id), it) }

internal fun resolveCatalogueStyle(
    saved: CatalogueStyle,
    chips: List<CatalogueStyleChip>,
): CatalogueStyle = saved.takeIf { value -> chips.any { it.style == value } } ?: CatalogueStyle.ALL

internal fun CatalogueFilter.includes(analog: Boolean, installed: Boolean): Boolean = when (this) {
    CatalogueFilter.ALL -> true
    CatalogueFilter.DIGITAL -> !analog
    CatalogueFilter.ANALOG -> analog
    CatalogueFilter.INSTALLED -> installed
}

/** Preserve the original preference keys for All; each style has its own viewport. */
internal fun catalogueViewportPrefix(filter: CatalogueFilter, style: CatalogueStyle): String =
    "catalogue.viewport." + filter.name + "." +
        if (style == CatalogueStyle.ALL) "" else "style." + style.name + "."
