/* SPDX-License-Identifier: Apache-2.0 */
package studio.sysrv.fastwwf

import org.w3c.dom.Document

/**
 * Optional caller-trusted profile plugin for complex, exact fingerprint-bound source
 * transformations. Core has no catalogue-specific knowledge. Untrusted profiles must not be loaded
 * as executable code.
 */
interface CompatibilityProfile {
    fun supports(sourceSha256: String, target: WffVersion): Boolean

    /** Called only for the exact source fingerprint accepted by [supports]. */
    fun rewrite(document: Document, sourceSha256: String, target: WffVersion): ProfileApplication
}

data class ProfileApplication(
    val sourceSha256: String,
    val name: String,
    val message: String,
    val exact: Boolean,
    val count: Int,
)
