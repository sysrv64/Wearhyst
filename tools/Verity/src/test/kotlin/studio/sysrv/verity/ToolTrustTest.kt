// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.nio.file.Files
import java.security.MessageDigest

object ToolTrustTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val dir = Files.createTempDirectory("verity-trust-test-")
        try {
            val p = dir.resolve("schema.jar")
            Files.writeString(p, "not a validator")
            check(
                ToolTrust.check(OfficialTools(schemaJar = p), null).single().code ==
                    "TOOL_DIGEST_MISMATCH"
            )
            val digest =
                MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)).joinToString(
                    ""
                ) {
                    "%02x".format(it.toInt() and 255)
                }
            val lock = dir.resolve("review.tsv")
            Files.writeString(lock, "schema\t$digest\n")
            check(
                ToolTrust.check(OfficialTools(schemaJar = p), null, lock).single().severity ==
                    Severity.INFO
            )
            Files.writeString(lock, "schema\t$digest\nschema\t$digest\n")
            check(
                ToolTrust.check(OfficialTools(schemaJar = p), null, lock).single().code ==
                    "TOOL_LOCK_INVALID"
            )
            println("3 toolchain trust tests passed; no executable ran")
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
