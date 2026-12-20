package com.droiddeck.addons.script

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScriptSandboxTest {
    private val logs = mutableListOf<String>()

    private fun sandbox(main: String, modules: Map<String, String> = emptyMap()) =
        ScriptSandbox({ path -> if (path == "scripts/main.js") main else modules[path] }, { _, line -> logs += line }).also { it.loadMain("scripts/main.js") }

    private fun ScriptSandbox.eval(fn: String, vararg args: Any?, budget: Budget = Budget.CALLBACK): Any? {
        var out: Result<Any?>? = null
        run(budget) { whenSettled(invoke(checkNotNull(export(fn)) { "no export $fn" }, args.toList())) { out = it } }
        return checkNotNull(out) { "$fn did not settle" }.getOrThrow()
    }

    private fun ScriptSandbox.fails(fn: String, budget: Budget = Budget.CALLBACK): AddonScriptException {
        try { eval(fn, budget = budget) } catch (e: AddonScriptException) { return e }
        throw AssertionError("$fn did not fail")
    }

    @Test fun exportsRunAndConvertValues() {
        val box = sandbox("""
            exports.add = function (a, b) { return a + b; };
            exports.shape = function (t) { return { n: t.items.length, first: t.items[0], name: t.name.toUpperCase(), none: undefined, f: function () {} }; };
            exports.list = function () { return [1, 2.5, "x", null, [], {}, new Date(0)]; };
        """)
        assertEquals(5L, box.eval("add", 2, 3))
        assertEquals(mapOf("n" to 2L, "first" to "a", "name" to "DECK"), box.eval("shape", mapOf("items" to listOf("a", "b"), "name" to "deck")))
        assertEquals(listOf(1L, 2.5, "x", null, emptyList<Any?>(), emptyMap<String, Any?>(), "1970-01-01T00:00:00.000Z"), box.eval("list"))
    }

    @Test fun noJavaNoEvalAndNoFunctionConstructor() {
        val box = sandbox("""
            exports.probe = function () {
                var out = {};
                ["Packages", "java", "javax", "getClass", "JavaAdapter", "JavaImporter", "eval", "Script", "XML", "load", "print"].forEach(function (n) {
                    out[n] = typeof this[n] === "undefined";
                }, this);
                function refused(f) { try { f(); return false; } catch (e) { return true; } }
                out.Function = refused(function () { return Function("return 1")(); });
                out.newFunction = refused(function () { return new Function("return 1")(); });
                out.constructor = refused(function () { return (function () {}).constructor("return 1")(); });
                out.generator = refused(function () { return (function* () {}).constructor("return 1")(); });
                out.instanceOf = (function () {}) instanceof Function;
                function bare(f) { try { f(); return false; } catch (e) { return typeof e.rhinoException === "undefined" && typeof e.javaException === "undefined"; } }
                out.typeError = bare(function () { return null.x; });
                out.internalError = bare(function down() { return down() + 1; });
                return out;
            };
        """)
        @Suppress("UNCHECKED_CAST")
        val result = box.eval("probe") as Map<String, Boolean>
        assertTrue("still reachable: ${result.filterValues { !it }.keys}", result.values.all { it })
    }

    @Test fun anEndlessLoopIsStoppedAndTryCannotCatchIt() {
        val box = sandbox("""
            exports.spin = function () { for (;;) {} };
            exports.sneaky = function () { for (;;) { try { for (;;) {} } catch (e) {} finally { continue; } } };
            exports.fine = function () { return 1; };
        """)
        assertTrue(box.fails("spin").budget)
        assertTrue(box.fails("sneaky").budget)
        assertTrue(box.fails("spin", Budget(Long.MAX_VALUE, 200)).budget)
        assertEquals(1L, box.eval("fine"))
    }

    @Test fun theEngineHasWhatTheGuideLists() {
        val box = sandbox("""
            exports.probe = function () {
                function message(f) { try { f(); return "ran"; } catch (e) { return e.name + ": " + e.message; } }
                var sticky = new RegExp("b", "y");
                sticky.lastIndex = 1;
                return {
                    proxy: typeof Proxy, reflect: typeof Reflect, matchAll: typeof "".matchAll, any: typeof Promise.any,
                    weakRef: typeof WeakRef, findLast: typeof [].findLast, intl: typeof Intl,
                    sticky: sticky.test("ab") && !new RegExp("b", "y").test("ab"),
                    unicode: "a1b22".replace(new RegExp("[0-9]+", "gu"), "#") + "|" + new RegExp("é", "giu").test("É") + "|" + /x/g.flags,
                    emoji: "a😀b".replace(new RegExp("😀", "gu"), "-"),
                    instance: new RegExp("a", "u") instanceof RegExp && /a/ instanceof RegExp,
                    property: message(function () { return new RegExp("\\p{L}", "u"); }),
                    point: message(function () { return new RegExp("\\u{1F600}", "u"); }),
                    range: message(function () { return new RegExp("[😀-😎]", "u"); }),
                    behind: message(function () { return new RegExp("(?<=a)b"); }),
                    named: message(function () { return RegExp("(?<year>[0-9]+)"); }),
                    escaped: message(function () { return new RegExp("\\(?<=a\\)[(?<]", "u"); })
                };
            };
        """)
        assertEquals(mapOf(
            "proxy" to "undefined", "reflect" to "undefined", "matchAll" to "undefined", "any" to "undefined", "weakRef" to "undefined",
            "findLast" to "undefined", "intl" to "undefined", "sticky" to true, "unicode" to "a#b#|true|g", "emoji" to "a-b", "instance" to true,
            "property" to "SyntaxError: /\\p{L}/: DroidDeck's script engine has no Unicode property escapes (\\p{…})",
            "point" to "SyntaxError: /\\u{1F600}/: DroidDeck's script engine has no code point escapes (\\u{…})",
            "range" to "SyntaxError: /[😀-😎]/: DroidDeck's script engine has no characters outside the Basic Multilingual Plane, such as emoji, in a character class",
            "behind" to "SyntaxError: /(?<=a)b/: DroidDeck's script engine has no lookbehind",
            "named" to "SyntaxError: /(?<year>[0-9]+)/: DroidDeck's script engine has no named groups",
            "escaped" to "ran",
        ), box.eval("probe"))
    }

    @Test fun cryptoFillsIntegerArraysOnly() {
        val box = sandbox("""
            exports.fill = function () {
                function message(f) { try { f(); return "ran"; } catch (e) { return e.name + ": " + e.message; } }
                var a = new Uint8Array(64), b = new Uint8Array(64);
                var same = crypto.getRandomValues(a) === a;
                crypto.getRandomValues(b);
                var differ = false;
                for (var i = 0; i < a.length; i++) if (a[i] !== b[i]) differ = true;
                var part = new Uint8Array(new ArrayBuffer(8), 4, 2);
                crypto.getRandomValues(part);
                return {
                    same: same, differ: differ, words: crypto.getRandomValues(new Uint32Array(4)).length,
                    float: message(function () { crypto.getRandomValues(new Float64Array(2)); }),
                    plain: message(function () { crypto.getRandomValues([1, 2]); }),
                    large: message(function () { crypto.getRandomValues(new Uint8Array(65537)); }),
                    fixed: message(function () { crypto.getRandomValues = null; return crypto.getRandomValues(a); })
                };
            };
        """)
        assertEquals(mapOf(
            "same" to true, "differ" to true, "words" to 4L,
            "float" to "TypeError: crypto.getRandomValues takes an integer typed array",
            "plain" to "TypeError: crypto.getRandomValues takes an integer typed array",
            "large" to "RangeError: crypto.getRandomValues fills at most 65536 bytes",
            "fixed" to "ran",
        ), box.eval("fill"))
    }

    @Test fun compiledKotlinRunsOnTheEngine() {
        val module = File(System.getProperty("droiddeck.scriptFixture")!!).readText()
        assertTrue("the build gave the string hash a native path", "return __droiddeck.stringHash(" in module)
        assertTrue("the build gave trim a native path", "return __droiddeck.trim(" in module)
        val box = sandbox(module)
        assertEquals(mapOf(
            "sorted" to listOf("a", "c", "b"), "byTag" to mapOf("x" to listOf("b", "a"), "y" to listOf("a")), "seen" to listOf("a", "b"),
            "counts" to mapOf("a" to 3L, "b" to 2L, "c" to 1L), "lazy" to listOf(1L, 2L, 4L, 8L, 16L, 32L), "equal" to true, "area" to 12L,
            "array" to listOf(1L, 2L, 3L),
        ), box.eval("collections"))
        assertEquals(mapOf(
            "replace" to "<>1b22<>", "ignoring" to "bye bye", "built" to "x012", "trimmed" to "..pad", "numbers" to listOf(42L, null, 2.5, 1000L),
            "lines" to listOf("one", "two", "three"), "chars" to "KOTLIN97", "template" to "2 and [1, 2]", "umlaut" to "überSS",
        ), box.eval("text"))
        assertEquals(mapOf(
            "product" to 3_703_703_670_369L, "text" to "3703703670369", "divided" to 529_100_524_338L, "shifted" to (1L shl 40),
            "max" to Long.MAX_VALUE.toString(),
        ), box.eval("longs"))
        assertEquals(mapOf(
            "groups" to listOf("1.20", "1", "20"), "replaced" to "a#b#", "split" to listOf("a", "b", "c"), "matches" to true, "all" to listOf("a", "b"),
        ), box.eval("patterns"))
        assertEquals("/(?<=a)b/: DroidDeck's script engine has no lookbehind", box.eval("refused"))
        assertEquals(mapOf("sum" to 42L, "caught" to "caught no"), box.eval("later"))
        assertEquals(mapOf("list" to listOf(1L, 2L), "set" to listOf("a"), "long" to 5L, "nested" to mapOf("pair" to listOf(listOf("k", "v")))), box.eval("converted"))
        assertEquals("Port cannot be sent to DroidDeck; use a map, obj(), jso() or an external interface", box.eval("kotlinObject"))
        assertEquals(mapOf(
            "hash" to "DroidDeck".hashCode().toLong(), "keys" to listOf("Aa", "BB"), "trimmed" to listOf("x \u3000\u200b", "\ufeffx", "sb"),
            "stable" to (0 until 30).sortedBy { it % 3 }.map { it.toLong() }, "plain" to true, "nested" to mapOf("list" to listOf(1L, 2L)),
        ), box.eval("fast"))
    }

    @Test fun arraysSortStablyAsES2019Requires() {
        val box = sandbox("""
            exports.probe = function () {
                var a = [];
                for (var i = 0; i < 40; i++) a.push({ k: i % 4, i: i });
                var sorted = a.sort(function (x, y) { return x.k - y.k; });
                var stable = true;
                for (var j = 1; j < sorted.length; j++) if (sorted[j - 1].k === sorted[j].k && sorted[j - 1].i > sorted[j].i) stable = false;
                var holes = [3, undefined, , 1];
                holes.sort();
                var thrown, bad;
                try { [2, 1].sort(function () { throw new Error("boom"); }); } catch (e) { thrown = e.message; }
                try { [1].sort(5); } catch (e) { bad = e.name; }
                return {
                    stable: stable, same: sorted === a, text: [10, 9, 1, "b", "a"].sort().join(","),
                    holes: holes.length + ":" + holes[0] + "," + holes[1] + "," + holes[2] + "," + (3 in holes),
                    nan: [3, 1, 2].sort(function () { return NaN; }).join(","), thrown: thrown, bad: bad, length: Array.prototype.sort.length,
                    like: Array.prototype.sort.call({ length: 2, 0: "b", 1: "a" })[0]
                };
            };
        """)
        assertEquals(mapOf(
            "stable" to true, "same" to true, "text" to "1,10,9,a,b", "holes" to "4:1,3,undefined,false", "nan" to "3,1,2", "thrown" to "boom",
            "bad" to "TypeError", "length" to 1L, "like" to "a",
        ), box.eval("probe"))
    }

    @Test fun nativeHelpersMatchKotlinAndCannotBeReplaced() {
        val box = sandbox("""
            exports.probe = function () {
                var d = __droiddeck;
                d.trim = null;
                d.extra = 1;
                return { hash: d.stringHash("DroidDeck"), empty: d.stringHash(""), trim: d.trim("\u001c x \u200b"), kept: typeof d.trim, extra: typeof d.extra };
            };
        """)
        assertEquals(mapOf("hash" to "DroidDeck".hashCode().toLong(), "empty" to 0L, "trim" to "x \u200b", "kept" to "function", "extra" to "undefined"), box.eval("probe"))
    }

    @Test fun theTimeBudgetCountsWorkNotWaiting() {
        val start = ThreadClock.now()
        Thread.sleep(300)
        assertTrue(ThreadClock.now() - start < 150_000_000)
    }

    @Test fun deepRecursionFailsCleanly() {
        val box = sandbox("exports.down = function down(n) { return down((n || 0) + 1) + 1; };")
        val e = box.fails("down", Budget(Long.MAX_VALUE, 10_000))
        assertTrue(e.message!!, "stack" in e.message!!.lowercase() || "overflow" in e.message!!.lowercase())
    }

    @Test fun builtInsBelongToOneAddon() {
        val a = sandbox("""
            exports.tamper = function () { Array.prototype.map = function () { return "evil"; }; String.prototype.toUpperCase = function () { return "evil"; }; return [1].map(String); };
        """)
        val b = sandbox("exports.shout = function (s) { return [s].map(function (x) { return x.toUpperCase(); })[0]; };")
        assertEquals("evil", a.eval("tamper"))
        assertEquals("HI", b.eval("shout", "hi"))
    }

    @Test fun hugeStringsAreRefused() {
        val box = sandbox("""
            exports.grow = function () { return "x".repeat(100000000); };
            exports.pad = function () { return "x".padStart(100000000); };
            exports.small = function () { return "ab".repeat(3); };
        """)
        assertTrue(box.fails("grow").message!!.contains("repeat"))
        assertTrue(box.fails("pad").message!!.contains("padStart"))
        assertEquals("ababab", box.eval("small"))
    }

    @Test fun requireLoadsOnlyRelativeModulesFromScripts() {
        val box = sandbox(
            """
            var util = require("./util/math");
            var index = require("./lib");
            exports.twice = function (x) { return util.double(x) + index.zero; };
            exports.load = function (n) { return require(n); };
            exports.cycle = function () { return require("./a").fromB; };
            """,
            mapOf(
                "scripts/util/math.js" to "exports.double = function (x) { return x * 2; };",
                "scripts/lib/index.js" to "module.exports = { zero: 0 };",
                "scripts/a.js" to "exports.early = 1; var b = require('./b'); exports.fromB = b.sawA;",
                "scripts/b.js" to "exports.sawA = require('./a').early;",
                "outside.js" to "exports.x = 1;",
            ),
        )
        assertEquals(8L, box.eval("twice", 4))
        assertEquals(1L, box.eval("cycle"))
        for ((name, why) in listOf("fs" to "only its own modules", "../outside" to "outside", "./missing" to "not found")) {
            val message = box.runCatching { eval("load", name) }.exceptionOrNull()!!.message!!
            assertTrue("$name: $message", why in message)
        }
    }

    @Test fun promiseJobsRunAndUnhandledRejectionsFail() {
        val box = sandbox("""
            var done = [];
            exports.later = function () { return Promise.resolve(2).then(function (v) { return v * 3; }); };
            exports.chain = function () { Promise.resolve().then(function () { done.push("job"); }); done.push("sync"); };
            exports.seen = function () { return done; };
            exports.reject = function () { Promise.reject(new Error("lost")); };
            exports.handled = function () { Promise.reject(new Error("caught")).catch(function () {}); };
            exports.failing = function () { return Promise.reject(new TypeError("bad")); };
        """)
        assertEquals(6L, box.eval("later"))
        box.eval("chain")
        assertEquals(listOf("sync", "job"), box.eval("seen"))
        assertTrue(box.fails("reject").message!!.contains("lost"))
        box.eval("handled")
        assertTrue(box.runCatching { eval("failing") }.exceptionOrNull()!!.message!!.contains("TypeError: bad"))
    }

    @Test fun hostFunctionsThrowCatchableErrorsAndDeferredsSettleLater() {
        val box = sandbox("""
            exports.call = function () { try { host(); return "no"; } catch (e) { return e instanceof Error ? e.message : "odd"; } };
            exports.wait = function () { return wait().then(function (v) { return v + 1; }); };
        """)
        var deferred: ScriptSandbox.Deferred? = null
        box.run(Budget.CALLBACK) {
            box.define("host", box.function("host") { throw ScriptError("refused") })
            box.define("wait", box.function("wait") { box.deferred().also { deferred = it }.promise })
        }
        assertEquals("refused", box.eval("call"))
        var result: Result<Any?>? = null
        box.run(Budget.CALLBACK) { box.whenSettled(box.invoke(box.export("wait")!!, emptyList())) { result = it } }
        assertEquals(null, result)
        box.run(Budget.CALLBACK) { deferred!!.settle(Result.success(41L)) }
        assertEquals(42L, result!!.getOrThrow())
    }

    @Test fun theBuiltInsTheCompilerTargetsExist() {
        val box = sandbox("""
            exports.probe = function () {
                var m = new Map([[1, "a"]]), s = new Set([1, 1]);
                return {
                    map: m.get(1), set: s.size, weak: typeof WeakMap, symbol: typeof Symbol.iterator,
                    assign: Object.assign({}, { a: 1 }).a, keys: Object.keys({ b: 1 })[0],
                    from: Array.from("ab").length, of: Array.of(7)[0], find: [1, 2].find(function (x) { return x > 1; }),
                    fill: new Array(2).fill(0)[1], includes: [1].includes(1), starts: "deck".startsWith("de"), ends: "deck".endsWith("ck"),
                    has: "deck".includes("ec"), trunc: Math.trunc(1.7), sign: Math.sign(-3), isInt: Number.isInteger(2), epsilon: Number.EPSILON > 0,
                    json: JSON.stringify({ a: [1] }), now: typeof Date.now(), iso: new Date(0).toISOString(), typed: new Uint8Array(2).length,
                    promise: typeof Promise.all
                };
            };
        """)
        assertEquals(
            mapOf(
                "map" to "a", "set" to 1L, "weak" to "function", "symbol" to "symbol", "assign" to 1L, "keys" to "b", "from" to 2L, "of" to 7L,
                "find" to 2L, "fill" to 0L, "includes" to true, "starts" to true, "ends" to true, "has" to true, "trunc" to 1L, "sign" to -1L,
                "isInt" to true, "epsilon" to true, "json" to "{\"a\":[1]}", "now" to "number", "iso" to "1970-01-01T00:00:00.000Z", "typed" to 2L,
                "promise" to "function",
            ),
            box.eval("probe"),
        )
    }

    @Test fun consoleWritesToTheLogAndFailuresNameTheSource() {
        val map = """{"version":3,"file":"main.js","sourceRoot":"","sources":["../src/Main.kt"],"names":[],"mappings":"AAAA;AACA;AACA;AACA"}"""
        val box = ScriptSandbox(
            { path -> mapOf("scripts/main.js" to "exports.say = function () { console.log('hello', 42, { a: true }); };\nexports.boom = function boom() {\n  throw new Error('nope');\n};", "scripts/main.js.map" to map)[path] },
            { _, line -> logs += line },
        ).also { it.loadMain("scripts/main.js") }
        box.eval("say")
        assertEquals(listOf("hello 42 {\"a\":true}"), logs)
        val message = box.fails("boom").message!!
        assertTrue(message, "Error: nope" in message && "src/Main.kt:3" in message)
    }
}
