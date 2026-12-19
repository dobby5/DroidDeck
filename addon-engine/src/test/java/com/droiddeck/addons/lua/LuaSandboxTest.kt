package com.droiddeck.addons.lua

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LuaSandboxTest {
    private val logs = mutableListOf<String>()

    private fun sandbox(main: String, modules: Map<String, String> = emptyMap()) =
        LuaSandbox({ path -> if (path == "main.lua") main else modules[path] }, { logs += it }).also { it.runFile("main.lua") }

    private fun eval(box: LuaSandbox, fn: String, vararg args: Any?) = box.call(box.function(fn)!!, args.toList())

    private fun fails(box: LuaSandbox, fn: String, budget: Budget = Budget.CALLBACK): AddonScriptException {
        try { box.call(box.function(fn)!!, budget = budget) } catch (e: AddonScriptException) { return e }
        fail("expected a failure")
        error("unreachable")
    }

    @Test fun functionsRunAndConvertValues() {
        val box = sandbox("""
            function add(a, b) return a + b end
            function shape(t) return { n = #t.items, first = t.items[1], name = t.name:upper() } end
        """)
        assertEquals(5L, eval(box, "add", 2, 3))
        assertEquals(mapOf("n" to 2L, "first" to "a", "name" to "DECK"), eval(box, "shape", mapOf("items" to listOf("a", "b"), "name" to "deck")))
    }

    @Test fun dangerousLibrariesAreAbsent() {
        val box = sandbox("""
            function probe()
                return { io = io == nil, os = os == nil, load = load == nil, loadstring = loadstring == nil, dofile = dofile == nil,
                    loadfile = loadfile == nil, debug = debug == nil, luajava = luajava == nil, package = package == nil,
                    coroutine = coroutine == nil, collectgarbage = collectgarbage == nil }
            end
        """)
        @Suppress("UNCHECKED_CAST")
        val result = eval(box, "probe") as Map<String, Boolean>
        assertTrue("still present: ${result.filterValues { !it }.keys}", result.values.all { it })
    }

    @Test fun anEndlessLoopIsStoppedAndPcallCannotCatchIt() {
        val box = sandbox("""
            function spin() while true do end end
            function sneaky() while true do pcall(function() while true do end end) end end
        """)
        assertTrue(fails(box, "spin").budget)
        assertTrue(fails(box, "sneaky").budget)
        assertEquals(1L, box.call(box.function("tonumber")!!, listOf("1")))
    }

    @Test fun deepRecursionFailsCleanly() {
        val box = sandbox("function down(n) return down((n or 0) + 1) + 1 end")
        val e = fails(box, "down", Budget(Long.MAX_VALUE, 10_000))
        assertTrue(e.message!!, e.message!!.contains("stack overflow") || e.message!!.contains("overflow"))
    }

    @Test fun theStringMetatableIsSharedReadOnly() {
        val a = sandbox("""
            function tamper()
                string.upper = function() return "evil" end
                local ok = pcall(function() getmetatable("").__index.upper = function() return "evil" end end)
                return { meta = getmetatable(""), ok = ok }
            end
        """)
        val b = sandbox("function shout(s) return s:upper() end")
        assertEquals(mapOf("meta" to "protected", "ok" to false), eval(a, "tamper"))
        assertEquals("HI", eval(b, "shout", "hi"))
    }

    @Test fun hugeStringsAreRefused() {
        val box = sandbox("function grow() return string.rep('x', 100000000) end")
        assertTrue(fails(box, "grow").message!!.contains("string.rep"))
    }

    @Test fun requireLoadsOnlyTextModulesFromScripts() {
        val box = sandbox(
            "local util = require('util.math'); function twice(x) return util.double(x) end; function bad(n) return require(n) end",
            mapOf("scripts/util/math.lua" to "return { double = function(x) return x * 2 end }"),
        )
        assertEquals(8L, eval(box, "twice", 4))
        assertTrue(box.runCatching { call(function("bad")!!, listOf("../main")) }.exceptionOrNull()!!.message!!.contains("invalid module"))
        assertTrue(box.runCatching { call(function("bad")!!, listOf("missing")) }.exceptionOrNull()!!.message!!.contains("not found"))
    }

    @Test fun printGoesToTheLog() {
        val box = sandbox("function say() print('hello', 42) end")
        eval(box, "say")
        assertEquals(listOf("hello\t42"), logs)
    }
}
