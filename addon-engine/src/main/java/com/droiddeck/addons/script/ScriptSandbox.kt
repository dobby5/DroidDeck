package com.droiddeck.addons.script

import com.droiddeck.addons.format.Json
import com.droiddeck.addons.runtime.AddonLog
import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.Function
import org.mozilla.javascript.NativeArray
import org.mozilla.javascript.RhinoException
import org.mozilla.javascript.ScriptRuntime
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined

/** Thrown from the instruction observer when a call into script runs out of its budget. Scripts cannot catch an [Error]. */
class BudgetExceeded(message: String) : Error(message)

/** The calling thread's CPU time in nanoseconds: Android's on a device, the JVM's in tests, and elapsed time where neither is measured. */
internal object ThreadClock {
    private val read: () -> Long = android() ?: jvm() ?: System::nanoTime

    fun now(): Long = read()

    private fun android(): (() -> Long)? =
        runCatching { android.os.Debug.threadCpuTimeNanos() }.getOrNull()?.takeIf { it > 0 }?.let { { android.os.Debug.threadCpuTimeNanos() } }

    // java.lang.management is not part of Android, so the JVM's clock is reached by name.
    private fun jvm(): (() -> Long)? = runCatching {
        val bean = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
        val type = Class.forName("java.lang.management.ThreadMXBean")
        if (type.getMethod("isCurrentThreadCpuTimeSupported").invoke(bean) != true) return null
        val time = type.getMethod("getCurrentThreadCpuTime")
        val clock = { time.invoke(bean) as Long }
        clock.takeIf { it() > 0 }
    }.getOrNull()
}

/**
 * The regular expressions a script builds with `new RegExp`, checked against what Rhino runs. Kotlin's standard library
 * builds its patterns, even those of `String.replace`, with the `u` flag, which Rhino rejects. For a pattern that means
 * the same without it, the flag is dropped; a pattern that needs it, or uses lookbehind or named groups, fails with a
 * SyntaxError that names the missing feature.
 */
internal object Patterns {
    fun adapt(args: Array<Any?>): Array<Any?> {
        val raw = args.getOrNull(0)
        val pattern = when {
            raw == null || raw === Undefined.instance -> return args
            raw is Scriptable && raw.className == "RegExp" -> Context.toString(ScriptableObject.getProperty(raw, "source"))
            else -> Context.toString(raw)
        }
        val flags = args.getOrNull(1)?.takeUnless { it === Undefined.instance }?.let { ScriptRuntime.toString(it) } ?: ""
        problem(pattern, 'u' in flags)?.let { throw ScriptRuntime.constructError("SyntaxError", "/$pattern/: DroidDeck's script engine has no $it") }
        if ('u' !in flags) return args
        return args.copyOf().also { it[1] = flags.replace("u", "") }
    }

    /** What [pattern] needs that Rhino lacks, or null. With [unicode], also what reads differently without the `u` flag. */
    fun problem(pattern: String, unicode: Boolean): String? {
        var i = 0
        var inClass = false
        while (i < pattern.length) {
            val c = pattern[i]
            if (c == '\\' && i + 1 < pattern.length) {
                val next = pattern[i + 1]
                val braced = pattern.getOrNull(i + 2) == '{'
                if (unicode && braced && (next == 'p' || next == 'P')) return "Unicode property escapes (\\p{…})"
                if (unicode && braced && next == 'u') return "code point escapes (\\u{…})"
                if (next == 'k' && pattern.getOrNull(i + 2) == '<') return "named groups"
                i += 2
                continue
            }
            if (inClass) {
                if (c == ']') inClass = false
                if (unicode && c.isHighSurrogate()) return "characters outside the Basic Multilingual Plane, such as emoji, in a character class"
            } else {
                if (c == '[') inClass = true
                if (pattern.startsWith("(?<=", i) || pattern.startsWith("(?<!", i)) return "lookbehind"
                if (pattern.startsWith("(?<", i)) return "named groups"
                if (unicode && c.isHighSurrogate() && pattern.getOrNull(i + 2)?.let { it in "*+?{" } == true) {
                    return "quantifiers on characters outside the Basic Multilingual Plane, such as emoji"
                }
            }
            i++
        }
        return null
    }
}

