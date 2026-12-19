package com.droiddeck.addons.lua

import org.luaj.vm2.Globals
import org.luaj.vm2.LoadState
import org.luaj.vm2.LuaError
import org.luaj.vm2.LuaString
import org.luaj.vm2.LuaTable
import org.luaj.vm2.LuaValue
import org.luaj.vm2.Varargs
import org.luaj.vm2.compiler.LuaC
import org.luaj.vm2.lib.Bit32Lib
import org.luaj.vm2.lib.DebugLib
import org.luaj.vm2.lib.OneArgFunction
import org.luaj.vm2.lib.PackageLib
import org.luaj.vm2.lib.StringLib
import org.luaj.vm2.lib.TableLib
import org.luaj.vm2.lib.VarArgFunction
import org.luaj.vm2.lib.jse.JseBaseLib
import org.luaj.vm2.lib.jse.JseMathLib
import java.io.StringReader

/**
 * Thrown from the instruction hook when a call into Lua runs out of its budget. It is an [Error], so Lua's `pcall`,
 * which catches only exceptions, cannot swallow it.
 */
class BudgetExceeded(message: String) : Error(message)

/** What one entry into Lua may use: a number of VM instructions and a wall-clock time. */
class Budget(val instructions: Long, val millis: Long) {
    companion object {
        val LIFECYCLE = Budget(200_000_000, 10_000)
        val CALLBACK = Budget(50_000_000, 2_000)
    }
}

/** A failure of add-on code: a Lua error, an exhausted budget, a stack overflow or memory exhaustion. */
class AddonScriptException(message: String, val budget: Boolean = false, cause: Throwable? = null) : Exception(message, cause)

/**
 * One add-on's Lua state. Scripts see `base` (without `load`, `dofile`, `loadfile`, `collectgarbage` and `print`,
 * which logs instead), `table`, `string`, `math` and `bit32`, a `require` that compiles text modules from the
 * package's `scripts/` folder, and whatever the host adds. Not thread-safe: every call must come from the add-on's own
 * thread, inside [run].
 */
class LuaSandbox(private val source: (path: String) -> String?, private val log: (String) -> Unit) {
    val globals: Globals = Globals()

    private var active = false
    private var remaining = 0L
    private var deadline = 0L
    private var hooks = 0
    private val loaded = HashMap<String, LuaValue>()
    private val loading = HashSet<String>()

    init {
        synchronized(SharedStrings) {
            globals.load(JseBaseLib())
            globals.load(PackageLib())
            globals.load(Bit32Lib())
            globals.load(TableLib())
            globals.load(StringLib())
            globals.load(JseMathLib())
            globals.load(DebugLib())
            LuaString.s_metatable = SharedStrings.metatable
        }
        LoadState.install(globals)
        LuaC.install(globals)
        val sethook = globals.get("debug").get("sethook")
        for (name in REMOVED) globals.set(name, LuaValue.NIL)
        SharedStrings.capRep(globals.get("string").checktable())
        globals.set("print", object : VarArgFunction() {
            override fun invoke(args: Varargs): Varargs {
                log((1..args.narg()).joinToString("\t") { args.arg(it).tojstring() })
                return NONE
            }
        })
        globals.set("require", object : OneArgFunction() {
            override fun call(name: LuaValue): LuaValue = require(name.checkjstring())
        })
        val hook = object : VarArgFunction() {
            override fun invoke(args: Varargs): Varargs {
                onHook()
                return NONE
            }
        }
        sethook.invoke(LuaValue.varargsOf(arrayOf(globals.running, hook, LuaValue.EMPTYSTRING, LuaValue.valueOf(HOOK_EVERY))))
    }

    /** Runs [block], which calls into Lua, within [budget]; nested runs share the outer budget. */
    fun <T> run(budget: Budget, block: () -> T): T {
        if (active) return block()
        active = true
        remaining = budget.instructions
        deadline = System.nanoTime() + budget.millis * 1_000_000
        try {
            return block()
        } catch (e: BudgetExceeded) {
            throw AddonScriptException(e.message ?: "budget exceeded", budget = true, cause = e)
        } catch (e: LuaError) {
            throw AddonScriptException(e.message ?: "Lua error", cause = e)
        } catch (e: StackOverflowError) {
            throw AddonScriptException("stack overflow", cause = e)
        } catch (e: OutOfMemoryError) {
            throw AddonScriptException("out of memory", cause = e)
        } finally {
            active = false
        }
    }

    /** Compiles and runs the text file at [path] as the main chunk. */
    fun runFile(path: String, budget: Budget = Budget.LIFECYCLE) {
        run(budget) { compile(path)?.call() ?: throw AddonScriptException("$path is missing") }
    }

