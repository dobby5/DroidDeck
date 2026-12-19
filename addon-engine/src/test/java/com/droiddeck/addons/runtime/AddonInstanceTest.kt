package com.droiddeck.addons.runtime

import com.droiddeck.addons.events.EventBus
import com.droiddeck.addons.format.Archive
import com.droiddeck.addons.format.Origin
import com.droiddeck.addons.format.PackageVerifier
import com.droiddeck.addons.format.TrustStore
import com.droiddeck.addons.lua.AddonScriptException
import com.droiddeck.addons.ui.Action
import com.droiddeck.addons.ui.Prop
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AddonInstanceTest {
    @get:Rule val tmp = TemporaryFolder()

    private val bus = EventBus()
    private val failed = mutableListOf<String>()
    private val opened = mutableListOf<String>()
    private val peers = mutableMapOf<String, AddonInstance>()

    private val host = object : AddonHost {
        override val appVersion = "1.0.0"
        override fun languages() = listOf("de-DE")
        override fun open(addon: String, route: String) { opened += route }
        override fun failed(addon: String, reason: String) { failed += "$addon: $reason" }
        override fun peer(id: String) = peers[id]
        override fun installedVersion(id: String) = peers[id]?.manifest?.version?.toString()
    }

    private fun manifest(id: String, extra: String = "") =
        """{"id": "$id", "name": "Test", "version": "1.2.0", "apiVersion": 1, "entryPoint": "main.lua"$extra}"""

    private fun instance(
        main: String,
        id: String = "test",
        extra: String = "",
        files: Map<String, String> = emptyMap(),
        grants: Set<String> = emptySet(),
        capabilities: List<Capability> = emptyList(),
    ): AddonInstance {
        val dir = tmp.newFolder()
        (mapOf("manifest.json" to manifest(id, extra), "main.lua" to main) + files).forEach { (path, text) ->
            File(dir, path).apply { parentFile!!.mkdirs() }.writeText(text)
        }
        val pkg = PackageVerifier.verify(Archive.scan(dir), Origin.DEVELOPER, TrustStore.EMPTY, developerMode = true)
        return AddonInstance(pkg, tmp.newFolder(), host, capabilities, { grants }, bus).also { peers[id] = it }
    }

    private fun AddonInstance.messages() = log.entries().map { it.message }

    @Test fun hooksRunInOrderAndUnloadEndsEverything() = runBlocking {
        val a = instance("""
            function onInstall() print("install") end
            function onLoad() print("load")
                app.events.on("app.foreground", function(on) print("foreground " .. tostring(on)) end)
                app.tasks.every(100, function() print("tick") end)
            end
            function onEnable() print("enable") end
            function onDisable() print("disable") end
            function onUnload() print("unload") end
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
    }

    @Test fun theApiReachesStateStorageSettingsDatabaseAndTranslations() = runBlocking {
        val a = instance(
            """
            function onLoad()
                app.state.set("user.name", "Deck")
                app.state.update({ count = 2 })
                app.storage.set("visits", (app.storage.get("visits") or 0) + 1)
                app.settings.set("volume", 7)
                app.db.insert("notes", { text = "hi" })
                app.files.write("a/b.txt", "data")
                app.state.set("rows", app.db.query("notes"))
                app.state.set("greeting", app.locale.get("hello", "Deck"))
                app.state.set("json", app.json.decode(app.json.encode({ 1, 2, { x = true } })))
                app.state.set("permitted", app.permissions.has("network"))
            end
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
        assertEquals(listOf(1L, 2L, mapOf("x" to true)), a.state.root["json"])
        assertEquals(false, a.state.root["permitted"])
        assertEquals("data", a.files.read("a/b.txt"))
        a.unload()
    }

    @Test fun undeclaredOrUngrantedPermissionsAreRefused() = runBlocking {
        val main = """
            function onLoad()
                local ok, err = pcall(app.net.request, { url = "https://example.com" }, function() end)
                app.state.set("err", err)
            end
        """
        val undeclared = instance(main, capabilities = listOf(NetCapability { _, _ -> error("not reached") }))
        undeclared.load()
        assertTrue(undeclared.state.root["err"].toString(), "not declared" in undeclared.state.root["err"].toString())
        val ungranted = instance(main, id = "other", extra = """, "permissions": ["network"], "network": {"hosts": ["example.com"]}""", capabilities = listOf(NetCapability { _, _ -> error("not reached") }))
        ungranted.load()
        assertTrue("not granted" in ungranted.state.root["err"].toString())
    }

    @Test fun networkResultsArriveOnTheAddonThread() = runBlocking {
        val net = NetCapability { request, allowed ->
            assertTrue(allowed("api.example.com"))
            HttpResponse(200, emptyMap(), "{\"v\": 3}", request.url)
        }
        val a = instance(
            """
            function onLoad()
                app.net.request({ url = "https://api.example.com/x" }, function(r) app.state.set("v", app.json.decode(r.body).v) end)
            end
            """,
            extra = """, "permissions": ["network"], "network": {"hosts": ["*.example.com"]}""",
            grants = setOf("network"), capabilities = listOf(net),
        )
        a.load()
        repeat(50) { if (a.state.root["v"] == null) Thread.sleep(20) }
        a.settle()
        assertEquals(3L, a.state.root["v"])
    }

    @Test fun anEndlessLoadFailsAndFiveFailingCallbacksTurnTheAddonOff() = runBlocking {
        val endless = instance("function onLoad() while true do end end")
        try { endless.load(); fail() } catch (e: AddonScriptException) { assertTrue(e.budget) }

        val flaky = instance("function boom() error('nope') end")
        flaky.load()
        repeat(4) { flaky.call("boom") }
        flaky.settle()
        assertTrue(failed.isEmpty())
        flaky.call("boom")
        flaky.settle()
        assertEquals(1, failed.size)
        assertTrue(failed.single(), "nope" in failed.single())
    }

    @Test fun screenActionsWriteBindingsAndCallLua() = runBlocking {
        val a = instance(
            "function save(e) app.state.set('saved', e.value .. ':' .. e.id) end",
            files = mapOf("ui/detail.json" to """{"type": "Screen", "children": []}"""),
        )
        a.load()
        val scope = a.scope(params = mapOf("id" to 4L))
        a.perform(Action.Set(Prop.Binding("state", listOf("on")), Prop.Value(true, null)), scope)
        a.perform(Action.Toggle(Prop.Binding("state", listOf("on"))), scope)
        a.perform(Action.Call("save", mapOf("id" to Prop.Value(null, com.droiddeck.addons.ui.Expr.parse("params.id")))), scope, mapOf("value" to "x"))
        a.perform(Action.Navigate("ui/detail.json", mapOf("n" to Prop.Value(1L, null))), scope)
        a.settle()
        assertEquals(false, a.state.root["on"])
        assertEquals("x:4", a.state.root["saved"])
        val entry = a.entry(opened.single())!!
        assertEquals("ui/detail.json", entry.screen)
        assertEquals(mapOf("n" to 1L), entry.params)
    }

    @Test fun addonsTalkThroughDeclaredEventsAndExports() = runBlocking {
        val provider = instance(
            "function double(n) return n * 2 end function ping() app.events.emit('pinged', { n = 1 }) end",
            id = "provider", extra = """, "exports": ["double"], "events": ["pinged"]""",
        )
        val user = instance(
            """
            function onLoad()
                app.state.set("twice", app.addons.call("provider", "double", 21))
                app.events.on("provider:pinged", function(p, name, sender) app.state.set("got", sender .. ":" .. p.n) end)
                local ok, err = pcall(app.addons.call, "provider", "ping")
                app.state.set("refused", not ok)
            end
            """,
            id = "user", extra = """, "dependencies": ["provider@^1.0.0"]""",
        )
        provider.load()
        user.load()
        assertEquals(42L, user.state.root["twice"])
        assertEquals(true, user.state.root["refused"])
        provider.call("ping")
        provider.settle()
        user.settle()
        assertEquals("provider:1", user.state.root["got"])
    }

    @Test fun aScriptChangedAfterInstallIsRefused() = runBlocking {
        val a = instance("function onLoad() end")
        File(a.pkg.contents.dir, "main.lua").writeText("function onLoad() print('evil') end")
        try { a.load(); fail("ran a changed script") } catch (e: SecurityException) { }
        assertNull(a.messages().firstOrNull { it == "evil" })
    }
}