/**
 * What one entry into script may use: a number of interpreter instructions and a time on the add-on's thread. The time
 * is CPU time where the platform measures it, so a process Android throttles in the background is not stopped for waiting.
 */
class Budget(val instructions: Long, val millis: Long) {
    companion object {
        val LIFECYCLE = Budget(200_000_000, 10_000)
        val CALLBACK = Budget(50_000_000, 2_000)
    }
}

/** A failure of add-on code: an uncaught exception, an exhausted budget, a stack overflow or memory exhaustion. */
class AddonScriptException(message: String, val budget: Boolean = false, cause: Throwable? = null) : Exception(message, cause)

/** Thrown by host functions; the script receives it as an `Error` it can catch. */
class ScriptError(message: String) : RuntimeException(message)

/**
 * One add-on's JavaScript scope on Rhino's interpreter. Scripts get the safe standard objects of ES2015 as Rhino
 * implements them, `console`, `crypto.getRandomValues`, a `require` that loads CommonJS modules from the package's
 * `scripts/` folder, and what the host defines. There is no Java access, no `eval` and no `Function` constructor.
 *
 * Not thread-safe: every call must come from the add-on's own thread. Script runs only inside [run], which also runs
 * the Promise jobs the entry queued and reports rejections nothing handled.
 */
class ScriptSandbox(private val source: (path: String) -> String?, private val log: (AddonLog.Level, String) -> Unit) {
    private val cx = SandboxContext(this)
    val scope: ScriptableObject
    private val promiseConstructor: Function
    private val promiseResolve: Function
    private val promiseThen: Function

    private var active = false
    private var remaining = 0L
    private var deadline = 0L
    private val modules = HashMap<String, Scriptable>()
    private val maps = HashMap<String, SourceMap?>()
    private var main: Scriptable? = null

    init {
        enter()
        try {
            cx.optimizationLevel = -1
            cx.languageVersion = Context.VERSION_ES6
            cx.instructionObserverThreshold = OBSERVE_EVERY
            cx.maximumInterpreterStackDepth = MAX_STACK_DEPTH
            cx.setClassShutter { false }
            cx.setTrackUnhandledPromiseRejections(true)
            scope = cx.initSafeStandardObjects(null, false)
            harden(scope)
            StableSort.install(scope)
            Intrinsics.install(scope, cx)
            WebCrypto.install(scope, cx)
            promiseConstructor = ScriptableObject.getProperty(scope, "Promise") as Function
            promiseResolve = ScriptableObject.getProperty(promiseConstructor, "resolve") as Function
            promiseThen = ScriptableObject.getProperty(ScriptableObject.getProperty(promiseConstructor, "prototype") as Scriptable, "then") as Function
            define("console", obj(
                "log" to function("console.log") { a -> print(AddonLog.Level.INFO, a) },
                "info" to function("console.info") { a -> print(AddonLog.Level.INFO, a) },
                "debug" to function("console.debug") { a -> print(AddonLog.Level.DEBUG, a) },
                "warn" to function("console.warn") { a -> print(AddonLog.Level.WARN, a) },
                "error" to function("console.error") { a -> print(AddonLog.Level.ERROR, a) },
            ))
        } finally {
            Context.exit()
        }
    }

    /** Runs [block], which calls into script, within [budget]; nested runs share the outer budget. */
    fun <T> run(budget: Budget, block: () -> T): T {
        if (active) return block()
        enter()
        active = true
        remaining = budget.instructions
        deadline = ThreadClock.now() + budget.millis * 1_000_000
        try {
            val result = block()
            cx.processMicrotasks()
            var unhandled: String? = null
            cx.unhandledPromiseTracker.process { reason -> if (unhandled == null) unhandled = describe(reason) }
            unhandled?.let { throw AddonScriptException("a Promise was rejected and nothing handled it: $it") }
            return result
        } catch (e: BudgetExceeded) {
            throw AddonScriptException(e.message ?: "budget exceeded", budget = true, cause = e)
        } catch (e: RhinoException) {
            throw AddonScriptException(failure(e), cause = e)
        } catch (e: StackOverflowError) {
            throw AddonScriptException("stack overflow", cause = e)
        } catch (e: OutOfMemoryError) {
            throw AddonScriptException("out of memory", cause = e)
        } finally {
            active = false
            Context.exit()
        }
    }

