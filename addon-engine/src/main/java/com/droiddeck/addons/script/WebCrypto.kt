package com.droiddeck.addons.script

import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Context
import org.mozilla.javascript.ScriptRuntime
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.typedarrays.NativeFloat32Array
import org.mozilla.javascript.typedarrays.NativeFloat64Array
import org.mozilla.javascript.typedarrays.NativeTypedArrayView
import java.security.SecureRandom

/** `crypto.getRandomValues` of the Web Crypto API, for passwords and keys an add-on makes. */
internal object WebCrypto {
    /** The Web Crypto API refuses more bytes in one call. */
    const val MAX_BYTES = 65_536

    private val random = SecureRandom()

    fun install(global: ScriptableObject, cx: Context) {
        val crypto = cx.newObject(global) as ScriptableObject
        crypto.defineProperty("getRandomValues", object : BaseFunction(global, ScriptableObject.getFunctionPrototype(global)) {
            override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable?, args: Array<Any?>): Any = fill(args.getOrNull(0))

            override fun getFunctionName() = "getRandomValues"

            override fun getLength() = 1
        }, CONSTANT)
        crypto.preventExtensions()
        ScriptableObject.defineProperty(global, "crypto", crypto, CONSTANT)
    }

    private fun fill(target: Any?): Any {
        val view = target as? NativeTypedArrayView<*>
        if (view == null || view is NativeFloat32Array || view is NativeFloat64Array) {
            throw ScriptRuntime.typeError("crypto.getRandomValues takes an integer typed array")
        }
        if (view.byteLength > MAX_BYTES) throw ScriptRuntime.rangeError("crypto.getRandomValues fills at most $MAX_BYTES bytes")
        val bytes = ByteArray(view.byteLength).also(random::nextBytes)
        val buffer = view.buffer.buffer
        System.arraycopy(bytes, 0, buffer, view.byteOffset, bytes.size)
        return view
    }

    private const val CONSTANT = ScriptableObject.READONLY or ScriptableObject.DONTENUM or ScriptableObject.PERMANENT
}
