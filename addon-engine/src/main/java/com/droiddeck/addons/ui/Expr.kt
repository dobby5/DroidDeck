package com.droiddeck.addons.ui

class ExprException(message: String) : IllegalArgumentException(message)

/** Names and functions an expression can reach: the [Expr.ROOTS] and the host's functions. */
interface Scope {
    fun root(name: String): Any?

    /** A host function such as `t(key, …)`; null when the scope has none by that name. */
    fun call(name: String, args: List<Any?>): Result<Any?>? = null
}

/**
 * A parsed expression of the screen language: literals (`1`, `2.5`, `'text'`, `true`, `null`), paths (`state.items[0].name`),
 * `+ - * / %`, comparisons, `&& || !`, `a ? b : c` and calls of built-in functions. Evaluating never changes anything.
 */
sealed class Expr {
    abstract fun eval(scope: Scope): Any?

    internal class Literal(val value: Any?) : Expr() {
        override fun eval(scope: Scope) = value
    }

    internal class Root(val name: String) : Expr() {
        override fun eval(scope: Scope) = scope.root(name)
    }

    internal class Member(val target: Expr, val key: Expr) : Expr() {
        override fun eval(scope: Scope): Any? = when (val t = target.eval(scope)) {
            is Map<*, *> -> t[Values.text(key.eval(scope))]
            is List<*> -> (key.eval(scope) as? Number)?.toInt()?.let { t.getOrNull(it) }
            else -> null
        }
    }

    internal class Unary(val op: String, val operand: Expr) : Expr() {
        override fun eval(scope: Scope): Any? {
            val v = operand.eval(scope)
            return if (op == "!") !Values.truthy(v) else Values.number(v)?.let { Values.num(-it) }
        }
    }

    internal class Binary(val op: String, val left: Expr, val right: Expr) : Expr() {
        override fun eval(scope: Scope): Any? = when (op) {
            "&&" -> left.eval(scope).let { if (Values.truthy(it)) right.eval(scope) else it }
            "||" -> left.eval(scope).let { if (Values.truthy(it)) it else right.eval(scope) }
            else -> Values.binary(op, left.eval(scope), right.eval(scope))
        }
    }

    internal class Conditional(val test: Expr, val yes: Expr, val no: Expr) : Expr() {
        override fun eval(scope: Scope) = if (Values.truthy(test.eval(scope))) yes.eval(scope) else no.eval(scope)
    }

    internal class Call(val name: String, val args: List<Expr>) : Expr() {
        override fun eval(scope: Scope): Any? {
            val values = args.map { it.eval(scope) }
            scope.call(name, values)?.let { return it.getOrNull() }
            return Values.builtin(name, values)
        }
    }

    companion object {
        const val MAX_LENGTH = 2000
        val FUNCTIONS = setOf("len", "empty", "str", "num", "contains", "lower", "upper", "round", "join", "min", "max", "t", "asset")
        val ROOTS = setOf("state", "settings", "params", "item", "index", "addon", "screen")

        fun parse(text: String): Expr = Parser(text).parse()
    }
}

/**
 * Text with embedded `${expression}` parts. A template that is a single `${…}` and nothing else evaluates to the
 * expression's value, not its text.
 */
class Template private constructor(private val parts: List<Any>) {
    val constant: Boolean get() = parts.all { it is String }

    fun eval(scope: Scope): Any? {
        if (parts.size == 1 && parts[0] is Expr) return (parts[0] as Expr).eval(scope)
        return buildString { parts.forEach { p -> append(if (p is Expr) Values.text(p.eval(scope)) else p) } }
    }

    fun text(scope: Scope): String = Values.text(eval(scope))

    companion object {
        fun parse(text: String): Template {
            val parts = mutableListOf<Any>()
            var i = 0
            val literal = StringBuilder()
            while (i < text.length) {
                if (text.startsWith("\$\$", i)) { literal.append('$'); i += 2; continue }
                if (text.startsWith("\${", i)) {
                    val end = closing(text, i + 2)
                    if (literal.isNotEmpty()) { parts += literal.toString(); literal.clear() }
                    parts += Expr.parse(text.substring(i + 2, end))
                    i = end + 1
                    continue
                }
                literal.append(text[i++])
            }
            if (literal.isNotEmpty() || parts.isEmpty()) parts += literal.toString()
            return Template(parts)
        }

        private fun closing(text: String, from: Int): Int {
            var quote: Char? = null
            var depth = 0
            for (i in from until text.length) {
                val c = text[i]
                when {
                    quote != null -> if (c == quote && text[i - 1] != '\\') quote = null
                    c == '\'' || c == '"' -> quote = c
                    c == '{' -> depth++
                    c == '}' -> if (depth == 0) return i else depth--
                }
            }
            throw ExprException("unclosed \${ in '$text'")
        }
    }
}

