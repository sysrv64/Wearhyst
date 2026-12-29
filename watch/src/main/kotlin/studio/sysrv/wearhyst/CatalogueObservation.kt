// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

/** A same-signature Data Layer peer sends only exact authenticated catalogue IDs.
 * Package visibility remains restricted by Android; this is never an inventory of
 * arbitrary installed apps or a permission to uninstall anything. */
internal object CatalogueObservation {
    const val MAX_REQUEST_BYTES = 48 * 1024
    const val MAX_QUERY_PACKAGES = 768
    const val MAX_VISIBLE_PACKAGES = MAX_QUERY_PACKAGES
    private const val HEADER = "OBSERVE1"
    private val androidPackage = Regex("[A-Za-z][A-Za-z0-9_]*(?:[.][A-Za-z][A-Za-z0-9_]*)+")

    fun validPackage(name: String): Boolean = name.length <= 255 && androidPackage.matches(name)

    fun parse(request: ByteArray): Set<String> {
        require(request.size <= MAX_REQUEST_BYTES)
        if (request.isEmpty()) return emptySet() // old phone; Push list remains authoritative
        val text = request.decodeToString(throwOnInvalidSequence = true)
        require(text.endsWith('\n') && '\r' !in text)
        val rows = text.dropLast(1).split('\n')
        require(rows.first() == HEADER && rows.size <= 1 + MAX_QUERY_PACKAGES)
        val names = rows.drop(1)
        require(names.all(::validPackage) && names == names.distinct().sorted())
        return names.toSet()
    }

    fun observed(
        candidates: Set<String>,
        owned: Set<String>,
        exists: (String) -> Boolean,
    ): List<String> {
        require(candidates.size <= MAX_QUERY_PACKAGES && candidates.all(::validPackage))
        return candidates.asSequence()
            .filterNot { it in owned }
            .sorted()
            .filter(exists)
            .take(MAX_VISIBLE_PACKAGES)
            .toList()
    }
}
