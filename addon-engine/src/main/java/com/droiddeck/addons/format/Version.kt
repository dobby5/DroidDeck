package com.droiddeck.addons.format

/**
 * A dotted version such as `1.4.2`, `1.4.2-beta.1` or the app's `0.8.0085`. Components compare as numbers; a
 * pre-release sorts before its release.
 */
class Version private constructor(val parts: List<Long>, val pre: String?) : Comparable<Version> {
    override fun compareTo(other: Version): Int {
        for (i in 0 until maxOf(parts.size, other.parts.size)) {
            val c = parts.getOrElse(i) { 0 }.compareTo(other.parts.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return when {
            pre == other.pre -> 0
            pre == null -> 1
            other.pre == null -> -1
            else -> pre.compareTo(other.pre)
        }
    }

    fun part(index: Int): Long = parts.getOrElse(index) { 0 }

    override fun equals(other: Any?) = other is Version && compareTo(other) == 0
    override fun hashCode() = parts.dropLastWhile { it == 0L }.hashCode() * 31 + (pre?.hashCode() ?: 0)
    override fun toString() = parts.joinToString(".") + (pre?.let { "-$it" } ?: "")

    companion object {
        private val PATTERN = Regex("""(\d{1,9})(\.\d{1,9}){0,3}(-[0-9A-Za-z.]{1,32})?""")

        fun parse(text: String): Version? {
            val t = text.trim()
            if (!PATTERN.matches(t)) return null
            val (core, pre) = t.split('-', limit = 2).let { it[0] to it.getOrNull(1) }
            return Version(core.split('.').map { it.toLong() }, pre)
        }

        fun of(text: String): Version = parse(text) ?: throw IllegalArgumentException("not a version: $text")
    }
}

/**
 * A version requirement: `*`, an exact version, comparisons (`>=1.2`, `<2`), caret (`^1.2.0`: same major) or tilde
 * (`~1.2.0`: same minor); space-separated parts must all hold.
 */
class VersionRange private constructor(private val tests: List<(Version) -> Boolean>, private val text: String) {
    fun matches(v: Version) = tests.all { it(v) }
    override fun toString() = text

    companion object {
        fun parse(text: String): VersionRange? {
            val t = text.trim()
            if (t.isEmpty() || t == "*") return VersionRange(emptyList(), "*")
            val tests = t.split(Regex("\\s+")).map { part -> test(part) ?: return null }
            return VersionRange(tests, t)
        }

        private fun test(part: String): ((Version) -> Boolean)? {
            val op = listOf(">=", "<=", ">", "<", "=", "^", "~").firstOrNull { part.startsWith(it) } ?: ""
            val v = Version.parse(part.removePrefix(op)) ?: return null
            return when (op) {
                ">=" -> { x -> x >= v }
                "<=" -> { x -> x <= v }
                ">" -> { x -> x > v }
                "<" -> { x -> x < v }
                "^" -> { x -> x >= v && x.part(0) == v.part(0) }
                "~" -> { x -> x >= v && x.part(0) == v.part(0) && x.part(1) == v.part(1) }
                else -> { x -> x == v }
            }
        }
    }
}
