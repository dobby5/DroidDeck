package com.droiddeck.addon

import kotlin.js.Promise

/** The host's global `app`, read on every call, so a test's fresh `app` takes effect at once. */
@JsName("app")
internal external val host: dynamic

/**
 * [value] as the host takes it: lists, sets, arrays and maps become JSON arrays and objects, `Long` and `Char` become a
 * number and a string, an enum its name, and `Unit` null. Plain JavaScript objects are copied with their values
 * converted. Instances of other Kotlin classes cannot cross: send a map, [obj], [jso], or an external interface.
 */
fun toJs(value: Any?): Any? {
    when (jsTypeOf(value)) {
        "string", "boolean", "number", "function" -> return value
        "undefined" -> return null
    }
    if (value == null || value === Unit) return null
    // Plain objects and arrays come first: they are most of what crosses, and Kotlin's type checks cost far more on the engine.
    if (plain(value)) {
        val source = value.asDynamic()
        val names = keys(value)
        if (names.all { json(source[it]) }) return value
        val out: dynamic = js("({})")
        for (k in names) {
            val v = source[k]
            out[k] = if (json(v)) v else toJs(v)
        }
        return out
    }
    if (isJsArray(value)) {
        val source = value.unsafeCast<Array<Any?>>()
        val out = arrayOfNulls<Any?>(source.size)
        for (i in source.indices) {
            val v = source[i]
            out[i] = if (json(v)) v else toJs(v)
        }
        return out
    }
    return when (value) {
        is Long -> value.toDouble()
        is Char -> value.toString()
        is Enum<*> -> value.name
        is IntArray -> array(value.asIterable())
        is DoubleArray -> array(value.asIterable())
        is Iterable<*> -> array(value)
        is Map<*, *> -> {
            val out: dynamic = js("({})")
            for ((k, v) in value) out[k.toString()] = toJs(v)
            out
        }
        is Promise<*> -> value
        else -> if (value.asDynamic().constructor?.`$metadata$` != null) {
            throw IllegalArgumentException("${value::class.simpleName} cannot be sent to DroidDeck; use a map, obj(), jso() or an external interface")
        } else {
            value
        }
    }
}

/** A JavaScript object of [entries], with their values converted as [toJs] does. */
fun obj(vararg entries: Pair<String, Any?>): dynamic {
    val out: dynamic = js("({})")
    for ((k, v) in entries) out[k] = toJs(v)
    return out
}

/** A plain JavaScript object typed as the external interface [T], set up by [init]. */
inline fun <T : Any> jso(init: T.() -> Unit = {}): T = js("({})").unsafeCast<T>().apply(init)

/** The keys of a JavaScript object. */
fun keys(value: Any): Array<String> = js("Object").keys(value).unsafeCast<Array<String>>()

/** The named arguments of a host call that were given: arguments left out are not sent. */
internal fun options(vararg entries: Pair<String, Any?>): dynamic {
    val out: dynamic = js("({})")
    for ((k, v) in entries) if (v != null) out[k] = toJs(v)
    return out
}

internal fun spread(fn: dynamic, self: dynamic, args: List<Any?>): dynamic = fn.apply(self, args.map(::toJs).toTypedArray())

private fun array(items: Iterable<*>): dynamic {
    val out: dynamic = js("[]")
    for (item in items) out.push(toJs(item))
    return out
}

/** A string, number, boolean or null, which the host takes as it is. */
private fun json(v: dynamic): Boolean {
    val type = jsTypeOf(v)
    return type == "string" || type == "number" || type == "boolean" || v === null
}

private fun isJsArray(value: Any): Boolean = js("Array").isArray(value).unsafeCast<Boolean>()

private fun plain(value: Any): Boolean {
    val proto = js("Object").getPrototypeOf(value)
    return proto == null || proto === js("Object.prototype")
}