    /** Loads the entry module at [path]; its exports are the functions the host calls. */
    fun loadMain(path: String, budget: Budget = Budget.LIFECYCLE) {
        run(budget) { main = require(null, path) }
    }

    /** The entry module's export [name] if it is a function. Call inside [run]. */
    fun export(name: String): Function? = main?.let { ScriptableObject.getProperty(it, name) as? Function }

    /** Calls [fn] with [args] converted to script values. Call inside [run]. */
    fun invoke(fn: Function, args: List<Any?>): Any? = fn.call(cx, scope, scope, args.map(::toJs).toTypedArray())

    /**
     * Hands [value] to [done] once it is settled: at once, or for a Promise or another thenable when it fulfills or
     * rejects, from the add-on's thread. With [convert] the value arrives as plain data, else as null. Call inside [run].
     */
    fun whenSettled(value: Any?, convert: Boolean = true, done: (Result<Any?>) -> Unit) {
        val plain = { v: Any? -> if (convert) runCatching { fromJs(v) } else Result.success(null) }
        if (value !is Scriptable || ScriptableObject.getProperty(value, "then") !is Function) {
            done(plain(value))
            return
        }
        val promise = promiseResolve.call(cx, scope, promiseConstructor, arrayOf(value))
        promiseThen.call(cx, scope, promise as Scriptable, arrayOf(
            function("fulfilled") { a -> done(plain(a.getOrNull(0))) },
            function("rejected") { a -> done(Result.failure(AddonScriptException(describe(a.getOrNull(0))))) },
        ))
    }

    /** A Promise for the script and the means to settle it later. Create and settle inside [run]. */
    fun deferred(): Deferred {
        var resolve: Function? = null
        var reject: Function? = null
        val promise = promiseConstructor.construct(cx, scope, arrayOf(function("executor") { a ->
            resolve = a[0] as Function
            reject = a[1] as Function
        }))
        return Deferred(promise, resolve!!, reject!!)
    }

    inner class Deferred internal constructor(val promise: Scriptable, private val resolve: Function, private val reject: Function) {
        fun settle(result: Result<Any?>) {
            result.fold(
                { resolve.call(cx, scope, scope, arrayOf(toJs(it))) },
                { reject.call(cx, scope, scope, arrayOf(error(it.message ?: it.javaClass.simpleName))) },
            )
        }
    }

    /** A script function backed by [body], which gets the raw arguments; [ScriptError]s reach the script as `Error`s. */
    fun function(name: String, body: (Array<Any?>) -> Any?): BaseFunction = HostFunction(scope, name, body)

    /** A plain object with [members]; values convert with [toJs] unless they are script values already. */
    fun obj(vararg members: Pair<String, Any?>): Scriptable {
        val o = cx.newObject(scope)
        for ((k, v) in members) o.put(k, o, if (v is Scriptable) v else toJs(v))
        return o
    }

    fun define(name: String, value: Any?) = ScriptableObject.defineProperty(scope, name, value, ScriptableObject.DONTENUM)

    /** A script `Error` with [message]. */
    fun error(message: String): Scriptable = cx.newObject(scope, "Error", arrayOf(message))

    // Values

    fun toJs(value: Any?): Any? = toJs(value, 0)

    private fun toJs(value: Any?, depth: Int): Any? {
        if (depth > Json.MAX_DEPTH) throw ScriptError("value nested deeper than ${Json.MAX_DEPTH} levels")
        return when {
            value == null -> null
            value === Unit -> Undefined.instance
            Undefined.isUndefined(value) || value is Scriptable || value is Boolean || value is String || value is Int -> value
            else -> plain(value, depth)
        }
    }

