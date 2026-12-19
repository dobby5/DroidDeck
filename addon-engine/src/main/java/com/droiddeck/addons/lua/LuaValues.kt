package com.droiddeck.addons.lua

import com.droiddeck.addons.format.Json
import org.luaj.vm2.LuaError
import org.luaj.vm2.LuaTable
import org.luaj.vm2.LuaValue
import org.luaj.vm2.Varargs

/**
 * Converts between Lua values and plain JSON values ([Json]). A table whose keys are exactly 1..n becomes a list, any
 * other table a map with string keys; an empty table becomes an empty map. Functions, userdata and threads do not
 * convert.
 */
object LuaValues {
    const val MAX_ELEMENTS = 100_000

    fun toLua(value: Any?, depth: Int = 0): LuaValue {
        if (depth > Json.MAX_DEPTH) throw LuaError("value nested deeper than ${Json.MAX_DEPTH} levels")
        return when (value) {
            null -> LuaValue.NIL
            is LuaValue -> value
            is Boolean -> LuaValue.valueOf(value)
            is Int -> LuaValue.valueOf(value)
            is Long -> if (value in Int.MIN_VALUE..Int.MAX_VALUE) LuaValue.valueOf(value.toInt()) else LuaValue.valueOf(value.toDouble())
            is Number -> LuaValue.valueOf(value.toDouble())
            is String -> LuaValue.valueOf(value)
            is List<*> -> LuaTable().also { t -> value.forEachIndexed { i, v -> t.rawset(i + 1, toLua(v, depth + 1)) } }
            is Map<*, *> -> LuaTable().also { t -> value.forEach { (k, v) -> t.rawset(LuaValue.valueOf(k.toString()), toLua(v, depth + 1)) } }
            else -> throw LuaError("cannot pass ${value.javaClass.simpleName} to Lua")
        }
    }

    fun fromLua(value: LuaValue): Any? = Converter().convert(value, 0)

    fun args(args: Varargs, from: Int = 1): List<Any?> = (from..args.narg()).map { fromLua(args.arg(it)) }

    private class Converter {
        var elements = 0

        fun convert(value: LuaValue, depth: Int): Any? {
            if (depth > Json.MAX_DEPTH) throw LuaError("value nested deeper than ${Json.MAX_DEPTH} levels")
            if (++elements > MAX_ELEMENTS) throw LuaError("value has more than $MAX_ELEMENTS elements")
            return when {
                value.isnil() -> null
                value.isboolean() -> value.toboolean()
                value.type() == LuaValue.TNUMBER -> if (value.isinttype() || (value.todouble() == Math.rint(value.todouble()) && Math.abs(value.todouble()) < 9.0e15)) value.tolong() else value.todouble().also {
                    if (it.isNaN() || it.isInfinite()) throw LuaError("numbers must be finite")
                }
                value.isstring() -> value.tojstring()
                value.istable() -> table(value.checktable(), depth)
                else -> throw LuaError("cannot convert a ${value.typename()} to data")
            }
        }

        private fun table(t: LuaTable, depth: Int): Any {
            val n = t.length()
            var count = 0
            var k: Varargs = t.next(LuaValue.NIL)
            var arrayLike = true
            while (!k.arg1().isnil()) {
                count++
                val key = k.arg1()
                if (!(key.isinttype() && key.toint() in 1..n)) arrayLike = false
                k = t.next(key)
            }
            if (count == 0) return emptyMap<String, Any?>()
            if (arrayLike && count == n) return List(n) { convert(t.get(it + 1), depth + 1) }
            val out = LinkedHashMap<String, Any?>()
            k = t.next(LuaValue.NIL)
            while (!k.arg1().isnil()) {
                val key = k.arg1()
                if (!key.isstring() && key.type() != LuaValue.TNUMBER) throw LuaError("table keys must be strings or numbers")
                out[key.tojstring()] = convert(k.arg(2), depth + 1)
                k = t.next(key)
            }
            return out
        }
    }
}
