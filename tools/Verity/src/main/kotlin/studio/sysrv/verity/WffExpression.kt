// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.*

sealed interface Value {
    data class Num(val value: Double) : Value

    data class Str(val value: String) : Value

    data class Bool(val value: Boolean) : Value

    data object Null : Value
}

class WffExpressionException(message: String) : IllegalArgumentException(message)

interface CompiledExpression {
    /** All syntactically referenced inputs, including inactive branches. */
    val variables: Set<String>

    fun evaluate(resolve: (String) -> Value): Value
}

/**
 * Deterministic, bounded host-side WFF expression evaluator. Missing data is never guessed; the
 * caller supplies explicitly typed values. This is not a Wear renderer.
 */
object WffExpression {
    const val MAX_SOURCE = 65_536
    const val MAX_TOKENS = 16_384
    const val MAX_DEPTH = 128
    const val MAX_STRING = 16_384

    fun compile(text: String): CompiledExpression {
        if (text.length > MAX_SOURCE) fail("expression exceeds $MAX_SOURCE characters")
        val parser = Parser(Lexer(text).lex())
        val root = parser.parse()
        val refs = parser.refs.toSet()
        return object : CompiledExpression {
            override val variables = refs

            override fun evaluate(resolve: (String) -> Value): Value = root.eval(resolve).checked()
        }
    }

    private fun fail(message: String): Nothing = throw WffExpressionException(message)

    private fun Value.checked(): Value =
        when (this) {
            is Value.Num -> if (value.isFinite()) this else fail("non-finite numeric result")
            is Value.Str ->
                if (value.length <= MAX_STRING) this
                else fail("string exceeds $MAX_STRING characters")
            else -> this
        }

    private fun Value.num(): Double =
        (this as? Value.Num)?.value ?: fail("expected number, got ${this::class.simpleName}")

    // clamp explicitly converts inputs to floating-point values in WFF. The
    // host models bounded, locale-independent decimal strings; unsupported
    // text, nonfinite values and booleans still fail rather than guessing.
    private val clampDecimal = Regex("[+-]?[0-9]+(?:\\.[0-9]+)?")

    private fun Value.clampNumber(): Double =
        when (this) {
            is Value.Num -> value.takeIf(Double::isFinite) ?: fail("non-finite clamp operand")
            is Value.Str -> {
                if (value.length !in 1..32 || !clampDecimal.matches(value))
                    fail("unsupported numeric string in clamp")
                value.toDoubleOrNull()?.takeIf(Double::isFinite)
                    ?: fail("invalid numeric clamp operand")
            }
            else -> fail("expected numeric clamp operand, got ${this::class.simpleName}")
        }

    private fun Value.str(): String =
        (this as? Value.Str)?.value ?: fail("expected string, got ${this::class.simpleName}")

    private fun Value.truth(): Boolean =
        when (this) {
            is Value.Bool -> value
            is Value.Num -> value != 0.0
            else ->
                fail("expected boolean or numeric logical operand, got ${this::class.simpleName}")
        }

    private fun Value.integral(): Int {
        val n = num()
        if (n < Int.MIN_VALUE.toDouble() || n > Int.MAX_VALUE.toDouble() || n != truncate(n))
            fail("expected 32-bit integer")
        return n.toInt()
    }

    private fun Value.equal(other: Value): Boolean =
        when {
            this === Value.Null || other === Value.Null -> this === other
            this is Value.Num && other is Value.Num -> value == other.value
            this is Value.Str && other is Value.Str -> value == other.value
            this is Value.Bool && other is Value.Bool -> value == other.value
            else -> fail("equality requires compatible types")
        }

    private fun n(value: Double): Value = Value.Num(value).checked()

    private fun s(value: String): Value = Value.Str(value).checked()

    private fun b(value: Boolean): Value = Value.Bool(value)

    private val referencePattern = Regex("[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)*")

    private enum class Kind {
        NUMBER,
        STRING,
        REF,
        IDENT,
        OP,
        END,
    }

    private data class Token(val kind: Kind, val value: String, val at: Int)

    private class Lexer(private val source: String) {
        private var i = 0
        private val out = ArrayList<Token>()

        private fun add(kind: Kind, value: String, at: Int) {
            if (out.size >= MAX_TOKENS) fail("too many tokens at offset $at")
            out.add(Token(kind, value, at))
        }