    private fun plain(value: Any, depth: Int): Any? {
        return when (value) {
            is Long -> if (value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else value.toDouble()
            is Number -> value.toDouble()
            is CharSequence -> value.toString()
            is List<*> -> cx.newArray(scope, value.map { toJs(it, depth + 1) }.toTypedArray())
            is Map<*, *> -> cx.newObject(scope).also { o ->
                for ((k, v) in value) {
                    val key = k.toString()
                    val converted = toJs(v, depth + 1)
                    val index = key.toIntOrNull()?.takeIf { it >= 0 && it.toString() == key }
                    if (index != null) o.put(index, o, converted) else o.put(key, o, converted)
                }
            }
            else -> throw ScriptError("cannot pass ${value.javaClass.simpleName} to a script")
        }
    }

    /** A plain JSON value ([Json]) of [value], with the rules of `JSON.stringify` for functions and `undefined`. */
    fun fromJs(value: Any?): Any? = Converter().convert(value, 0)

    private inner class Converter {
        var elements = 0

        fun convert(v: Any?, depth: Int): Any? {
            if (depth > Json.MAX_DEPTH) throw ScriptError("value nested deeper than ${Json.MAX_DEPTH} levels")
            if (++elements > MAX_ELEMENTS) throw ScriptError("value has more than $MAX_ELEMENTS elements")
            return when {
                v == null || Undefined.isUndefined(v) -> null
                v is Boolean -> v
                v is Number -> number(v.toDouble())
                v is CharSequence -> v.toString()
                v is NativeArray -> {
                    val n = v.length
                    if (n > MAX_ELEMENTS) throw ScriptError("value has more than $MAX_ELEMENTS elements")
                    List(n.toInt()) { i -> v.get(i, v).let { e -> if (e === Scriptable.NOT_FOUND || e is Function) null else convert(e, depth + 1) } }
                }
                v is Function -> throw ScriptError("cannot pass a function as data")
                v is Scriptable -> when (v.className) {
                    "String" -> Context.toString(v)
                    "Number" -> number(Context.toNumber(v))
                    "Boolean" -> Context.toBoolean(v)
                    "Date" -> ScriptableObject.callMethod(cx, v, "toISOString", emptyArray()).toString()
                    "Symbol" -> throw ScriptError("cannot pass a Symbol as data")
                    else -> {
                        val out = LinkedHashMap<String, Any?>()
                        for (id in v.ids) {
                            val member = if (id is Int) v.get(id, v) else v.get(id.toString(), v)
                            if (member === Scriptable.NOT_FOUND || member is Function || Undefined.isUndefined(member)) continue
                            out[id.toString()] = convert(member, depth + 1)
                        }
                        out
                    }
                }
                else -> throw ScriptError("cannot pass ${v.javaClass.simpleName} as data")
            }
        }

        private fun number(d: Double): Any {
            if (d.isNaN() || d.isInfinite()) throw ScriptError("numbers must be finite")
            return if (d == Math.rint(d) && Math.abs(d) < 9.0e15) d.toLong() else d
        }
    }

    /** Text for the log: strings as they are, errors as `name: message`, other values as JSON. */
    fun describe(value: Any?): String = when {
        value == null -> "null"
        Undefined.isUndefined(value) -> "undefined"
        value is CharSequence -> value.toString()
        value is Scriptable && value.className == "Error" -> {
            val name = ScriptableObject.getProperty(value, "name").takeIf { it is CharSequence } ?: "Error"
            val message = ScriptableObject.getProperty(value, "message").takeIf { it is CharSequence } ?: ""
            "$name: $message"
        }
        value is Function -> "[function]"
        else -> runCatching { Json.encode(fromJs(value)) }.getOrElse { Context.toString(value) }
    }

    private fun print(level: AddonLog.Level, args: Array<Any?>) = log(level, args.joinToString(" ") { describe(it) })

    // Modules

    private fun require(from: String?, name: Any?): Scriptable {
        val spec = (name as? CharSequence)?.toString() ?: throw ScriptError("require takes a module path")
        val path = if (from == null) spec else {
            if (!spec.startsWith("./") && !spec.startsWith("../")) {
                throw ScriptError("cannot load '$spec': an add-on loads only its own modules, by a path that starts with ./ or ../")
            }
            val resolved = resolve(from.substringBeforeLast('/'), spec) ?: throw ScriptError("'$spec' is outside $SCRIPTS")
            if (resolved.endsWith(".js")) resolved else listOf("$resolved.js", "$resolved/index.js").firstOrNull { it in modules || source(it) != null } ?: "$resolved.js"
        }
        modules[path]?.let { return ScriptableObject.getProperty(it, "exports") as Scriptable }
        if (!path.startsWith(SCRIPTS) || !path.endsWith(".js")) throw ScriptError("$path is not a module in $SCRIPTS")
        if (modules.size >= MAX_MODULES) throw ScriptError("more than $MAX_MODULES modules")
        val text = source(path) ?: throw ScriptError("module '$spec' not found at $path")
        val module = cx.newObject(scope)
        module.put("exports", module, cx.newObject(scope))
        module.put("id", module, path)
        modules[path] = module
        try {
            val wrapper = cx.compileFunction(scope, "function (exports, require, module, __filename, __dirname) {$text\n}", path, 1, null)
            val req = function("require") { a -> require(path, a.getOrNull(0)) }
            wrapper.call(cx, scope, scope, arrayOf(module.get("exports", module), req, module, path, path.substringBeforeLast('/')))
        } catch (e: Throwable) {
            modules.remove(path)
            throw e
        }
        return module.get("exports", module) as? Scriptable ?: throw ScriptError("$path set module.exports to something that is not an object")
    }

    private fun resolve(dir: String, spec: String): String? {
        val parts = ArrayList<String>()
        for (segment in "$dir/$spec".split('/')) {
            when (segment) {
                "", "." -> {}
                ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.size - 1)
                else -> parts += segment
            }
        }
        return parts.joinToString("/").takeIf { it.startsWith(SCRIPTS) }
    }

