package com.droiddeck.addon

/** A setting the manifest declares; the generated `Settings` object holds one for each, typed by its kind. */
value class Setting<T>(val key: String)

/** A key of the default locale; the generated `Strings` object holds one for each. Wrap a key built at run time yourself. */
value class LocaleKey(val key: String)

/** A screen of the package, such as `ui/main.json`; the generated `Screens` object holds one for each. */
value class ScreenPath(val path: String)

/** An event the manifest declares under `events`; the generated `Events` object holds one for each. */
value class EventName(val name: String)

/** A row of a table in `storage/schema.json`. The generated row interface of each table adds its columns. */
external interface Row {
    val id: Int
}

/** A table of `storage/schema.json`; the generated `Tables` object holds one for each, with its columns. */
open class Table<R : Row>(val name: String) {
    val id: Column<R, Int> = Column("id")
}

/** A column of a table, for conditions and ordering. */
class Column<R : Row, T>(val name: String)

/** Rows whose columns meet every condition, built with [eq], [ne], [lt], [le], [gt], [ge], [like], [oneOf] and [and]. */
class Where<R : Row> internal constructor(internal val conditions: Map<String, Map<String, Any?>>) {
    internal fun js(): dynamic {
        val out: dynamic = js("({})")
        for ((column, ops) in conditions) {
            out[column] = if (ops.size == 1 && ops.containsKey("=")) toJs(ops["="]) else obj(*ops.toList().toTypedArray())
        }
        return out
    }
}

private fun <R : Row> Column<R, *>.condition(op: String, value: Any?) = Where<R>(mapOf(name to mapOf(op to value)))

/** The column holds [value]; null matches an empty column. */
infix fun <R : Row, T> Column<R, T>.eq(value: T?): Where<R> = condition("=", value)

/** The column does not hold [value]; null matches a filled column. */
infix fun <R : Row, T> Column<R, T>.ne(value: T?): Where<R> = condition("!=", value)

infix fun <R : Row, T : Comparable<T>> Column<R, T>.lt(value: T): Where<R> = condition("<", value)

infix fun <R : Row, T : Comparable<T>> Column<R, T>.le(value: T): Where<R> = condition("<=", value)

infix fun <R : Row, T : Comparable<T>> Column<R, T>.gt(value: T): Where<R> = condition(">", value)

infix fun <R : Row, T : Comparable<T>> Column<R, T>.ge(value: T): Where<R> = condition(">=", value)

/** SQL LIKE: `%` matches any text, `_` one character, and `\` escapes them. */
infix fun <R : Row> Column<R, String>.like(pattern: String): Where<R> = condition("like", pattern)

/** The column holds one of [values]. */
infix fun <R : Row, T> Column<R, T>.oneOf(values: Collection<T>): Where<R> = condition("in", values.toList())

/** Both conditions hold. */
infix fun <R : Row> Where<R>.and(other: Where<R>): Where<R> {
    val merged = conditions.mapValues { it.value.toMutableMap() }.toMutableMap()
    for ((column, ops) in other.conditions) merged.getOrPut(column) { mutableMapOf() }.putAll(ops)
    return Where(merged)
}