        fun lex(): List<Token> {
            while (i < source.length) {
                val start = i
                val ch = source[i]
                when {
                    ch.isWhitespace() -> i++
                    ch == '[' -> {
                        val end = source.indexOf(']', i + 1)
                        if (end == -1) fail("unclosed data reference at offset $start")
                        val name = source.substring(i + 1, end)
                        if (name.length !in 1..256 || !name.matches(referencePattern))
                            fail("invalid reference at offset $start")
                        add(Kind.REF, name, start)
                        i = end + 1
                    }
                    ch == '"' -> {
                        i++
                        val value = StringBuilder()
                        while (i < source.length && source[i] != '"') {
                            val c = source[i++]
                            if (c == '\\') {
                                if (i == source.length) fail("unterminated escape at offset $start")
                                when (val escaped = source[i++]) {
                                    '"',
                                    '\\' -> value.append(escaped)
                                    'n' -> value.append('\n')
                                    'r' -> value.append('\r')
                                    't' -> value.append('\t')
                                    else -> fail("unsupported escape at offset ${i - 1}")
                                }
                            } else value.append(c)
                            if (value.length > MAX_STRING)
                                fail("string literal too long at offset $start")
                        }
                        if (i == source.length) fail("unclosed string at offset $start")
                        i++
                        add(Kind.STRING, value.toString(), start)
                    }
                    ch in '0'..'9' || (ch == '.' && source.getOrNull(i + 1) in '0'..'9') -> {
                        while (source.getOrNull(i) in '0'..'9') i++
                        if (source.getOrNull(i) == '.') {
                            i++
                            while (source.getOrNull(i) in '0'..'9') i++
                        }
                        if (source.getOrNull(i) == 'e' || source.getOrNull(i) == 'E') {
                            i++
                            if (source.getOrNull(i) == '+' || source.getOrNull(i) == '-') i++
                            val exponentStart = i
                            while (source.getOrNull(i) in '0'..'9') i++
                            if (i == exponentStart) fail("missing exponent at offset $start")
                        }
                        add(Kind.NUMBER, source.substring(start, i), start)
                    }
                    ch == '_' || ch in 'A'..'Z' || ch in 'a'..'z' -> {
                        i++
                        while (
                            i < source.length && (source[i] == '_' || source[i].isLetterOrDigit())
                        ) i++
                        add(Kind.IDENT, source.substring(start, i), start)
                    }
                    else -> {
                        val pair = source.substring(i, min(i + 2, source.length))
                        if (pair in setOf("==", "!=", "<=", ">=", "&&", "||")) {
                            add(Kind.OP, pair, start)
                            i += 2
                        } else if (ch in "+-*/%()?:,!<>&|~") {
                            add(Kind.OP, ch.toString(), start)
                            i++
                        } else fail("unsupported character at offset $start")
                    }
                }
            }
            out.add(Token(Kind.END, "", source.length))
            return out
        }
    }

    private sealed interface Node {
        val depth: Int

        fun eval(resolve: (String) -> Value): Value
    }

    private data class Literal(val value: Value) : Node {
        override val depth = 1

        override fun eval(resolve: (String) -> Value) = value
    }

    private data class Reference(val name: String) : Node {
        override val depth = 1

        override fun eval(resolve: (String) -> Value): Value = resolve(name).checked()
    }

    private data class Unary(val op: String, val child: Node) : Node {
        override val depth = child.depth + 1

        override fun eval(resolve: (String) -> Value): Value {
            val a = child.eval(resolve)
            return when (op) {
                "+" -> n(a.num())
                "-" -> n(-a.num())
                "!" -> b(!a.truth())
                "~" -> n(a.integral().inv().toDouble())
                else -> fail("unknown unary operator $op")
            }
        }
    }

    private data class Binary(val op: String, val left: Node, val right: Node) : Node {
        override val depth = max(left.depth, right.depth) + 1