    // Failures

    private fun failure(e: RhinoException): String {
        val details = e.details() ?: e.message ?: e.javaClass.simpleName
        val frames = e.scriptStack.take(MAX_FRAMES).map { f ->
            val at = original(f.fileName, f.lineNumber)
            if (f.functionName != null) "$at (${f.functionName})" else at
        }
        val where = frames.ifEmpty { listOfNotNull(e.sourceName()?.let { original(it, e.lineNumber()) }) }
        return if (where.isEmpty()) details else "$details at ${where.joinToString(" < ")}"
    }

    /** `file:line` of the Kotlin source a compiled line came from, when the package has its source map. */
    fun original(file: String, line: Int): String {
        val map = maps.getOrPut(file) { runCatching { source("$file.map")?.let { SourceMap.parse(file, it) } }.getOrNull() }
        return map?.original(line)?.let { (src, l) -> "$src:$l" } ?: "$file:$line"
    }

    // Budgets

    /** The JVM has no per-thread heap limit, so past 90 % of the app's heap the running script is stopped instead. */
    internal fun observe(count: Int) {
        if (!active) throw BudgetExceeded("script ran outside a host call")
        remaining -= count
        if (remaining <= 0) throw BudgetExceeded("the add-on ran too many instructions")
        if (ThreadClock.now() > deadline) throw BudgetExceeded("the add-on ran for too long")
        val rt = Runtime.getRuntime()
        if (rt.totalMemory() - rt.freeMemory() > rt.maxMemory() / 10 * 9) throw BudgetExceeded("the add-on used too much memory")
    }

    private fun enter() {
        val current = Context.getCurrentContext()
        check(current == null || current === cx) { "another script context is active on this thread" }
        SandboxFactory.enterContext(cx)
    }

