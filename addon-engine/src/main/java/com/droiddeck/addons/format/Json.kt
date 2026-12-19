package com.droiddeck.addons.format

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Plain JSON values as add-ons exchange them with the host: null, Boolean, Long, Double, String, List and Map with
 * string keys. Every value crossing between scripts, screens, storage and events has this shape.
 */
object Json {
    const val MAX_DEPTH = 32

    fun parse(text: String): Any? = fromOrg(JSONTokener(text).nextValue(), 0)

    fun parseObject(text: String): Map<String, Any?> =
        parse(text) as? Map<String, Any?> ?: throw IllegalArgumentException("expected a JSON object")

    fun encode(value: Any?): String = when (value) {
        null -> "null"
        is Map<*, *>, is List<*> -> toOrg(value, 0).toString()
        is String -> JSONObject.quote(value)
        else -> normalize(value, 0).toString()
    }

    /** Checks that [value] is plain JSON and returns it with numbers widened to Long or Double. */
    fun normalize(value: Any?, depth: Int = 0): Any? {
        require(depth <= MAX_DEPTH) { "value nested deeper than $MAX_DEPTH levels" }
        return when (value) {
            null, is Boolean, is String -> value
            is Int, is Long, is Short, is Byte -> (value as Number).toLong()
            is Float, is Double -> {
                val d = (value as Number).toDouble()
                require(!d.isNaN() && !d.isInfinite()) { "numbers must be finite" }
                if (d == Math.rint(d) && Math.abs(d) < 9.0e15) d.toLong() else d
            }
            is Map<*, *> -> value.entries.associate { (k, v) ->
                require(k is String) { "object keys must be strings" }
                k to normalize(v, depth + 1)
            }
            is List<*> -> value.map { normalize(it, depth + 1) }
            else -> throw IllegalArgumentException("not a JSON value: ${value.javaClass.simpleName}")
        }
    }

    private fun fromOrg(value: Any?, depth: Int): Any? {
        require(depth <= MAX_DEPTH) { "JSON nested deeper than $MAX_DEPTH levels" }
        return when (value) {
            null, JSONObject.NULL -> null
            is JSONObject -> buildMap { value.keys().forEach { k -> put(k, fromOrg(value.opt(k), depth + 1)) } }
            is JSONArray -> List(value.length()) { fromOrg(value.opt(it), depth + 1) }
            is Number -> normalize(value, depth)
            is Boolean, is String -> value
            else -> throw IllegalArgumentException("unexpected JSON value")
        }
    }

    private fun toOrg(value: Any?, depth: Int): Any {
        require(depth <= MAX_DEPTH) { "value nested deeper than $MAX_DEPTH levels" }
        return when (value) {
            null -> JSONObject.NULL
            is Map<*, *> -> JSONObject().also { o -> value.forEach { (k, v) -> o.put(k as String, toOrg(v, depth + 1)) } }
            is List<*> -> JSONArray().also { a -> value.forEach { a.put(toOrg(it, depth + 1)) } }
            else -> normalize(value, depth) ?: JSONObject.NULL
        }
    }
}

internal fun Map<String, Any?>.string(key: String): String? = this[key] as? String
internal fun Map<String, Any?>.bool(key: String): Boolean? = this[key] as? Boolean
internal fun Map<String, Any?>.long(key: String): Long? = this[key] as? Long
internal fun Map<String, Any?>.number(key: String): Double? = (this[key] as? Number)?.toDouble()
@Suppress("UNCHECKED_CAST")
internal fun Map<String, Any?>.obj(key: String): Map<String, Any?>? = this[key] as? Map<String, Any?>
internal fun Map<String, Any?>.list(key: String): List<Any?>? = this[key] as? List<Any?>
