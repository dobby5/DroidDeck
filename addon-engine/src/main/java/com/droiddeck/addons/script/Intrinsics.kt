package com.droiddeck.addons.script

import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Context
import org.mozilla.javascript.Function
import org.mozilla.javascript.ScriptRuntime
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined

/**
 * Native versions of Kotlin standard-library functions that are slow when interpreted, as the global `__droiddeck`.
 * The add-on build calls them from the compiled functions they replace, so each must return exactly what the Kotlin/JS
 * original returns.
 */
internal object Intrinsics {
    const val GLOBAL = "__droiddeck"

    fun install(global: ScriptableObject, cx: Context) {
        val o = cx.newObject(global) as ScriptableObject
        o.defineProperty("stringHash", native(global, "stringHash") { a -> text(a).hashCode() }, CONSTANT)
        o.defineProperty("trim", native(global, "trim") { a -> trim(text(a)) }, CONSTANT)
        o.preventExtensions()
        ScriptableObject.defineProperty(global, GLOBAL, o, CONSTANT)
    }

    /** `kotlin.text.isWhitespace` of Kotlin/JS. */
    fun whitespace(c: Char): Boolean = c in '\u0009'..'\u000d' || c in '\u001c'..'\u0020' || c == '\u00a0' ||
        c == '\u1680' || c in '\u2000'..'\u200a' || c == '\u2028' || c == '\u2029' || c == '\u202f' || c == '\u205f' || c == '\u3000'

    fun trim(s: String): String {
        var a = 0
        var b = s.length
        while (a < b && whitespace(s[a])) a++
        while (b > a && whitespace(s[b - 1])) b--
        return s.substring(a, b)
    }

    private const val CONSTANT = ScriptableObject.READONLY or ScriptableObject.DONTENUM or ScriptableObject.PERMANENT

    private fun text(args: Array<Any?>): String = (args.getOrNull(0) as? CharSequence)?.toString()
        ?: throw ScriptRuntime.typeError("$GLOBAL takes a string")

    private fun native(scope: Scriptable, name: String, body: (Array<Any?>) -> Any) = object : BaseFunction(scope, ScriptableObject.getFunctionPrototype(scope)) {
        override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable?, args: Array<Any?>): Any = body(args)

        override fun getFunctionName() = name
    }
}

/**
 * `Array.prototype.sort` as ES2019 defines it: stable, holes and `undefined` last. Rhino 1.7.15's sort is not stable,
 * so Kotlin's `sortedWith` and its siblings fell back to a merge sort run in script.
 */
internal object StableSort {
    fun install(global: ScriptableObject) {
        val arrays = ScriptableObject.getClassPrototype(global, "Array")
        ScriptableObject.defineProperty(arrays, "sort", object : BaseFunction(global, ScriptableObject.getFunctionPrototype(global)) {
            override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable?, args: Array<Any?>): Any =
                sort(cx, scope, ScriptRuntime.toObject(cx, scope, thisObj), args.getOrNull(0))

            override fun getFunctionName() = "sort"

            override fun getLength() = 1
        }, ScriptableObject.DONTENUM)
    }

    fun sort(cx: Context, scope: Scriptable, target: Scriptable, compare: Any?): Scriptable {
        val fn = when (compare) {
            null, Undefined.instance -> null
            is Function -> compare
            else -> throw ScriptRuntime.typeError("The comparison function must be either a function or undefined")
        }
        val length = Context.toNumber(ScriptableObject.getProperty(target, "length")).let { if (it.isNaN() || it <= 0) 0 else minOf(it, Int.MAX_VALUE.toDouble()).toInt() }
        val values = ArrayList<Any?>()
        var undefined = 0
        for (i in 0 until length) {
            when (val v = ScriptableObject.getProperty(target, i)) {
                Scriptable.NOT_FOUND -> {}
                Undefined.instance -> undefined++
                else -> values += v
            }
        }
        val top = ScriptableObject.getTopLevelScope(scope)
        val order: Comparator<Any?> = if (fn != null) Comparator { a, b ->
            val r = Context.toNumber(fn.call(cx, scope, top, arrayOf(a, b)))
            if (r < 0) -1 else if (r > 0) 1 else 0
        } else Comparator { a, b -> ScriptRuntime.toString(a).compareTo(ScriptRuntime.toString(b)) }
        val sorted = mergeSort(values.toTypedArray(), order)
        var i = 0
        for (v in sorted) ScriptableObject.putProperty(target, i++, v)
        repeat(undefined) { ScriptableObject.putProperty(target, i++, Undefined.instance) }
        while (i < length) ScriptableObject.deleteProperty(target, i++)
        return target
    }

    /** Bottom-up merge sort: stable, and unlike TimSort it accepts a comparator that contradicts itself. */
    private fun mergeSort(a: Array<Any?>, order: Comparator<Any?>): Array<Any?> {
        var src = a
        var dst = arrayOfNulls<Any?>(a.size)
        var width = 1
        while (width < a.size) {
            var lo = 0
            while (lo < a.size) {
                val mid = minOf(lo + width, a.size)
                val hi = minOf(lo + 2 * width, a.size)
                var l = lo
                var r = mid
                var k = lo
                while (l < mid && r < hi) dst[k++] = if (order.compare(src[r], src[l]) < 0) src[r++] else src[l++]
                while (l < mid) dst[k++] = src[l++]
                while (r < hi) dst[k++] = src[r++]
                lo += 2 * width
            }
            val t = src
            src = dst
            dst = t
            width *= 2
        }
        return src
    }
}