        override fun eval(resolve: (String) -> Value): Value {
            val a = left.eval(resolve)
            if (op == "&&") return b(a.truth() && right.eval(resolve).truth())
            if (op == "||") return b(a.truth() || right.eval(resolve).truth())
            val c = right.eval(resolve)
            return when (op) {
                "+" -> n(a.num() + c.num())
                "-" -> n(a.num() - c.num())
                "*" -> n(a.num() * c.num())
                "/" -> {
                    if (c.num() == 0.0) fail("division by zero")
                    n(a.num() / c.num())
                }
                "%" -> {
                    if (c.num() == 0.0) fail("remainder by zero")
                    n(a.num() % c.num())
                }
                "==" -> b(a.equal(c))
                "!=" -> b(!a.equal(c))
                "<" -> b(a.num() < c.num())
                ">" -> b(a.num() > c.num())
                "<=" -> b(a.num() <= c.num())
                ">=" -> b(a.num() >= c.num())
                "&" -> n((a.integral() and c.integral()).toDouble())
                "|" -> n((a.integral() or c.integral()).toDouble())
                else -> fail("unknown binary operator $op")
            }
        }
    }

    private data class Conditional(val condition: Node, val yes: Node, val no: Node) : Node {
        override val depth = maxOf(condition.depth, yes.depth, no.depth) + 1

        override fun eval(resolve: (String) -> Value) =
            if (condition.eval(resolve).truth()) yes.eval(resolve) else no.eval(resolve)
    }

    private data class Call(val name: String, val args: List<Node>) : Node {
        override val depth = (args.maxOfOrNull { it.depth } ?: 0) + 1

        override fun eval(resolve: (String) -> Value): Value =
            invoke(name, args.map { it.eval(resolve) })
    }

    private val precedence =
        mapOf(
            "||" to 1,
            "&&" to 2,
            "|" to 3,
            "&" to 5,
            "==" to 6,
            "!=" to 6,
            "<" to 7,
            "<=" to 7,
            ">" to 7,
            ">=" to 7,
            "+" to 9,
            "-" to 9,
            "*" to 10,
            "/" to 10,
            "%" to 10,
        )
    private val arities =
        mapOf(
            "round" to 1,
            "floor" to 1,
            "ceil" to 1,
            "abs" to 1,
            "sqrt" to 1,
            "sin" to 1,
            "cos" to 1,
            "tan" to 1,
            "asin" to 1,
            "acos" to 1,
            "atan" to 1,
            "rad" to 1,
            "deg" to 1,
            "log" to 1,
            "log2" to 1,
            "log10" to 1,
            "exp" to 1,
            "expm1" to 1,
            "fract" to 1,
            "cbrt" to 1,
            "pow" to 2,
            "clamp" to 3,
            "numberFormat" to 2,
            "textLength" to 1,
            "subText" to 3,
            "colorRgb" to 3,
            "colorArgb" to 4,
        )

    private class Parser(private val tokens: List<Token>) {
        var pos = 0
        val refs = linkedSetOf<String>()

        private fun peek() = tokens[pos]

        private fun match(s: String): Boolean {
            if (peek().kind != Kind.OP || peek().value != s) return false
            pos++
            return true
        }

        private fun requireOp(s: String) {
            if (!match(s)) fail("expected '$s' at offset ${peek().at}")
        }

        private fun bound(node: Node): Node {
            if (node.depth > MAX_DEPTH) fail("expression tree too deep at offset ${peek().at}")
            return node
        }

        fun parse(): Node {
            val node = expr(0, 0)
            if (peek().kind != Kind.END) fail("unexpected token at offset ${peek().at}")
            return node
        }

        private fun expr(minimum: Int, nesting: Int): Node {
            if (nesting > MAX_DEPTH) fail("expression nested too deeply at offset ${peek().at}")
            var left = prefix(nesting)
            while (peek().kind == Kind.OP) {
                val op = peek().value
                if (op == "?" && minimum == 0) {
                    pos++
                    val yes = expr(0, nesting + 1)
                    requireOp(":")
                    val no = expr(0, nesting + 1)
                    left = bound(Conditional(left, yes, no))
                    continue
                }
                val priority = precedence[op] ?: break
                if (priority < minimum) break
                pos++
                val right = expr(priority + 1, nesting + 1)
                left = bound(Binary(op, left, right))
            }
            return left
        }