/** The value rules of the screen language. */
object Values {
    fun truthy(v: Any?): Boolean = when (v) {
        null, false -> false
        is Number -> v.toDouble() != 0.0
        is String -> v.isNotEmpty()
        is Collection<*> -> v.isNotEmpty()
        is Map<*, *> -> v.isNotEmpty()
        else -> true
    }

    fun number(v: Any?): Double? = when (v) {
        is Number -> v.toDouble()
        is String -> v.trim().toDoubleOrNull()
        is Boolean -> if (v) 1.0 else 0.0
        else -> null
    }

    fun num(d: Double): Any = if (d == Math.rint(d) && Math.abs(d) < 9.0e15) d.toLong() else d

    fun text(v: Any?): String = when (v) {
        null -> ""
        is Double -> if (v == Math.rint(v) && Math.abs(v) < 9.0e15) v.toLong().toString() else v.toString()
        is List<*> -> v.joinToString(", ") { text(it) }
        else -> v.toString()
    }

    fun equal(a: Any?, b: Any?): Boolean =
        if (a is Number && b is Number) a.toDouble() == b.toDouble() else a == b

    fun binary(op: String, a: Any?, b: Any?): Any? = when (op) {
        "==" -> equal(a, b)
        "!=" -> !equal(a, b)
        "<", "<=", ">", ">=" -> {
            val c = when {
                a is Number && b is Number -> a.toDouble().compareTo(b.toDouble())
                a is String && b is String -> a.compareTo(b)
                else -> null
            }
            c != null && when (op) { "<" -> c < 0; "<=" -> c <= 0; ">" -> c > 0; else -> c >= 0 }
        }
        "+" -> if (a is String || b is String) text(a) + text(b) else arith(op, a, b)
        else -> arith(op, a, b)
    }

    private fun arith(op: String, a: Any?, b: Any?): Any? {
        val x = number(a) ?: return null
        val y = number(b) ?: return null
        return when (op) {
            "+" -> num(x + y)
            "-" -> num(x - y)
            "*" -> num(x * y)
            "/" -> if (y == 0.0) null else num(x / y)
            "%" -> if (y == 0.0) null else num(x % y)
            else -> null
        }
    }

    fun builtin(name: String, args: List<Any?>): Any? {
        val a = args.getOrNull(0)
        return when (name) {
            "len" -> when (a) { is String -> a.length.toLong(); is Collection<*> -> a.size.toLong(); is Map<*, *> -> a.size.toLong(); else -> 0L }
            "empty" -> !truthy(a)
            "str" -> text(a)
            "num" -> number(a)?.let(::num)
            "contains" -> when (a) {
                is String -> text(args.getOrNull(1)).let { a.contains(it) }
                is Collection<*> -> a.any { equal(it, args.getOrNull(1)) }
                is Map<*, *> -> a.containsKey(text(args.getOrNull(1)))
                else -> false
            }
            "lower" -> text(a).lowercase()
            "upper" -> text(a).uppercase()
            "round" -> number(a)?.let { v ->
                val digits = (number(args.getOrNull(1)) ?: 0.0).toInt().coerceIn(0, 6)
                val f = Math.pow(10.0, digits.toDouble())
                num(Math.round(v * f) / f)
            }
            "join" -> (a as? List<*>)?.joinToString(text(args.getOrNull(1) ?: ", ")) { text(it) } ?: ""
            "min" -> args.mapNotNull(::number).minOrNull()?.let(::num)
            "max" -> args.mapNotNull(::number).maxOrNull()?.let(::num)
            else -> null
        }
    }
}

private class Parser(private val text: String) {
    private var pos = 0
    private var depth = 0

    fun parse(): Expr {
        if (text.length > Expr.MAX_LENGTH) throw ExprException("expression longer than ${Expr.MAX_LENGTH} characters")
        val e = ternary()
        skip()
        if (pos < text.length) fail("unexpected '${text[pos]}'")
        return e
    }

    private fun fail(message: String): Nothing = throw ExprException("$message in '$text' at ${pos + 1}")

    private fun skip() { while (pos < text.length && text[pos].isWhitespace()) pos++ }

    private fun eat(token: String): Boolean {
        skip()
        if (!text.startsWith(token, pos)) return false
        if (token == "=" || token == "!" || token == "<" || token == ">") {
            if (text.startsWith("$token=", pos)) return false
        }
        if (token == "&" || token == "|") return false
        pos += token.length
        return true
    }