    /** The global [name] if it is a function. */
    fun function(name: String): LuaValue? = globals.get(name).takeIf { it.isfunction() }

    /** Calls [fn] with [args] within [budget]. */
    fun call(fn: LuaValue, args: List<Any?> = emptyList(), budget: Budget = Budget.CALLBACK): Any? = run(budget) {
        val result = fn.invoke(LuaValue.varargsOf(args.map { LuaValues.toLua(it) }.toTypedArray()))
        LuaValues.fromLua(result.arg1())
    }

    private fun compile(path: String): LuaValue? {
        val text = source(path) ?: return null
        return globals.load(StringReader(text), "@$path", globals)
    }

    private fun require(name: String): LuaValue {
        if (!MODULE.matches(name)) throw LuaError("invalid module name '$name'")
        loaded[name]?.let { return it }
        if (name in loading) throw LuaError("module '$name' requires itself")
        if (loaded.size >= MAX_MODULES) throw LuaError("too many modules")
        loading += name
        try {
            val path = "scripts/" + name.replace('.', '/') + ".lua"
            val chunk = compile(path) ?: throw LuaError("module '$name' not found at $path")
            val value = chunk.call(LuaValue.valueOf(name)).let { if (it.isnil()) LuaValue.TRUE else it }
            loaded[name] = value
            return value
        } finally {
            loading -= name
        }
    }

    private fun onHook() {
        if (!active) throw BudgetExceeded("Lua ran outside a host call")
        remaining -= HOOK_EVERY
        if (remaining <= 0) throw BudgetExceeded("the add-on ran too many instructions")
        if (System.nanoTime() > deadline) throw BudgetExceeded("the add-on ran for too long")
        if (++hooks and HEAP_CHECK_MASK == 0) {
            val rt = Runtime.getRuntime()
            if (rt.totalMemory() - rt.freeMemory() > rt.maxMemory() / 10 * 9) throw BudgetExceeded("the add-on used too much memory")
        }
    }

    companion object {
        const val HOOK_EVERY = 1000
        const val MAX_MODULES = 200

        // The JVM has no per-thread heap limit; past 90 % of the app's heap the running script is stopped instead.
        private const val HEAP_CHECK_MASK = 63
        private val MODULE = Regex("[a-z_][a-z0-9_]*(\\.[a-z_][a-z0-9_]*){0,7}")
        private val REMOVED = listOf("debug", "package", "load", "loadstring", "dofile", "loadfile", "collectgarbage", "module")
    }
}

/**
 * The metatable every Lua string uses. LuaJ keeps it in one static field for all states, so it must not belong to
 * any add-on: it is a read-only copy of a pristine string library that no script can reach or change.
 */
internal object SharedStrings {
    const val MAX_REP = 1 shl 20

    val metatable: LuaValue by lazy {
        val g = Globals()
        g.load(JseBaseLib())
        g.load(PackageLib())
        g.load(StringLib())
        val lib = g.get("string").checktable()
        capRep(lib)
        val meta = LuaTable()
        meta.set(LuaValue.INDEX, ReadOnlyTable(lib))
        meta.set(LuaValue.valueOf("__metatable"), LuaValue.valueOf("protected"))
        ReadOnlyTable(meta)
    }

    fun capRep(lib: LuaTable) {
        val rep = lib.get("rep")
        lib.set("rep", object : VarArgFunction() {
            override fun invoke(args: Varargs): Varargs {
                val s = args.checkstring(1)
                val n = args.checkint(2)
                val sep = args.optstring(3, LuaValue.EMPTYSTRING)
                if (n > 0 && (s.length() + sep.length()).toLong() * n > MAX_REP) throw LuaError("string.rep result would be larger than $MAX_REP bytes")
                return rep.invoke(args)
            }
        })
    }
}

/** A table whose contents cannot change once built; nested tables are copied read-only too. */
internal class ReadOnlyTable(source: LuaValue) : LuaTable() {
    init {
        var k: Varargs = source.next(LuaValue.NIL)
        while (!k.arg1().isnil()) {
            val v = k.arg(2)
            super.rawset(k.arg1(), if (v.istable() && v !is ReadOnlyTable) ReadOnlyTable(v) else v)
            k = source.next(k.arg1())
        }
    }

    override fun setmetatable(metatable: LuaValue?): LuaValue = throw LuaError("table is read-only")
    override fun set(key: Int, value: LuaValue?) = throw LuaError("table is read-only")
    override fun rawset(key: Int, value: LuaValue?) = throw LuaError("table is read-only")
    override fun rawset(key: LuaValue?, value: LuaValue?) = throw LuaError("table is read-only")
    override fun remove(pos: Int): LuaValue = throw LuaError("table is read-only")
}