        private fun prefix(nesting: Int): Node {
            val token = peek()
            if (token.kind == Kind.END) fail("expected expression at offset ${token.at}")
            pos++
            return when (token.kind) {
                Kind.NUMBER ->
                    Literal(
                        n(
                            token.value.toDoubleOrNull()
                                ?: fail("invalid number at offset ${token.at}")
                        )
                    )
                Kind.STRING -> Literal(s(token.value))
                Kind.REF -> {
                    refs.add(token.value)
                    Reference(token.value)
                }
                Kind.IDENT ->
                    when (token.value) {
                        "true" -> Literal(b(true))
                        "false" -> Literal(b(false))
                        "null" -> Literal(Value.Null)
                        else -> {
                            val arity =
                                arities[token.value]
                                    ?: fail(
                                        "unsupported function or bare symbol '${token.value}' at offset ${token.at}"
                                    )
                            requireOp("(")
                            val args = ArrayList<Node>(arity)
                            if (!match(")")) {
                                do {
                                    if (args.size == arity)
                                        fail("too many arguments to ${token.value}")
                                    args.add(expr(0, nesting + 1))
                                } while (match(","))
                                requireOp(")")
                            }
                            if (args.size != arity)
                                fail("${token.value} takes $arity argument(s), got ${args.size}")
                            bound(Call(token.value, args))
                        }
                    }
                Kind.OP ->
                    when (token.value) {
                        "(" -> {
                            val child = expr(0, nesting + 1)
                            requireOp(")")
                            child
                        }
                        "+",
                        "-",
                        "!",
                        "~" -> bound(Unary(token.value, expr(11, nesting + 1)))
                        else -> fail("unexpected operator at offset ${token.at}")
                    }
                Kind.END -> fail("unexpected end")
            }
        }
    }

    private fun invoke(name: String, a: List<Value>): Value {
        fun x(i: Int) = a[i].num()
        fun channel(i: Int): Int =
            a[i].integral().also { if (it !in 0..255) fail("color channel out of range") }
        return when (name) {
            "round" -> n(floor(x(0) + 0.5))
            "floor" -> n(floor(x(0)))
            "ceil" -> n(ceil(x(0)))
            "abs" -> n(abs(x(0)))
            "sqrt" -> n(sqrt(x(0)))
            "sin" -> n(sin(x(0)))
            "cos" -> n(cos(x(0)))
            "tan" -> n(tan(x(0)))
            "asin" -> n(asin(x(0)))
            "acos" -> n(acos(x(0)))
            "atan" -> n(atan(x(0)))
            "rad" -> n(Math.toRadians(x(0)))
            "deg" -> n(Math.toDegrees(x(0)))
            "log" -> n(ln(x(0)))
            "log2" -> n(log10(x(0)) / log10(2.0))
            "log10" -> n(log10(x(0)))
            "exp" -> n(exp(x(0)))
            "expm1" -> n(if (x(0) == 1.0) expm1(x(0)) else exp(x(0)) - 1.0)
            "fract" -> n(x(0) - truncate(x(0)))
            "cbrt" -> n(Math.cbrt(x(0)))
            "pow" -> n(x(0).pow(x(1)))
            "clamp" -> {
                val value = a[0].clampNumber()
                val lower = a[1].clampNumber()
                val upper = a[2].clampNumber()
                if (lower > upper) fail("clamp bounds reversed")
                n(value.coerceIn(lower, upper))
            }
            "colorRgb",
            "colorArgb" -> {
                val offset = if (name == "colorArgb") 1 else 0
                val alpha = if (offset == 1) channel(0) else 255
                val color =
                    (alpha shl 24) or
                        (channel(offset) shl 16) or
                        (channel(offset + 1) shl 8) or
                        channel(offset + 2)
                n(color.toDouble())
            }
            "textLength" -> n(a[0].str().length.toDouble())
            "subText" -> {
                val str = a[0].str()
                val start = a[1].integral()
                val end = a[2].integral()
                if (start < 0 || end < start || end > str.length)
                    fail("substring indices outside input")
                s(str.substring(start, end))
            }
            "numberFormat" -> {
                val pattern = a[0].str()
                if (pattern.length !in 1..128) fail("number pattern exceeds safe limits")
                val result =
                    try {
                        DecimalFormat(pattern, DecimalFormatSymbols.getInstance(Locale.ROOT))
                            .format(x(1))
                    } catch (_: IllegalArgumentException) {
                        fail("invalid number format pattern or operand")
                    }
                s(result)
            }
            else -> fail("unsupported function $name")
        }
    }
}
