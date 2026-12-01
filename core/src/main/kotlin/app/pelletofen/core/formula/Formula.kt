package app.pelletofen.core.formula

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/** Thrown when a register formula cannot be parsed or evaluated. */
class FormulaException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/**
 * Small, safe evaluator for the register formulas of the cloud register map.
 *
 * There is no eval and no script engine: the expression is tokenized and evaluated by a
 * recursive descent parser with Python semantics, because the formulas are written for
 * Python-like evaluators (`#/2`, `IF(#>32767,(#-65536)/10,#/10)`, `# Mod 16`).
 *
 * Supported: numbers (decimal, `1e3`, `0x1F`), `#` (the register value), `+ - * / // % ** Mod`,
 * parentheses, comparisons (chainable like Python), `and or not` (also `&& || !`),
 * `a if cond else b`, bit operators `& | ^ ~ << >>`, `True`/`False` and the functions
 * `IF(a,b,c)`, `int`, `float`, `abs`, `round`, `min`, `max`.
 *
 * Limits protect against hostile input: expression length, token count, nesting depth and
 * exponent size are bounded.
 */
object Formula {
    const val MAX_LENGTH = 512
    private const val MAX_TOKENS = 400
    private const val MAX_DEPTH = 64
    private const val MAX_EXPONENT = 512
    private val MATH = MathContext.DECIMAL64

    /** Evaluates [expression]; `#` is replaced by [hash]. */
    fun evaluate(expression: String, hash: BigDecimal? = null): BigDecimal {
        if (expression.length > MAX_LENGTH) throw FormulaException("formula too long")
        val tokens = Tokenizer(expression).tokenize()
        if (tokens.size > MAX_TOKENS) throw FormulaException("formula too complex")
        val parser = Parser(tokens, hash)
        val result = parser.parseExpression()
        if (!parser.atEnd()) throw FormulaException("unexpected '${parser.peekText()}'")
        return result
    }

    /** Evaluates [expression] and truncates the result towards zero, like Python's `int()`. */
    fun evaluateToLong(expression: String, hash: BigDecimal? = null): Long = truncate(evaluate(expression, hash))

    fun truncate(value: BigDecimal): Long = try {
        value.setScale(0, RoundingMode.DOWN).longValueExact()
    } catch (e: ArithmeticException) {
        throw FormulaException("value out of range", e)
    }

    // ---------------------------------------------------------------- tokens

    private sealed interface Token {
        data class Num(val value: BigDecimal) : Token
        data class Id(val name: String) : Token
        data class Op(val op: String) : Token
        data object Hash : Token
    }

    private class Tokenizer(private val s: String) {
        private var i = 0
        private val out = ArrayList<Token>()

        fun tokenize(): List<Token> {
            while (i < s.length) {
                val c = s[i]
                when {
                    c.isWhitespace() -> i++
                    c == '#' -> {
                        out += Token.Hash
                        i++
                    }
                    c.isDigit() || (c == '.' && i + 1 < s.length && s[i + 1].isDigit()) -> number()
                    c.isLetter() || c == '_' -> identifier()
                    else -> operator(c)
                }
            }
            return out
        }

        private fun number() {
            val start = i
            if (s[i] == '0' && i + 1 < s.length && (s[i + 1] == 'x' || s[i + 1] == 'X')) {
                i += 2
                val digitsStart = i
                while (i < s.length && Character.digit(s[i], 16) >= 0) i++
                if (i == digitsStart || i - digitsStart > 15) throw FormulaException("invalid hex number")
                out += Token.Num(BigDecimal(s.substring(digitsStart, i).toLong(16)))
                return
            }
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                val save = i
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                if (i < s.length && s[i].isDigit()) {
                    while (i < s.length && s[i].isDigit()) i++
                } else {
                    i = save
                }
            }
            val text = s.substring(start, i)
            val value = try {
                BigDecimal(text)
            } catch (e: NumberFormatException) {
                throw FormulaException("invalid number '$text'", e)
            }
            if (value.abs() > BigDecimal("1e30")) throw FormulaException("number too large")
            out += Token.Num(value)
        }

