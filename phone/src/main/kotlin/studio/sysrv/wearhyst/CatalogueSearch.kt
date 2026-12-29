// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import java.util.Locale

/**
 * Search display names and signed stable IDs, and optional signed descriptions, independently of
 * catalogue style.
 */
internal fun catalogueNameMatches(
    query: String,
    id: String,
    name: String,
    summary: String? = null,
): Boolean {
    val terms =
        query.trim().lowercase(Locale.ROOT).split(Regex("[\\s_-]+")).filter(String::isNotBlank)
    val searchable =
        (name + " " + id + " " + summary.orEmpty())
            .lowercase(Locale.ROOT)
            .replace(Regex("[_-]+"), " ")
    return terms.all(searchable::contains)
}
