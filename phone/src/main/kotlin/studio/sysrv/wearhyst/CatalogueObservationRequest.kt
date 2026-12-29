// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

private val androidPackagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(?:[.][A-Za-z][A-Za-z0-9_]*)+")

internal fun validAndroidPackage(name: String): Boolean =
    name.length <= 255 && androidPackagePattern.matches(name)

internal const val MAX_OBSERVATION_REQUEST_BYTES = 48 * 1024
internal const val MAX_CATALOGUE_OBSERVATION_NAMES = 768

/** Canonical, bounded batches of names. Splitting keeps the Data Layer
 * message comfortably below its payload cap even at the WHC face limit. */
internal fun catalogueObservationRequests(names: Set<String>): List<ByteArray> {
    require(names.size <= MAX_CATALOGUE_OBSERVATION_NAMES && names.all(::validAndroidPackage))
    if (names.isEmpty()) return listOf(ByteArray(0))
    val header = "OBSERVE1\n"
    val batches = mutableListOf<ByteArray>()
    var current = StringBuilder(header)
    for (name in names.sorted()) {
        // Android package names are ASCII, so character and UTF-8 byte counts match.
        if (current.length + name.length + 1 > MAX_OBSERVATION_REQUEST_BYTES) {
            batches += current.toString().toByteArray(Charsets.UTF_8)
            current = StringBuilder(header)
        }
        current.append(name).append('\n')
    }
    batches += current.toString().toByteArray(Charsets.UTF_8)
    return batches
}
