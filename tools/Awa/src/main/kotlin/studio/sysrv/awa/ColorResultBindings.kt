// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.awa

/**
 * Prove that each reported configuration token is a complete color result, not merely a substring
 * next to a question mark or colon. This deliberately recognizes only direct token leaves, constant
 * color leaves, and ternary trees. The caller checks all occurrences in the source against these
 * proven leaves, so a token used in a predicate or arithmetic invalidates that palette.
 */
internal object ColorResultBindings {
    private const val MAX_EXPRESSION = 16_384
    private const val MAX_DEPTH = 32
    private val token = Regex("\\[CONFIGURATION\\.[A-Za-z0-9_.-]+]")
    private val colorHex = Regex("#(?:[0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})")
    private val colorCall = Regex("(colorRgb|colorArgb)\\(\\s*([0-9,\\s]+)\\s*\\)")
    private val integer = Regex("-?[0-9]{1,10}")

    fun leaves(expression: String): List<String> =
        if (expression.length > MAX_EXPRESSION || !token.containsMatchIn(expression)) emptyList()
        else parse(expression, 0).orEmpty()

    private fun literal(value: String): Boolean {
        if (colorHex.matches(value)) return true
        if (
            value.length > 2 &&
                value.first() == value.last() &&
                value.first() == '"' &&
                colorHex.matches(value.substring(1, value.lastIndex))
        )
            return true
        if (
            integer.matches(value) &&
                value.toLongOrNull()?.let { it in -2_147_483_648L..4_294_967_295L } == true
        )
            return true
        val call = colorCall.matchEntire(value) ?: return false
        val components =
            call.groupValues[2].split(',').map {
                val part = it.trim()
                if (part.length !in 1..10) null else part.toIntOrNull()
            }
        return components.size == (if (call.groupValues[1] == "colorArgb") 4 else 3) &&
            components.all { it != null && it in 0..255 }
    }

    private data class Structure(
        val firstQuestion: Int,
        val matchingColon: Int,
        val outerClose: Int,
    )

    private fun structure(value: String): Structure? {
        val brackets = ArrayDeque<Char>()
        var quote: Char? = null
        var escape = false
        var question = -1
        var colon = -1
        var pending = 0
        var outerClose = -1
        for ((index, char) in value.withIndex()) {
            if (quote != null) {
                if (escape) escape = false
                else if (char == '\\') escape = true else if (char == quote) quote = null
                continue
            }
            when (char) {
                '"',
                '\'' -> quote = char
                '(',
                '[' -> {
                    if (brackets.size == MAX_DEPTH) return null
                    brackets.addLast(char)
                }
                ')',
                ']' -> {
                    val open = brackets.removeLastOrNull() ?: return null
                    if (open != (if (char == ')') '(' else '[')) return null
                    if (brackets.isEmpty() && outerClose < 0) outerClose = index
                }
                '?' ->
                    if (brackets.isEmpty() && colon < 0) {
                        if (question < 0) question = index
                        pending++
                    }
                ':' ->
                    if (brackets.isEmpty() && colon < 0) {
                        if (pending <= 0) return null
                        if (--pending == 0) colon = index
                    }
            }
        }
        if (quote != null || brackets.isNotEmpty() || pending != 0) return null
        return Structure(question, colon, outerClose)
    }

    private fun parse(expression: String, depth: Int): List<String>? {
        if (depth > MAX_DEPTH) return null
        val value = expression.trim()
        if (token.matches(value)) return listOf(value)
        if (literal(value)) return emptyList()
        val structure = structure(value) ?: return null
        if (value.startsWith('(') && structure.outerClose == value.lastIndex)
            return parse(value.substring(1, value.lastIndex), depth + 1)
        val question = structure.firstQuestion
        val colon = structure.matchingColon
        if (
            question <= 0 ||
                colon <= question ||
                colon == value.lastIndex ||
                value.substring(0, question).isBlank()
        )
            return null
        val first = parse(value.substring(question + 1, colon), depth + 1) ?: return null
        val second = parse(value.substring(colon + 1), depth + 1) ?: return null
        return first + second
    }
}