    private fun nest(block: () -> Expr): Expr {
        if (++depth > 32) fail("expression nested too deeply")
        try { return block() } finally { depth-- }
    }

    private fun ternary(): Expr = nest {
        val test = or()
        if (eat("?")) {
            val yes = ternary()
            if (!eat(":")) fail("expected ':'")
            Expr.Conditional(test, yes, ternary())
        } else test
    }

    private fun or(): Expr {
        var e = and()
        while (eat("||")) e = Expr.Binary("||", e, and())
        return e
    }

    private fun and(): Expr {
        var e = equality()
        while (eat("&&")) e = Expr.Binary("&&", e, equality())
        return e
    }

    private fun equality(): Expr {
        var e = relational()
        while (true) e = when {
            eat("==") -> Expr.Binary("==", e, relational())
            eat("!=") -> Expr.Binary("!=", e, relational())
            else -> return e
        }
    }

    private fun relational(): Expr {
        var e = additive()
        while (true) e = when {
            eat("<=") -> Expr.Binary("<=", e, additive())
            eat(">=") -> Expr.Binary(">=", e, additive())
            eat("<") -> Expr.Binary("<", e, additive())
            eat(">") -> Expr.Binary(">", e, additive())
            else -> return e
        }
    }

    private fun additive(): Expr {
        var e = multiplicative()
        while (true) e = when {
            eat("+") -> Expr.Binary("+", e, multiplicative())
            eat("-") -> Expr.Binary("-", e, multiplicative())
            else -> return e
        }
    }

    private fun multiplicative(): Expr {
        var e = unary()
        while (true) e = when {
            eat("*") -> Expr.Binary("*", e, unary())
            eat("/") -> Expr.Binary("/", e, unary())
            eat("%") -> Expr.Binary("%", e, unary())
            else -> return e
        }
    }

    private fun unary(): Expr = nest {
        when {
            eat("!") -> Expr.Unary("!", unary())
            eat("-") -> Expr.Unary("-", unary())
            else -> postfix()
        }
    }

    private fun postfix(): Expr {
        var e = primary()
        while (true) {
            e = when {
                eat(".") -> Expr.Member(e, Expr.Literal(identifier() ?: fail("expected a name after '.'")))
                eat("[") -> Expr.Member(e, ternary()).also { if (!eat("]")) fail("expected ']'") }
                else -> return e
            }
        }
    }

    private fun primary(): Expr {
        skip()
        if (pos >= text.length) fail("unexpected end")
        val c = text[pos]
        if (eat("(")) return ternary().also { if (!eat(")")) fail("expected ')'") }
        if (c == '\'' || c == '"') return Expr.Literal(string(c))
        if (c.isDigit()) return Expr.Literal(number())
        val name = identifier() ?: fail("unexpected '$c'")
        return when (name) {
            "true" -> Expr.Literal(true)
            "false" -> Expr.Literal(false)
            "null" -> Expr.Literal(null)
            else -> if (eat("(")) {
                if (name !in Expr.FUNCTIONS) fail("unknown function '$name'")
                val args = mutableListOf<Expr>()
                if (!eat(")")) {
                    do args += ternary() while (eat(","))
                    if (!eat(")")) fail("expected ')'")
                }
                Expr.Call(name, args)
            } else if (name in Expr.ROOTS) Expr.Root(name)
            else fail("unknown name '$name': paths start at ${Expr.ROOTS.joinToString()}, and text is quoted, as in '$name'")
        }
    }

    private fun identifier(): String? {
        skip()
        val start = pos
        if (pos < text.length && (text[pos].isLetter() || text[pos] == '_')) {
            while (pos < text.length && (text[pos].isLetterOrDigit() || text[pos] == '_')) pos++
        }
        return if (pos > start) text.substring(start, pos) else null
    }

    private fun number(): Any {
        val start = pos
        while (pos < text.length && (text[pos].isDigit() || text[pos] == '.')) pos++
        val s = text.substring(start, pos)
        return s.toLongOrNull() ?: s.toDoubleOrNull() ?: fail("invalid number '$s'")
    }

    private fun string(quote: Char): String {
        pos++
        val out = StringBuilder()
        while (pos < text.length && text[pos] != quote) {
            if (text[pos] == '\\' && pos + 1 < text.length) pos++
            out.append(text[pos++])
        }
        if (pos >= text.length) fail("unclosed string")
        pos++
        return out.toString()
    }
}
