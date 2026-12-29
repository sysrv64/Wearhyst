// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest

/**
 * Pin actual verified Linux SDK36 executables and upstream validator payloads. A reviewed
 * alternative lock is explicit; never auto-trust a downloaded tool.
 */
object ToolTrust {
    private val defaults =
        mapOf(
            "schema" to "b77b94956e1429ee06e814f21aa9d4a0411b270495cbeeaa6dcd87c8e9b2750d",
            "memory" to "877c49053ffa1ca610673464b8d35673df70dc2c406c5e867e3a4bb5540659a8",
            "push" to "04dc20a0994df3eaebf025e107f7589c147b2ce8a2c628745e01a5c0a63fe4dd",
            "aapt2" to "1a6a396b9cd071f7040071fdd108718cb98c3c9f4960044f373b288993d19eb7",
            "apksigner" to "b47549e373b895ce6ca620d0c7887e674d9615ffa837a86ac601dcfd04adb0f0",
            "apksigner-jar" to "3716d9311e55d2b0918a2fd9d54ba9e406c5f6abeea700b287f11259bc163dec",
            "zipalign" to "c5f559e946de5a9e7d58792181db20383b228877812136bc469d97ae00a43b0a",
        )

    private fun hash(path: Path): String {
        require(
            Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) &&
                Files.size(path) in 1..(64L shl 20)
        )
        val d = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { stream ->
            val b = ByteArray(65536)
            while (true) {
                val n = stream.read(b)
                if (n < 0) break
                d.update(b, 0, n)
            }
        }
        return d.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    fun check(tools: OfficialTools, aapt2: Path?, overrideLock: Path? = null): List<Finding> {
        val pinned =
            try {
                if (overrideLock == null) defaults
                else {
                    require(
                        Files.isRegularFile(overrideLock, LinkOption.NOFOLLOW_LINKS) &&
                            Files.size(overrideLock) in 1..8192
                    )
                    val rows =
                        Files.readAllLines(overrideLock).filter {
                            it.isNotBlank() && !it.startsWith("#")
                        }
                    val map = linkedMapOf<String, String>()
                    for (row in rows) {
                        val p = row.split('\t')
                        require(
                            p.size == 2 &&
                                p[0] in defaults &&
                                p[1].matches(Regex("[a-f0-9]{64}")) &&
                                map.put(p[0], p[1]) == null
                        )
                    }
                    map
                }
            } catch (e: Exception) {
                return listOf(
                    Finding(
                        Severity.BLOCKED,
                        "TOOL_LOCK_INVALID",
                        overrideLock.toString(),
                        e.message ?: "Invalid reviewed lock",
                    )
                )
            }
        val paths =
            mapOf(
                "schema" to tools.schemaJar,
                "memory" to tools.memoryJar,
                "push" to tools.pushJar,
                "aapt2" to aapt2,
                "apksigner" to tools.apksigner,
                "apksigner-jar" to
                    tools.apksigner?.toAbsolutePath()?.parent?.resolve("lib/apksigner.jar"),
                "zipalign" to tools.zipalign,
            )
        return paths.entries
            .filter { it.value != null }
            .map { (name, path) ->
                try {
                    val actual = hash(requireNotNull(path))
                    val exp = pinned[name]
                    when {
                        exp == null ->
                            Finding(
                                Severity.BLOCKED,
                                "TOOL_UNPINNED",
                                name,
                                "No reviewed checksum for supplied tool",
                            )
                        actual != exp ->
                            Finding(
                                Severity.ERROR,
                                "TOOL_DIGEST_MISMATCH",
                                name,
                                "Tool does not match reviewed digest",
                                actual,
                            )
                        else ->
                            Finding(
                                Severity.INFO,
                                "TOOL_PINNED",
                                name,
                                "Tool SHA-256 verified",
                                actual,
                            )
                    }
                } catch (e: Exception) {
                    Finding(
                        Severity.BLOCKED,
                        "TOOL_UNAVAILABLE",
                        name,
                        e.message ?: "Cannot verify tool",
                    )
                }
            }
    }
}
