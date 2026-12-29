// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest

/**
 * Host-only matrix of exact semantic contract checks. File names and SHA-256 are bound by the
 * Python companion gate to the trusted source/verified lowering report. Duplicate byte-identical
 * outputs reuse verification results only with the same contract, and each requested profile still
 * receives a report.
 */
object MatrixRegression {
    private val name = Regex("[A-Za-z0-9-]+")
    private val hash = Regex("[0-9a-f]{64}")

    private fun sha(data: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") {
            "%02x".format(it.toInt() and 255)
        }

    private fun regular(root: Path, relative: String, limit: Long): Path {
        val p = Path.of(relative)
        require(!p.isAbsolute && p.none { it.toString() in setOf(".", "..") })
        var cursor = root
        for (part in p) {
            cursor = cursor.resolve(part)
            require(!Files.isSymbolicLink(cursor))
        }
        require(
            Files.isRegularFile(cursor, LinkOption.NOFOLLOW_LINKS) && Files.size(cursor) in 1..limit
        )
        return cursor
    }

    fun verify(profileRoot: Path, contracts: Path, manifest: Path): List<Finding> {
        val results = mutableListOf<Finding>()
        try {
            require(
                Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS) &&
                    Files.size(manifest) in 1..65536
            )
            val rows =
                Files.readAllLines(manifest).filter { it.isNotBlank() && !it.startsWith("#") }
            require(rows.size in 1..1024)
            val seen = mutableSetOf<String>()
            val cache = mutableMapOf<Pair<String, String>, List<Finding>>()
            for (row in rows) {
                if (results.size >= 20_000) {
                    results +=
                        Finding(
                            Severity.BLOCKED,
                            "MATRIX_FINDING_LIMIT",
                            manifest.toString(),
                            "Finding budget reached; remaining rows unverified",
                        )
                    break
                }
                val f = row.split('\t')
                require(f.size == 5) {
                    "Matrix row must have face, directory, version, output SHA-256, status"
                }
                val (id, dir, v, s, st) = f
                require(
                    name.matches(id) &&
                        name.matches(dir) &&
                        v in setOf("2", "3", "4", "5") &&
                        hash.matches(s) &&
                        st in setOf("verified_exact", "verified_degraded")
                )
                val key = "$id/v$v"
                require(seen.add(key)) { "Duplicate profile $key" }
                try {
                    val xml = Files.readAllBytes(regular(profileRoot, "$dir/v$v.xml", 16L shl 20))
                    require(sha(xml) == s) { "Lowered profile output SHA-256 mismatch" }
                    val contract = Files.readAllBytes(regular(contracts, "$id.xml", 512L shl 10))
                    val digest = sha(contract)
                    val local =
                        cache.getOrPut(s to digest) {
                            ContractVerifier.verify(xml, contract, "$id.xml")
                        }
                    val remaining = (20_000 - results.size).coerceAtLeast(0)
                    results +=
                        local.take(remaining).map { it.copy(location = "$key:${it.location}") }
                    if (local.size > remaining)
                        results +=
                            Finding(
                                Severity.BLOCKED,
                                "MATRIX_FINDING_LIMIT",
                                key,
                                "Profile findings truncated; evidence incomplete",
                            )
                } catch (e: Exception) {
                    results +=
                        Finding(
                            Severity.ERROR,
                            "MATRIX_PROFILE_INVALID",
                            key,
                            e.message ?: "Invalid matrix inputs",
                        )
                }
            }
            results +=
                Finding(
                    Severity.INFO,
                    "MATRIX_COVERAGE",
                    profileRoot.toString(),
                    "${seen.size}/${rows.size} exact hash-bound profile rows inspected; ${cache.size} unique XML/contract pairs evaluated. Not official APK/device proof.",
                )
        } catch (e: Exception) {
            results +=
                Finding(
                    Severity.ERROR,
                    "MATRIX_MANIFEST_INVALID",
                    manifest.toString(),
                    e.message ?: "Invalid matrix manifest",
                )
        }
        return results
    }
}
