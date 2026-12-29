// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearos.catalogue

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

internal fun invalid(message: String): Nothing = throw CatalogueException(message)

internal fun utf8(bytes: ByteArray): String = try {
    StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()
} catch (_: Exception) {
    invalid("Invalid UTF-8")
}

internal sealed interface JsonValue {
    data class Obj(val content: Map<String, JsonValue>) : JsonValue
    data class Arr(val content: List<JsonValue>) : JsonValue
    data class Str(val content: String) : JsonValue
    data class Num(val content: Long) : JsonValue
    data class Bool(val content: Boolean) : JsonValue
    data object Null : JsonValue
}

/** Bounded JSON reader: no duplicate keys, floats, nonfinite numbers,
 * permissive escapes, malformed UTF-8 or unpaired Unicode surrogates. */
internal class StrictJson(
    private val source: String,
    private val maxDepth: Int = 18,
    private val maxNodes: Int = 100_000,
    private val maxString: Int = 4096
) {
    private var position = 0
    private var nodes = 0

    fun parse(): JsonValue {
        val result = value(0)
        ws()
        if (position != source.length) invalid("Trailing JSON data")
        return result
    }

    private fun ws() {
        while (position < source.length && source[position] in " \t\r\n") position++
    }

    private fun value(depth: Int): JsonValue {
        if (depth > maxDepth || ++nodes > maxNodes) invalid("JSON complexity limit")
        ws()
        if (position >= source.length) invalid("Truncated JSON")
        return when (source[position]) {
            '{' -> obj(depth)
            '[' -> arr(depth)
            '"' -> JsonValue.Str(string())
            't' -> { literal("true"); JsonValue.Bool(true) }
            'f' -> { literal("false"); JsonValue.Bool(false) }
            'n' -> { literal("null"); JsonValue.Null }
            '-', in '0'..'9' -> JsonValue.Num(number())
            else -> invalid("Invalid JSON value")
        }
    }

    private fun literal(expected: String) {
        if (!source.startsWith(expected, position)) invalid("Invalid JSON literal")
        position += expected.length
    }

    private fun consume(ch: Char): Boolean {
        ws()
        if (position < source.length && source[position] == ch) {
            position++
            return true
        }
        return false
    }

    private fun requireChar(ch: Char) {
        if (!consume(ch)) invalid("Expected JSON delimiter")
    }

    private fun obj(depth: Int): JsonValue.Obj {
        requireChar('{')
        val map = LinkedHashMap<String, JsonValue>()
        if (consume('}')) return JsonValue.Obj(map)
        while (true) {
            ws()
            val key = string()
            if (key.length > 128 || map.containsKey(key)) invalid("Duplicate or oversized JSON key")
            requireChar(':')
            map[key] = value(depth + 1)
            if (consume('}')) return JsonValue.Obj(map)
            requireChar(',')
        }
    }

    private fun arr(depth: Int): JsonValue.Arr {
        requireChar('[')
        val list = ArrayList<JsonValue>()
        if (consume(']')) return JsonValue.Arr(list)
        while (true) {
            list.add(value(depth + 1))
            if (consume(']')) return JsonValue.Arr(list)
            requireChar(',')
        }
    }

    private fun string(): String {
        if (position >= source.length || source[position++] != '"') invalid("Expected JSON string")
        val b = StringBuilder()
        while (position < source.length) {
            val c = source[position++]
            when {
                c == '"' -> {
                    val text = b.toString()
                    var i = 0
                    while (i < text.length) {
                        val ch = text[i++]
                        if (Character.isHighSurrogate(ch)) {
                            if (i >= text.length || !Character.isLowSurrogate(text[i++])) invalid("Unpaired Unicode surrogate")
                        } else if (Character.isLowSurrogate(ch)) invalid("Unpaired Unicode surrogate")
                    }
                    return text
                }
                c == '\\' -> {
                    if (position >= source.length) invalid("Truncated JSON escape")
                    when (val e = source[position++]) {
                        '"', '\\', '/' -> b.append(e)
                        'b' -> b.append('\b')
                        'f' -> b.append('\u000c')
                        'n' -> b.append('\n')
                        'r' -> b.append('\r')
                        't' -> b.append('\t')
                        'u' -> {
                            if (source.length - position < 4) invalid("Truncated Unicode escape")
                            var code = 0
                            repeat(4) {
                                val x = source[position++].digitToIntOrNull(16) ?: invalid("Invalid Unicode escape")
                                code = code * 16 + x
                            }
                            b.append(code.toChar())
                        }
                        else -> invalid("Invalid JSON escape")
                    }
                }
                c.code < 32 -> invalid("Unescaped JSON control character")
                else -> b.append(c)
            }
            if (b.length > maxString) invalid("JSON string limit")
        }
        invalid("Truncated JSON string")
    }

    private fun number(): Long {
        val start = position
        if (source[position] == '-') position++
        if (position >= source.length) invalid("Truncated JSON number")
        if (source[position] == '0') {
            position++
            if (position < source.length && source[position] in '0'..'9') invalid("Leading zero")
        } else {
            if (source[position] !in '1'..'9') invalid("Invalid JSON number")
            while (position < source.length && source[position] in '0'..'9') position++
        }
        if (position < source.length && source[position] in ".eE") invalid("Only integral JSON numbers are supported")
        if (position - start > 20) invalid("JSON integer overflow")
        return source.substring(start, position).toLongOrNull() ?: invalid("JSON integer overflow")
    }
}

internal fun JsonValue.obj(required: Set<String>, optional: Set<String> = emptySet()): Map<String, JsonValue> {
    val value = (this as? JsonValue.Obj)?.content ?: invalid("Expected JSON object")
    if (!value.keys.containsAll(required) || value.keys.any { it !in required && it !in optional }) invalid("Unknown or missing JSON fields")
    return value
}

internal fun JsonValue.arr(max: Int): List<JsonValue> {
    val value = (this as? JsonValue.Arr)?.content ?: invalid("Expected JSON array")
    if (value.size > max) invalid("JSON array limit")
    return value
}
internal fun JsonValue.str(max: Int): String {
    val s = (this as? JsonValue.Str)?.content ?: invalid("Expected JSON string")
    if (s.isEmpty() || s.length > max || s.any { it.code < 32 }) invalid("Invalid JSON text")
    return s
}
internal fun JsonValue.num(min: Long, max: Long): Long {
    val n = (this as? JsonValue.Num)?.content ?: invalid("Expected JSON integer")
    if (n < min || n > max) invalid("JSON integer out of bounds")
    return n
}
