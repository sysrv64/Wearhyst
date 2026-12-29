// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

enum class Severity {
    ERROR,
    WARNING,
    BLOCKED,
    INFO,
}

data class Finding(
    val severity: Severity,
    val code: String,
    val location: String,
    val message: String,
    val witness: String? = null,
)