        private fun identifier() {
            val start = i
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) i++
            val name = s.substring(start, i)
            // "Mod" is the modulo operator of the register maps.
            out += if (name.equals("mod", ignoreCase = true)) Token.Op("%") else Token.Id(name)
        }

        private fun operator(c: Char) {
            val two = if (i + 1 < s.length) s.substring(i, i + 2) else ""
            if (two in TWO_CHAR_OPS) {
                out += Token.Op(two)
                i += 2
                return
            }
            if (c in SINGLE_CHAR_OPS) {
                out += Token.Op(c.toString())
                i++
                return
            }
            throw FormulaException("unknown character '$c'")
        }
    }

    private val TWO_CHAR_OPS = setOf("**", "//", "<=", ">=", "==", "!=", "<>", "<<", ">>", "&&", "||")
    private const val SINGLE_CHAR_OPS = "+-*/%()<>,&|^~!"

    // ---------------------------------------------------------------- parser

    private class Parser(private val tokens: List<Token>, private val hash: BigDecimal?) {
        private var pos = 0
        private var depth = 0

        fun atEnd() = pos >= tokens.size

        fun peekText(): String = when (val t = tokens.getOrNull(pos)) {
            is Token.Num -> t.value.toPlainString()
            is Token.Id -> t.name
            is Token.Op -> t.op
            Token.Hash -> "#"
            null -> "end"
        }

        private fun isOp(vararg ops: String): Boolean {
            val t = tokens.getOrNull(pos)
            return t is Token.Op && t.op in ops
        }

        private fun isKeyword(word: String): Boolean {
            val t = tokens.getOrNull(pos)
            return t is Token.Id && t.name.equals(word, ignoreCase = true)
        }

        private fun opAt(): String = (tokens[pos] as Token.Op).op

        private fun expectOp(op: String) {
            if (!isOp(op)) throw FormulaException("'$op' expected but found '${peekText()}'")
            pos++
        }

        private inline fun <T> nested(block: () -> T): T {
            if (++depth > MAX_DEPTH) throw FormulaException("formula nested too deeply")
            try {
                return block()
            } finally {
                depth--
            }
        }

        // expression := or ('if' or 'else' expression)?
        fun parseExpression(): BigDecimal = nested {
            val value = parseOr()
            if (isKeyword("if")) {
                pos++
                val condition = parseOr()
                if (!isKeyword("else")) throw FormulaException("'else' expected")
                pos++
                val other = parseExpression()
                if (truthy(condition)) value else other
            } else {
                value
            }
        }

        private fun parseOr(): BigDecimal {
            var value = parseAnd()
            while (isKeyword("or") || isOp("||")) {
                pos++
                val right = parseAnd()
                value = if (truthy(value)) value else right
            }
            return value
        }

        private fun parseAnd(): BigDecimal {
            var value = parseNot()
            while (isKeyword("and") || isOp("&&")) {
                pos++
                val right = parseNot()
                value = if (truthy(value)) right else value
            }
            return value
        }

        private fun parseNot(): BigDecimal = nested {
            if (isKeyword("not") || isOp("!")) {
                pos++
                bool(!truthy(parseNot()))
            } else {
                parseComparison()
            }
        }

        private fun parseComparison(): BigDecimal {
            var left = parseBitOr()
            var compared = false
            var result = true
            while (isOp("<", ">", "<=", ">=", "==", "!=", "<>")) {
                val op = opAt()
                pos++
                val right = parseBitOr()
                val c = left.compareTo(right)
                val ok = when (op) {
                    "<" -> c < 0
                    ">" -> c > 0
                    "<=" -> c <= 0
                    ">=" -> c >= 0
                    "==" -> c == 0
                    else -> c != 0
                }
                result = result && ok
                compared = true
                left = right
            }
            return if (compared) bool(result) else left
        }

        private fun parseBitOr(): BigDecimal {
            var v = parseBitXor()
            while (isOp("|")) {
                pos++
                v = BigDecimal(integer(v) or integer(parseBitXor()))
            }
            return v
        }

        private fun parseBitXor(): BigDecimal {
            var v = parseBitAnd()
            while (isOp("^")) {
                pos++
                v = BigDecimal(integer(v) xor integer(parseBitAnd()))
            }
            return v
        }

        private fun parseBitAnd(): BigDecimal {
            var v = parseShift()
            while (isOp("&")) {
                pos++
                v = BigDecimal(integer(v) and integer(parseShift()))
            }
            return v
        }

        private fun parseShift(): BigDecimal {
            var v = parseAdditive()
            while (isOp("<<", ">>")) {
                val op = opAt()
                pos++
                val n = integer(parseAdditive())
                if (n < 0 || n > 62) throw FormulaException("invalid shift count")
                v = BigDecimal(if (op == "<<") integer(v) shl n.toInt() else integer(v) shr n.toInt())
            }
            return v
        }

        private fun parseAdditive(): BigDecimal {
            var v = parseMultiplicative()
            while (isOp("+", "-")) {
                val op = opAt()
                pos++
                val r = parseMultiplicative()
                v = if (op == "+") v.add(r) else v.subtract(r)
            }
            return v
        }

        private fun parseMultiplicative(): BigDecimal {
            var v = parseUnary()
            while (isOp("*", "/", "//", "%")) {
                val op = opAt()
                pos++
                val r = parseUnary()
                v = when (op) {
                    "*" -> v.multiply(r)
                    else -> {
                        if (r.signum() == 0) throw FormulaException("division by zero")
                        when (op) {
                            "/" -> v.divide(r, MATH)
                            "//" -> v.divide(r, 0, RoundingMode.FLOOR)
                            // Python modulo: the result has the sign of the divisor.
                            else -> v.subtract(r.multiply(v.divide(r, 0, RoundingMode.FLOOR)))
                        }
                    }
                }
            }
            return v
        }

        // Unary minus binds weaker than **, like Python: -2**2 == -4
        private fun parseUnary(): BigDecimal = nested {
            when {
                isOp("-") -> {
                    pos++
                    parseUnary().negate()
                }
                isOp("+") -> {
                    pos++
                    parseUnary()
                }
                isOp("~") -> {
                    pos++
                    BigDecimal(integer(parseUnary()).inv())
                }
                else -> parsePower()
            }
        }

        private fun parsePower(): BigDecimal {
            val base = parsePrimary()
            if (!isOp("**")) return base
            pos++
            val exponent = parseUnary() // right associative: 2**3**2 == 2**9
            return power(base, exponent)
        }

        private fun parsePrimary(): BigDecimal {
            val token = tokens.getOrNull(pos) ?: throw FormulaException("formula ends unexpectedly")
            pos++
            return when (token) {
                is Token.Num -> token.value
                Token.Hash -> hash ?: throw FormulaException("no value for '#'")
                is Token.Op -> {
                    if (token.op != "(") throw FormulaException("unexpected '${token.op}'")
                    val v = parseExpression()
                    expectOp(")")
                    v
                }
                is Token.Id -> identifier(token.name)
            }
        }

        private fun identifier(name: String): BigDecimal {
            when (name) {
                "True", "true", "TRUE" -> return BigDecimal.ONE
                "False", "false", "FALSE" -> return BigDecimal.ZERO
            }
            if (!isOp("(")) throw FormulaException("unknown name '$name'")
            pos++
            val args = ArrayList<BigDecimal>()
            if (!isOp(")")) {
                args += parseExpression()
                while (isOp(",")) {
                    pos++
                    args += parseExpression()
                }
            }
            expectOp(")")
            return call(name, args)
        }

        private fun call(name: String, args: List<BigDecimal>): BigDecimal {
            fun arity(n: Int) {
                if (args.size != n) throw FormulaException("$name expects $n argument(s)")
            }
            return when (name.lowercase()) {
                "if" -> {
                    arity(3)
                    if (truthy(args[0])) args[1] else args[2]
                }
                "int" -> {
                    arity(1)
                    args[0].setScale(0, RoundingMode.DOWN)
                }
                "float" -> {
                    arity(1)
                    args[0]
                }
                "abs" -> {
                    arity(1)
                    args[0].abs()
                }
                "round" -> {
                    if (args.size !in 1..2) throw FormulaException("round expects 1 or 2 arguments")
                    val digits = if (args.size == 2) integer(args[1]) else 0L
                    if (digits !in -12L..12L) throw FormulaException("invalid number of digits")
                    // Python rounds half to even.
                    args[0].setScale(digits.toInt(), RoundingMode.HALF_EVEN)
                }
                "min" -> {
                    if (args.isEmpty()) throw FormulaException("min expects arguments")
                    args.min()
                }
                "max" -> {
                    if (args.isEmpty()) throw FormulaException("max expects arguments")
                    args.max()
                }
                else -> throw FormulaException("unknown function '$name'")
            }
        }

        private fun power(base: BigDecimal, exponent: BigDecimal): BigDecimal {
            val isInteger = exponent.signum() == 0 || exponent.stripTrailingZeros().scale() <= 0
            if (isInteger) {
                val n = try {
                    exponent.longValueExact()
                } catch (e: ArithmeticException) {
                    throw FormulaException("exponent too large", e)
                }
                if (kotlin.math.abs(n) > MAX_EXPONENT) throw FormulaException("exponent too large")
                if (n >= 0) return base.pow(n.toInt(), MATH)
                if (base.signum() == 0) throw FormulaException("division by zero")
                return BigDecimal.ONE.divide(base.pow((-n).toInt(), MATH), MATH)
            }
            val result = Math.pow(base.toDouble(), exponent.toDouble())
            if (result.isNaN() || result.isInfinite()) throw FormulaException("invalid power")
            return BigDecimal(result, MATH)
        }

        private fun integer(v: BigDecimal): Long = truncate(v)

        private fun truthy(v: BigDecimal) = v.signum() != 0

        private fun bool(b: Boolean) = if (b) BigDecimal.ONE else BigDecimal.ZERO
    }
}

/** Plain decimal representation without trailing zeros ("20.5", "3", "-6523.6"). */
fun BigDecimal.toPlainNumber(): String {
    if (signum() == 0) return "0"
    val stripped = stripTrailingZeros()
    return if (stripped.scale() < 0) stripped.setScale(0).toPlainString() else stripped.toPlainString()
}
