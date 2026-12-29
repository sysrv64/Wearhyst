// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.awa

import java.io.File
import java.util.Base64
import java.util.Locale

private fun encoded(text: String) =
    Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(Charsets.UTF_8))

private fun styleRow(
    name: String = "future",
    faces: String = "existing,future-face",
    label: String = "Future",
) = listOf(name, encoded(label), encoded("Будущее"), encoded("未来"), faces).joinToString("\t")

/** Exercises the actual bounded parser used after WHC authentication. */
fun main(args: Array<String>) {
    val known = setOf("existing", "future-face")
    var checks = 0
    fun expectFailure(data: String, descriptions: Boolean = false) {
        check(
            runCatching {
                if (descriptions) parseCatalogueDescriptions(data.toByteArray(), known)
                else parseCatalogueStyles(data.toByteArray(), known)
            }
                .isFailure
        ) {
            "Parser accepted invalid signed metadata"
        }
        checks++
    }
    val styles = parseCatalogueStyles(("WHS1\n" + styleRow() + "\n").toByteArray(), known)
    check(styles.single().id == "future" && styles.single().faceIds == known)
    check(styles.single().label(Locale.forLanguageTag("ru-KZ")) == "Будущее")
    check(styles.single().label(Locale.forLanguageTag("zh-CN")) == "未来")
    check(styles.single().label(Locale.JAPANESE) == "Future")
    check(parseCatalogueStyles("WHS1\n".toByteArray(), known).isEmpty())
    checks += 5
    expectFailure("WHS1\n" + styleRow("all") + "\n")
    expectFailure("WHS1\n" + styleRow("Future") + "\n")
    expectFailure("WHS1\n" + styleRow(faces = "existing,unknown") + "\n")
    expectFailure("WHS1\n" + styleRow(faces = "future-face,existing") + "\n")
    expectFailure("WHS1\n" + styleRow(faces = "existing,existing") + "\n")
    expectFailure("WHS1\n" + styleRow() + "\n" + styleRow() + "\n")
    expectFailure("WHS1\n" + styleRow(label = "safe\u202elabel") + "\n")
    expectFailure("WHS1\n" + styleRow(label = "x".repeat(65)) + "\n")
    expectFailure("WHS1\n" + styleRow())
    val descriptions =
        parseCatalogueDescriptions(
            ("WHD1\nexisting\t" + encoded("First") + "\nfuture-face\t" + encoded("Future") + "\n")
                .toByteArray(),
            known,
        )
    check(descriptions == mapOf("existing" to "First", "future-face" to "Future"))
    checks++
    expectFailure("WHD1\nexisting\t" + encoded("First") + "\n", descriptions = true)
    expectFailure(
        "WHD1\nexisting\t" + encoded("First") + "\nunknown\t" + encoded("Bad") + "\n",
        descriptions = true,
    )
    if (args.isNotEmpty()) {
        val key = File(args[0]).readBytes()
        CollectionFile.load(File(args[1]), key).use { store ->
            store.verifyAll()
            check(store.styles.isNotEmpty() && store.faces.all { !it.summary.isNullOrBlank() })
            checks++
        }
        CollectionFile.load(File(args[2]), key).use { store ->
            store.verifyAll()
            check(store.styles.isEmpty() && store.faces.all { it.summary == null })
            checks++
        }
        args.drop(3).forEach { path ->
            check(
                runCatching { CollectionFile.load(File(path), key).use { it.verifyAll() } }
                    .isFailure
            )
            checks++
        }
    }
    println("Catalogue metadata: $checks checks passed")
}
