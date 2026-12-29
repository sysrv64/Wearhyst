/* SPDX-License-Identifier: Apache-2.0 */
package studio.sysrv.fastwwf

/** Quotes and bracketed data tokens are respected; no arbitrary-eval engine. */
internal object Expressions {
    data class Token(val start: Int, val end: Int, val value: String)

    fun sources(text: String): List<Token> {
        val out = ArrayList<Token>()
        var i = 0
        var quote = false
        while (i < text.length) {
            val c = text[i]
            if (quote && c == '\\') {
                i += 2
                continue
            }
            if (c == '"') {
                quote = !quote
                i++
                continue
            }
            if (!quote && c == '[') {
                val end = text.indexOf(']', i + 1)
                if (end >= 0) {
                    out += Token(i, end + 1, text.substring(i + 1, end))
                    i = end + 1
                    continue
                }
            }
            i++
        }
        return out
    }

    fun replace(text: String, source: (String) -> String?): String {
        val all = sources(text)
        if (all.none { source(it.value) != null }) return text
        return buildString {
            var pos = 0
            for (token in all) {
                append(text, pos, token.start)
                append(source(token.value) ?: text.substring(token.start, token.end))
                pos = token.end
            }
            append(text, pos, text.length)
        }
    }

    /** Function names outside quoted literals and bracketed data sources. */
    fun functions(text: String): Set<String> {
        val out = linkedSetOf<String>()
        var i = 0
        var quote = false
        while (i < text.length) {
            val c = text[i]
            if (quote && c == '\\') {
                i += 2
                continue
            }
            if (c == '"') {
                quote = !quote
                i++
                continue
            }
            if (quote) {
                i++
                continue
            }
            if (c == '[') {
                val end = text.indexOf(']', i + 1)
                if (end < 0) break
                i = end + 1
                continue
            }
            if (c.isLetter() || c == '_') {
                val start = i
                i++
                while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '_')) i++
                var j = i
                while (j < text.length && text[j].isWhitespace()) j++
                if (j < text.length && text[j] == '(') out += text.substring(start, i)
                continue
            }
            i++
        }
        return out
    }

    /** Positions of delimiters outside quoted strings, sources and parentheses. */
    private fun topLevel(text: String, visit: (Char, Int) -> Boolean): Int {
        var d = 0
        var inString = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (inString && c == '\\') {
                i += 2
                continue
            }
            if (c == '"') {
                inString = !inString
                i++
                continue
            }
            if (inString) {
                i++
                continue
            }
            if (c == '[') {
                val end = text.indexOf(']', i + 1)
                if (end < 0) return -1
                i = end + 1
                continue
            }
            if (c == '(') d++ else if (c == ')') d-- else if (d == 0 && visit(c, i)) return i
            i++
        }
        return -1
    }

    fun unwrap(text: String): String {
        var t = text.trim()
        while (t.startsWith('(') && t.endsWith(')')) {
            var depth = 0
            var quote = false
            var i = 0
            var early = false
            while (i < t.length) {
                val c = t[i]
                if (quote && c == '\\') {
                    i += 2
                    continue
                }
                if (c == '"') {
                    quote = !quote
                    i++
                    continue
                }
                if (!quote && c == '[') {
                    val e = t.indexOf(']', i + 1)
                    if (e < 0) {
                        early = true
                        break
                    }
                    i = e + 1
                    continue
                }
                if (!quote) {
                    if (c == '(') depth++
                    if (c == ')') depth--
                    if (depth == 0 && i < t.lastIndex) {
                        early = true
                        break
                    }
                }
                i++
            }
            if (early || depth != 0) break
            t = t.substring(1, t.lastIndex).trim()
        }
        return t
    }

    data class Ternary(val predicate: String, val yes: String, val no: String)

    fun ternary(input: String): Ternary? {
        val t = unwrap(input)
        val q = topLevel(t) { c, _ -> c == '?' }
        if (q < 0) return null
        var nested = 0
        val tail = t.substring(q + 1)
        val col =
            topLevel(tail) { c, _ ->
                if (c == '?') {
                    nested++
                    false
                } else if (c == ':') {
                    if (nested == 0) true
                    else {
                        nested--
                        false
                    }
                } else false
            }
        if (col < 0) return null
        return Ternary(
            t.substring(0, q).trim(),
            tail.substring(0, col).trim(),
            tail.substring(col + 1).trim(),
        )
    }

    fun splitArgs(input: String): List<String> {
        val out = ArrayList<String>()
        var off = 0
        while (off < input.length) {
            val sep = topLevel(input.substring(off)) { c, _ -> c == ',' }
            if (sep < 0) {
                out += input.substring(off).trim()
                return out
            }
            out += input.substring(off, off + sep).trim()
            off += sep + 1
        }
        return out
    }
}
