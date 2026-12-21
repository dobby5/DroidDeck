package com.droiddeck.addons.runtime

import com.droiddeck.addons.events.EventBus
import com.droiddeck.addons.format.Archive
import com.droiddeck.addons.format.Origin
import com.droiddeck.addons.format.PackageVerifier
import com.droiddeck.addons.format.TrustStore
import com.droiddeck.addons.script.AddonScriptException
import com.droiddeck.addons.ui.Action
import com.droiddeck.addons.ui.Expr
import com.droiddeck.addons.ui.Prop
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AddonInstanceTest {
    @get:Rule val tmp = TemporaryFolder()

    private val bus = EventBus()
    private val failed = mutableListOf<String>()
    private val opened = mutableListOf<String>()
    private val peers = mutableMapOf<String, AddonInstance>()
    private val shared = mutableListOf<String>()

    private val host = object : AddonHost {
        override val appVersion = "1.0.0"
        override fun languages() = listOf("de-DE")
        override fun open(addon: String, route: String) { opened += route }
        override fun failed(addon: String, reason: String) { failed += "$addon: $reason" }
        override fun peer(id: String) = peers[id]
        override fun installedVersion(id: String) = peers[id]?.manifest?.version?.toString()
        override fun share(addon: String, text: String?, file: File?, type: String?, title: String?) {
            shared += "$type ${text ?: file?.readText()}"
        }
    }

    private fun manifest(id: String, extra: String = "") =
        """{"id": "$id", "name": "Test", "version": "1.2.0", "apiVersion": 1, "entryPoint": "scripts/main.js"$extra}"""

    private fun instance(
        main: String,
        id: String = "test",
        extra: String = "",
        files: Map<String, String> = emptyMap(),
        grants: Set<String> = emptySet(),
        capabilities: List<Capability> = emptyList(),
    ): AddonInstance {
        val dir = tmp.newFolder()
        (mapOf("manifest.json" to manifest(id, extra), "scripts/main.js" to main) + files).forEach { (path, text) ->
            File(dir, path).apply { parentFile!!.mkdirs() }.writeText(text)
        }
        val pkg = PackageVerifier.verify(Archive.scan(dir), Origin.DEVELOPER, TrustStore.EMPTY, developerMode = true)
        return AddonInstance(pkg, tmp.newFolder(), host, capabilities, { grants }, bus).also { peers[id] = it }
    }

    private fun AddonInstance.messages() = log.entries().map { it.message }

    private fun AddonInstance.until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!condition()) {
            if (System.currentTimeMillis() > end) fail("timed out waiting for $what; log: ${messages()}")
            Thread.sleep(10)
        }
        settle()
    }

    @Test fun hooksRunInOrderAndUnloadEndsEverything() = runBlocking {
        val a = instance("""
            exports.onInstall = function () { console.log("install"); };
            exports.onLoad = function () {
                console.log("load");
                app.events.on("app.foreground", function (on) { console.log("foreground " + on); });
                app.tasks.every(100, function () { console.log("tick"); });
            };
            exports.onEnable = function () { console.log("enable"); };
            exports.onDisable = function () { console.log("disable"); };
            exports.onUnload = function () { console.log("unload"); };
        """)
        a.load(AddonInstance.Start.INSTALL)
        a.enabled()
        a.settle()
        bus.publish(EventBus.FOREGROUND, true)
        a.settle()
        assertEquals(listOf("install", "load", "enable", "foreground true"), a.messages().filter { it != "tick" })
        a.unload()
        assertEquals(listOf("disable", "unload"), a.messages().filter { it != "tick" }.takeLast(2))
        val after = a.messages().size
        bus.publish(EventBus.FOREGROUND, false)
        Thread.sleep(250)
        assertEquals(after, a.messages().size)
        assertEquals(0, bus.count("test"))

        val updated = instance("exports.onUpdate = function (from) { console.log('from ' + from); };", id = "updated")
        updated.load(AddonInstance.Start.UPDATE, previous = "1.1.0")
        assertEquals(listOf("from 1.1.0"), updated.messages())
        updated.unload()
    }

    @Test fun anAsyncHookEndsWhenItsPromiseSettlesAndTimersRun() = runBlocking {
        val a = instance("""
            var ticks = 0;
            exports.onLoad = function () {
                return new Promise(function (resolve) {
                    setTimeout(function (s, n) { app.state.set("args", [s, n]); resolve(); }, 20, "x", 2);
                }).then(function () { console.log("loaded late"); });
            };
            exports.start = function () {
                var h = setInterval(function () { if (++ticks === 2) { clearInterval(h); app.state.set("ticks", ticks); } }, 1);
                clearTimeout(setTimeout(function () { app.state.set("never", true); }, 1));
            };
        """)
        a.load()
        assertEquals(listOf("loaded late"), a.messages())
        assertEquals(listOf("x", 2L), a.state.root["args"])
        a.call("start")
        a.until("two ticks") { a.state.root["ticks"] != null }
        Thread.sleep(150)
        assertEquals(2L, a.state.root["ticks"])
        assertNull(a.state.root["never"])
        a.unload()
    }

    @Test fun theApiReachesStateStorageSettingsDatabaseAndTranslations() = runBlocking {
        val a = instance(
            """
            exports.onLoad = function () {
                app.state.set("user.name", "Deck");
                app.state.update({ count: 2 });
                app.storage.set("visits", (app.storage.get("visits") || 0) + 1);
                app.settings.set("volume", 7);
                app.db.insert("notes", { text: "hi" });
                app.files.write("a/b.txt", "data");
                app.state.set("rows", app.db.query("notes"));
                app.state.set("greeting", app.locale.get("hello", "Deck"));
                app.state.set("size", app.locale.number(81.25, 1) + "|" + app.locale.number(3));
                app.state.set("json", JSON.parse(JSON.stringify([1, 2, { x: true }])));
                app.state.set("permitted", app.permissions.has("network"));
                app.state.set("clock", typeof Date.now());
                app.state.set("self", app.addon.id + "@" + app.addon.version);
            };
            """,
            extra = """, "settings": [{"key": "volume", "type": "number", "title": "Volume", "default": 5, "min": 0, "max": 10}], "storage": "storage/schema.json"""",
            files = mapOf(
                "storage/schema.json" to """{"version": 1, "tables": {"notes": {"columns": {"text": "text"}}}}""",
                "locales/en.json" to """{"hello": "Hello {1}"}""",
                "locales/de.json" to """{"hello": "Hallo {1}"}""",
            ),
        )
        a.load()
        assertEquals(mapOf("name" to "Deck"), a.state.root["user"])
        assertEquals(2L, a.state.root["count"])
        assertEquals(7L, a.settings.values["volume"])
        assertEquals("hi", (a.state.root["rows"] as List<*>).filterIsInstance<Map<*, *>>().single()["text"])
        assertEquals("Hallo Deck", a.state.root["greeting"])
        assertEquals("81,3|3", a.state.root["size"])
        assertEquals(listOf(1L, 2L, mapOf("x" to true)), a.state.root["json"])
        assertEquals(false, a.state.root["permitted"])
        assertEquals("number", a.state.root["clock"])
        assertEquals("test@1.2.0", a.state.root["self"])
        assertEquals("data", a.files.read("a/b.txt"))
        a.unload()
    }

    @Test fun packageFilesReadAsTextAndAChangedOneIsRefused() = runBlocking {
        val a = instance(
            """
            exports.onLoad = function () {
                app.state.set("catalog", JSON.parse(app.files.asset("assets/catalog.json")).name);
                app.state.set("missing", app.files.asset("assets/none.json"));
            };
            exports.again = function () {
                try { app.files.asset("assets/catalog.json"); app.state.set("refused", false); }
                catch (e) { app.state.set("refused", true); }
            };
            """,
            files = mapOf("assets/catalog.json" to """{"name": "list"}"""),
        )
        a.load()
        assertEquals("list", a.state.root["catalog"])
        assertNull(a.state.root["missing"])
        File(a.packageFile("assets/catalog.json")!!.path).writeText("""{"name": "changed"}""")
        a.call("again")
        a.until("the second read") { a.state.root["refused"] != null }
        assertEquals(true, a.state.root["refused"])
        a.unload()
    }

    @Test fun undeclaredOrUngrantedPermissionsRejectThePromise() = runBlocking {
        val main = """
            exports.onLoad = function () {
                return app.net.request({ url: "https://example.com" }).catch(function (e) { app.state.set("err", e.message); });
            };
        """
        val undeclared = instance(main, capabilities = listOf(NetCapability { _, _ -> error("not reached") }))
        undeclared.load()
        assertTrue(undeclared.state.root["err"].toString(), "not declared" in undeclared.state.root["err"].toString())
        val ungranted = instance(main, id = "other", extra = """, "permissions": ["network"], "network": {"hosts": ["example.com"]}""", capabilities = listOf(NetCapability { _, _ -> error("not reached") }))
        ungranted.load()
        assertTrue("not granted" in ungranted.state.root["err"].toString())
    }

    @Test fun networkResultsAndFailuresArriveOnTheAddonThread() = runBlocking {
        val net = NetCapability { request, allowed ->
            assertTrue(allowed("api.example.com"))
            if (request.url.endsWith("/down")) throw IOException("offline")
            HttpResponse(200, emptyMap(), "{\"v\": 3}", request.url)
        }
        val a = instance(
            """
            exports.onLoad = function () {
                return Promise.all([
                    app.net.request({ url: "https://api.example.com/x" }),
                    app.net.request({ url: "https://api.example.com/down" }).catch(function (e) { return e.message; }),
                ]).then(function (r) { app.state.update({ v: JSON.parse(r[0].body).v, ok: r[0].ok, status: r[0].status, err: r[1] }); });
            };
            """,
            extra = """, "permissions": ["network"], "network": {"hosts": ["*.example.com"]}""",
            grants = setOf("network"), capabilities = listOf(net),
        )
        a.load()
        assertEquals(3L, a.state.root["v"])
        assertEquals(true, a.state.root["ok"])
        assertEquals(200L, a.state.root["status"])
        assertEquals("net.request: offline", a.state.root["err"])
        a.unload()
    }

    @Test fun aSavedAnswerLandsInTheAddonsFiles() = runBlocking {
        val net = NetCapability { request, _ ->
            if (request.url.endsWith("/missing")) HttpResponse(404, emptyMap(), "gone", request.url)
            else HttpResponse(200, emptyMap(), "", request.url, bytes = byteArrayOf(-119, 80, 78, 71).takeIf { request.binary })
        }
        val a = instance(
            """
            exports.onLoad = function () {
                return Promise.all([
                    app.net.request({ url: "https://img.example.com/a.png", save: "covers/a.png" }),
                    app.net.request({ url: "https://img.example.com/missing", save: "covers/b.png" }),
                ]).then(function (r) {
                    app.state.update({ saved: r[0].saved, body: r[0].body, missing: r[1].saved === undefined ? "none" : r[1].saved, there: app.files.exists("covers/b.png") });
                    return app.net.request({ url: "https://img.example.com/a.png", save: "../out.png" }).catch(function () { app.state.set("outside", true); });
                });
            };
            """,
            extra = """, "permissions": ["network"], "network": {"hosts": ["*.example.com"]}""",
            grants = setOf("network"), capabilities = listOf(net),
        )
        a.load()
        assertEquals(4L, a.state.root["saved"])
        assertEquals("", a.state.root["body"])
        assertEquals("none", a.state.root["missing"])
        assertEquals(false, a.state.root["there"])
        assertEquals(true, a.state.root["outside"])
        assertEquals(listOf<Byte>(-119, 80, 78, 71), a.files.resolve("covers/a.png").readBytes().toList())
        a.unload()
    }

    @Test fun jsonShapesKeepOnlyWhatTheyName() = runBlocking {
        val feed = """{"generated": "x", "games": [
            {"id": "a", "console": "PC", "big": [1, 2, 3], "tags": {"en": "A", "de": "Ä"}, "files": [{"name": "a.pak", "size": 3, "skip": true}]},
            {"id": "b", "console": "Switch", "big": [4]},
            {"id": "c", "console": "PC", "files": "not a list"}
        ], "plans": {"a": {"targets": {"android": {"apk": "a.apk"}, "ios": {"ipa": "a.ipa"}}}}}"""
        val net = NetCapability { request, _ -> HttpResponse(200, mapOf("etag" to "\"1\""), feed, request.url) }
        val a = instance(
            """
            exports.onLoad = function () {
                return app.net.request({ url: "https://api.example.com/feed", json: {
                    games: [{ "${'$'}if": { console: ["PC"] }, id: true, console: true, tags: { "*": true }, files: [{ name: true, size: true }] }],
                    plans: { "*": { targets: { android: true } } },
                } }).then(function (r) {
                    app.state.update({ body: r.body, json: r.json, etag: r.headers.etag });
                    return app.net.request({ url: "https://api.example.com/feed", json: [true] }).catch(function (e) { app.state.set("bad", e.message); });
                }).then(function () {
                    try { app.net.request({ url: "https://api.example.com/feed", json: 3 }); } catch (e) { app.state.set("refused", e.message); }
                });
            };
            """,
            extra = """, "permissions": ["network"], "network": {"hosts": ["api.example.com"]}""",
            grants = setOf("network"), capabilities = listOf(net),
        )
        a.load()
        assertEquals("", a.state.root["body"])
        assertEquals("\"1\"", a.state.root["etag"])
        assertEquals(
            mapOf(
                "games" to listOf(
                    mapOf("id" to "a", "console" to "PC", "tags" to mapOf("en" to "A", "de" to "Ä"), "files" to listOf(mapOf("name" to "a.pak", "size" to 3L))),
                    mapOf("id" to "c", "console" to "PC"),
                ),
                "plans" to mapOf("a" to mapOf("targets" to mapOf("android" to mapOf("apk" to "a.apk")))),
            ),
            a.state.root["json"],
        )
        assertEquals(null, a.state.root["bad"])
        a.unload()
    }

    @Test fun jsonShapesAreChecked() {
        val e = assertThrows(com.droiddeck.addons.script.ScriptError::class.java) { JsonShape.of(listOf(true, true), "net.request") }
        assertEquals("net.request: an array in a json shape holds one shape", e.message)
        val big = JsonShape.of(listOf(true), "t")
        assertEquals(listOf(1L, 2.5, "x", null), big.read(java.io.StringReader("[1, 2.5, \"x\", null]")))
        assertThrows(IOException::class.java) { JsonShape.of(true, "t").read(java.io.StringReader("{} []")) }
    }

    @Test fun capabilitiesDeliverTheirEvents() = runBlocking {
        var context: AddonContext? = null
        val jobs = object : Capability {
            override val name = "jobs"
            override val events = setOf("changed")
            override fun functions(addon: AddonContext): Map<String, HostCall> {
                context = addon
                return mapOf("start" to HostCall.Now { addon.deliver("jobs.changed", mapOf("n" to 1)); null })
            }
        }
        val a = instance(
            """
            exports.onLoad = function () {
                app.events.on("jobs.changed", function (e, name) { app.state.update({ n: e.n, name: name }); });
                app.jobs.start();
            };
            """,
            capabilities = listOf(jobs),
        )
        a.load()
        a.until("the event") { a.state.root["n"] == 1L }
        assertEquals("jobs.changed", a.state.root["name"])
        assertThrows(IllegalArgumentException::class.java) { context!!.deliver("jobs.other", null) }
        a.unload()
    }

    @Test fun aDialogAnswersThroughItsPromise() = runBlocking {
        val a = instance("""
            exports.ask = function () {
                return app.ui.dialog({ title: "Delete?", text: "All notes", confirm: "Yes", dismiss: "No" })
                    .then(function (button) { app.state.set("answers", (app.state.get("answers") || []).concat([button])); });
            };
        """)
        a.load()
        a.call("ask")
        a.until("the dialog") { a.dialog != null }
        assertEquals("Delete?", a.dialog!!.title)
        a.call("ask")
        a.until("the first answer") { a.state.root["answers"] != null }
        a.answer(true)
        a.until("the second answer") { (a.state.root["answers"] as List<*>).size == 2 }
        assertEquals(listOf("dismiss", "confirm"), a.state.root["answers"])
        assertNull(a.dialog)
        a.unload()
    }

    @Test fun anEndlessLoadFailsAndFiveFailingCallbacksTurnTheAddonOff() = runBlocking {
        val endless = instance("exports.onLoad = function () { for (;;) {} };")
        try { endless.load(); fail() } catch (e: AddonScriptException) { assertTrue(e.budget) }

        val flaky = instance("""
            exports.boom = function () { throw new Error("nope"); };
            exports.lose = function () { Promise.reject(new Error("lost")); };
            exports.later = function () { return Promise.reject(new Error("late")); };
        """, id = "flaky")
        flaky.load()
        repeat(2) { flaky.call("boom") }
        flaky.call("later")
        flaky.call("boom")
        flaky.settle()
        assertTrue(failed.isEmpty())
        assertTrue(flaky.messages().toString(), flaky.messages().any { "Error: late" in it })
        flaky.call("lose")
        flaky.settle()
        assertEquals(1, failed.size)
        assertTrue(failed.single(), "lost" in failed.single())
    }

    @Test fun screenActionsWriteBindingsAndCallExports() = runBlocking {
        val a = instance(
            "exports.save = function (e) { app.state.set('saved', e.value + ':' + e.id); };",
            files = mapOf("ui/detail.json" to """{"type": "Screen", "children": []}"""),
        )
        a.load()
        val scope = a.scope(params = mapOf("id" to 4L))
        a.perform(Action.Set(Prop.Binding("state", listOf("on")), Prop.Value(true, null)), scope)
        a.perform(Action.Toggle(Prop.Binding("state", listOf("on"))), scope)
        a.perform(Action.Call("save", mapOf("id" to Prop.Value(null, Expr.parse("params.id")))), scope, mapOf("value" to "x"))
        a.perform(Action.Navigate("ui/detail.json", mapOf("n" to Prop.Value(1L, null))), scope)
        a.settle()
        assertEquals(false, a.state.root["on"])
        assertEquals("x:4", a.state.root["saved"])
        val entry = a.entry(opened.single())!!
        assertEquals("ui/detail.json", entry.screen)
        assertEquals(mapOf("n" to 1L), entry.params)
        assertEquals(true, Expr.parse("!screen.narrow").eval(scope))
        assertEquals(true, Expr.parse("screen.narrow && screen.width < 640").eval(a.scope(screen = mapOf("narrow" to true, "width" to 400L))))
    }

    @Test fun sharingWorksOnlyWhileAScreenIsOpen() = runBlocking {
        val a = instance(
            """
            exports.share = function () {
                var r = { showing: app.ui.showing() };
                app.files.write("logs/out.log", "line");
                try { app.ui.share({ text: "id" }); r.text = "ok"; } catch (e) { r.text = e.message; }
                try { app.ui.share({ file: "logs/out.log", type: "text/plain" }); } catch (e) { r.file = e.message; }
                try { app.ui.share({ text: "a", file: "logs/out.log" }); } catch (e) { r.both = e.message; }
                try { app.ui.share({ file: "../x" }); } catch (e) { r.outside = e.message; }
                app.state.set("r", r);
            };
            """.trimIndent(),
        )
        a.load()
        a.perform(Action.Call("share", emptyMap()), a.scope())
        a.settle()
        val closed = a.state.root["r"] as Map<*, *>
        assertEquals(false, closed["showing"])
        assertTrue(closed["text"].toString(), "only while one of the add-on's screens is open" in closed["text"].toString())
        assertTrue(shared.isEmpty())

        a.current = "main"
        a.perform(Action.Call("share", emptyMap()), a.scope())
        a.settle()
        val open = a.state.root["r"] as Map<*, *>
        assertEquals(true, open["showing"])
        assertEquals("ok", open["text"])
        assertEquals(null, open["file"])
        assertTrue(open["both"].toString(), "either text or a file" in open["both"].toString())
        assertTrue(open["outside"].toString(), "ui.share" in open["outside"].toString())
        assertEquals(listOf("text/plain id", "text/plain line"), shared)
    }

    @Test fun addonsTalkThroughDeclaredEventsAndExports() = runBlocking {
        val provider = instance(
            """
            exports.double = function (n) { return n * 2; };
            exports.slow = function (n) { return new Promise(function (resolve) { setTimeout(function () { resolve(n + 1); }, 30); }); };
            exports.ping = function () { app.events.emit("pinged", { n: 1 }); };
            """,
            id = "provider", extra = """, "exports": ["double", "slow"], "events": ["pinged"]""",
        )
        val user = instance(
            """
            exports.onLoad = function () {
                app.events.on("provider:pinged", function (p, name, sender) { app.state.set("got", sender + ":" + p.n + ":" + name); });
                function message(e) { return e.message; }
                return Promise.all([
                    app.addons.call("provider", "double", 21),
                    app.addons.call("provider", "slow", 1),
                    app.addons.call("provider", "ping").catch(message),
                    app.addons.call("stranger", "x").catch(message),
                ]).then(function (r) { app.state.update({ twice: r[0], slow: r[1], refused: r[2], stranger: r[3] }); });
            };
            """,
            id = "user", extra = """, "dependencies": ["provider@^1.0.0"]""",
        )
        provider.load()
        user.load()
        assertEquals(42L, user.state.root["twice"])
        assertEquals(2L, user.state.root["slow"])
        assertTrue(user.state.root["refused"].toString(), "does not export 'ping'" in user.state.root["refused"].toString())
        assertTrue("not listed under dependencies" in user.state.root["stranger"].toString())
        provider.call("ping")
        provider.settle()
        user.until("the event") { user.state.root["got"] != null }
        assertEquals("provider:1:provider:pinged", user.state.root["got"])
    }

    @Test fun aScriptChangedAfterInstallIsRefused() = runBlocking {
        val a = instance("exports.onLoad = function () {};")
        File(a.pkg.contents.dir, "scripts/main.js").writeText("exports.onLoad = function () { console.log('evil'); };")
        try { a.load(); fail("ran a changed script") } catch (e: SecurityException) { }
        assertNull(a.messages().firstOrNull { it == "evil" })
    }
}
