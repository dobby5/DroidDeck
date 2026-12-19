package com.droiddeck.addons.runtime

import android.util.JsonReader
import android.util.JsonToken
import com.droiddeck.addons.format.Json
import com.droiddeck.addons.script.ScriptError
import java.io.IOException
import java.io.Reader

/**
 * Reads only the parts of a JSON document that a shape names, without holding the rest, so a script can use a feed
 * far larger than it could parse. A shape is `true` (the whole value), an object (the listed keys, `"*"` for every
 * other key, and `"$if"` to keep an object only when its kept fields hold one of the listed values), or a one-element
 * array (each element by that shape). A value whose kind the shape does not expect is left out.
 */
class JsonShape private constructor(private val root: Any) {
    private var count = 0

    fun read(reader: Reader): Any? = JsonReader(reader).use { r ->
        r.isLenient = false
        val value = value(r, root, 0)
        if (r.peek() != JsonToken.END_DOCUMENT) throw IOException("trailing data after the JSON document")
        value.takeIf { it !== DROP }
    }

    private fun counted(v: Any?): Any? {
        if (++count > MAX_VALUES) throw IOException("the kept JSON holds more than $MAX_VALUES values")
        return v
    }

    private fun value(r: JsonReader, shape: Any, depth: Int): Any? {
        if (depth > Json.MAX_DEPTH) throw IOException("JSON nested deeper than ${Json.MAX_DEPTH} levels")
        return when {
            shape == true -> whole(r, depth)
            shape is Map<*, *> -> if (r.peek() != JsonToken.BEGIN_OBJECT) skip(r) else obj(r, shape, depth)
            shape is List<*> -> if (r.peek() != JsonToken.BEGIN_ARRAY) skip(r) else {
                val element = shape[0]!!
                val out = ArrayList<Any?>()
                r.beginArray()
                while (r.hasNext()) {
                    val v = value(r, element, depth + 1)
                    if (v !== DROP) out += v
                }
                r.endArray()
                counted(out)
            }
            else -> skip(r)
        }
    }

    private fun obj(r: JsonReader, shape: Map<*, *>, depth: Int): Any? {
        val out = LinkedHashMap<String, Any?>()
        r.beginObject()
        while (r.hasNext()) {
            val name = r.nextName()
            val sub = shape[name]?.takeIf { name != IF } ?: shape["*"]
            if (sub == null) { r.skipValue(); continue }
            val v = value(r, sub, depth + 1)
            if (v !== DROP) out[name] = v
        }
        r.endObject()
        @Suppress("UNCHECKED_CAST")
        val rules = shape[IF] as Map<String, List<Any?>>?
        if (rules != null && rules.any { (k, allowed) -> allowed.none { same(it, out[k]) } }) return DROP
        return counted(out)
    }

    private fun whole(r: JsonReader, depth: Int): Any? {
        if (depth > Json.MAX_DEPTH) throw IOException("JSON nested deeper than ${Json.MAX_DEPTH} levels")
        return when (r.peek()) {
            JsonToken.BEGIN_OBJECT -> {
                val out = LinkedHashMap<String, Any?>()
                r.beginObject()
                while (r.hasNext()) out[r.nextName()] = whole(r, depth + 1)
                r.endObject()
                counted(out)
            }
            JsonToken.BEGIN_ARRAY -> {
                val out = ArrayList<Any?>()
                r.beginArray()
                while (r.hasNext()) out += whole(r, depth + 1)
                r.endArray()
                counted(out)
            }
            JsonToken.STRING -> counted(r.nextString())
            JsonToken.NUMBER -> counted(r.nextString().let { s -> s.toLongOrNull() ?: s.toDouble() })
            JsonToken.BOOLEAN -> counted(r.nextBoolean())
            JsonToken.NULL -> { r.nextNull(); counted(null) }
            else -> throw IOException("unexpected ${r.peek()} in JSON")
        }
    }

    private fun skip(r: JsonReader): Any? {
        r.skipValue()
        return DROP
    }

    private fun same(a: Any?, b: Any?): Boolean = when {
        a is Number && b is Number -> a.toDouble() == b.toDouble()
        else -> a == b
    }

    companion object {
        const val MAX_VALUES = 2_000_000
        private const val IF = "\$if"
        private val DROP = Any()

        /** A shape from a script's value; throws a [ScriptError] that names [call] for anything else. */
        fun of(raw: Any?, call: String): JsonShape = JsonShape(check(raw, call, 0))

        private fun check(raw: Any?, call: String, depth: Int): Any {
            if (depth > Json.MAX_DEPTH) throw ScriptError("$call: the json shape is nested too deeply")
            return when (raw) {
                true -> true
                is List<*> -> listOf(check(raw.singleOrNull() ?: throw ScriptError("$call: an array in a json shape holds one shape"), call, depth + 1))
                is Map<*, *> -> raw.entries.associate { (k, v) ->
                    val key = k.toString()
                    key to if (key == IF) rules(v, call) else check(v, call, depth + 1)
                }
                else -> throw ScriptError("$call: a json shape is true, an object, or an array of one shape")
            }
        }

        private fun rules(raw: Any?, call: String): Map<String, List<Any?>> =
            (raw as? Map<*, *>)?.entries?.associate { (k, v) -> k.toString() to (v as? List<*> ?: throw ScriptError("$call: each \$if field lists the values to keep")) }
                ?: throw ScriptError("$call: \$if maps fields to the values to keep")
    }
}