    private fun harden(s: ScriptableObject) {
        for (name in REMOVED) s.delete(name)
        val functionPrototype = ScriptableObject.getFunctionPrototype(s)
        val refuse = object : BaseFunction(s, functionPrototype) {
            override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable?, args: Array<Any?>): Any =
                throw ScriptRuntime.constructError("EvalError", "add-ons cannot compile code at run time")

            override fun construct(cx: Context, scope: Scriptable, args: Array<Any?>): Scriptable = call(cx, scope, null, args) as Scriptable

            override fun getFunctionName() = "Function"
        }
        refuse.setImmunePrototypeProperty(functionPrototype)
        ScriptableObject.defineProperty(functionPrototype, "constructor", refuse, ScriptableObject.DONTENUM)
        ScriptableObject.defineProperty(s, "Function", refuse, ScriptableObject.DONTENUM)
        val strings = ScriptableObject.getClassPrototype(s, "String")
        for (name in listOf("repeat", "padStart", "padEnd")) {
            val original = ScriptableObject.getProperty(strings, name) as? Function ?: continue
            ScriptableObject.defineProperty(strings, name, object : BaseFunction(s, functionPrototype) {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable?, args: Array<Any?>): Any? {
                    val n = Context.toNumber(args.getOrNull(0) ?: Undefined.instance)
                    val length = if (name == "repeat") Context.toString(thisObj).length * n else n
                    if (length > MAX_STRING) throw ScriptRuntime.constructError("RangeError", "String.prototype.$name would build more than $MAX_STRING characters")
                    return original.call(cx, scope, thisObj, args)
                }

                override fun getFunctionName() = name
            }, ScriptableObject.DONTENUM)
        }
        val regExp = ScriptableObject.getProperty(s, "RegExp") as Function
        val compatible = object : BaseFunction(s, functionPrototype) {
            override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable?, args: Array<Any?>): Any? = regExp.call(cx, scope, thisObj, Patterns.adapt(args))

            override fun construct(cx: Context, scope: Scriptable, args: Array<Any?>): Scriptable = regExp.construct(cx, scope, Patterns.adapt(args))

            override fun getFunctionName() = "RegExp"
        }
        compatible.setImmunePrototypeProperty(ScriptableObject.getProperty(regExp, "prototype"))
        ScriptableObject.defineProperty(s, "RegExp", compatible, ScriptableObject.DONTENUM)
    }

    companion object {
        const val SCRIPTS = "scripts/"
        const val MAX_MODULES = 200
        const val MAX_ELEMENTS = 100_000
        const val MAX_STRING = 1 shl 20
        const val MAX_STACK_DEPTH = 2_000
        private const val MAX_FRAMES = 4
        private const val OBSERVE_EVERY = 5_000
        private val REMOVED = listOf(
            "eval", "uneval", "Script", "Packages", "java", "javax", "org", "com", "edu", "net", "getClass", "JavaAdapter",
            "JavaImporter", "Continuation", "XML", "XMLList", "Namespace", "QName", "load", "print", "Iterator", "StopIteration",
        )
    }
}

private class HostFunction(scope: Scriptable, private val name: String, private val body: (Array<Any?>) -> Any?) :
    BaseFunction(scope, ScriptableObject.getFunctionPrototype(scope)) {
    override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable?, args: Array<Any?>): Any? = try {
        when (val r = body(args)) {
            Unit -> Undefined.instance
            else -> r
        }
    } catch (e: RhinoException) {
        throw e
    } catch (e: ScriptError) {
        throw ScriptRuntime.constructError("Error", e.message)
    } catch (e: Exception) {
        throw ScriptRuntime.constructError("Error", "$name: ${e.message ?: e.javaClass.simpleName}")
    }

    override fun construct(cx: Context, scope: Scriptable, args: Array<Any?>): Scriptable = throw ScriptRuntime.typeError("$name is not a constructor")

    override fun getFunctionName() = name
}

private object SandboxFactory : ContextFactory() {
    override fun hasFeature(cx: Context, featureIndex: Int): Boolean = when (featureIndex) {
        Context.FEATURE_E4X, Context.FEATURE_ENHANCED_JAVA_ACCESS, Context.FEATURE_DYNAMIC_SCOPE -> false
        Context.FEATURE_LOCATION_INFORMATION_IN_ERROR -> true
        else -> super.hasFeature(cx, featureIndex)
    }

    override fun observeInstructionCount(cx: Context, instructionCount: Int) {
        (cx as? SandboxContext)?.sandbox?.observe(instructionCount)
    }
}

private class SandboxContext(val sandbox: ScriptSandbox) : Context(SandboxFactory)
