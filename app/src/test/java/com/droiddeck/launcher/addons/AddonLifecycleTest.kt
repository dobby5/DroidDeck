package com.droiddeck.launcher.addons

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.addons.runtime.AddonInstance
import com.droiddeck.launcher.plugins.PluginRegistry
import com.droiddeck.launcher.ui.NavTabs
import com.droiddeck.plugin.PluginGate
import com.droiddeck.plugin.PluginPhase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** The bundled example add-on through the whole cycle the plugin manager offers: install, enable, disable, uninstall, reinstall. */
// Test names stay short: Robolectric puts them in the data path, and SQLite on Windows fails past 260 characters.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AddonLifecycleTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val id = "example"

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "timed out waiting for $what" }
            idle()
            Thread.sleep(5)
        }
        idle()
    }

    private fun <T> run(block: suspend () -> T): T {
        var result: Result<T>? = null
        AddonManager.launch { result = runCatching { block() } }
        until("the operation") { result != null }
        return result!!.getOrThrow()
    }

    private fun phase() = PluginRegistry.status(id).phase

    private fun enable(): AddonInstance {
        PluginRegistry.setEnabled(id, true)
        until("$id to start") { phase() == PluginPhase.ACTIVE || phase() == PluginPhase.ERROR }
        assertEquals(PluginRegistry.status(id).error, PluginPhase.ACTIVE, phase())
        return AddonManager.running.getValue(id)
    }

    private fun disable() {
        PluginRegistry.setEnabled(id, false)
        until("$id to stop") { phase() == PluginPhase.OFF }
    }

    private fun AddonInstance.value(key: String): Any? = state.get(listOf(key))

    private fun AddonInstance.count(): Int? = (value("count") as? Number)?.toInt()

    // Lua has one table type, so an empty list arrives as an empty map.
    private fun AddonInstance.notes(): Int? = when (val v = value("notes")) {
        is List<*> -> v.size
        is Map<*, *> -> v.size
        else -> null
    }

    private fun logged(text: String) = AddonManager.log(id).entries().any { text in it.message }

    @Before fun setUp() {
        ctx.getSharedPreferences(PluginGate.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        PluginRegistry.install(ctx, AddonManager.init(ctx))
        NavTabs.tabsChanged(ctx)
        idle()
    }

    @After fun tearDown() {
        AddonManager.running.values.toList().forEach { runBlocking { it.unload() } }
        AddonManager.running.clear()
        PluginRegistry.uninstall()
    }

    @Test fun bundledStartsOff() {
        val entry = AddonManager.installed.single { it.id == id }
        assertEquals("bundled", entry.source)
        assertEquals("1.0.0", entry.version)
        assertTrue(AddonManager.problems.isEmpty())
        assertEquals(PluginPhase.OFF, phase())
        assertEquals("Hello DroidDeck", PluginRegistry.descriptor(id)!!.title.get(ctx))
        assertTrue(PluginRegistry.tabs.any { it.route == "hello" })
        assertNull(PluginRegistry.page("hello"))
        assertFalse(AddonManager.running.containsKey(id))
    }

    @Test fun enableRunsLua() {
        val inst = enable()
        assertNotNull(PluginRegistry.page("hello"))
        assertNotNull(PluginRegistry.detail("$id:s1"))
        assertTrue(PluginRegistry.routeLive("$id:s1"))
        until("onInstall") { logged("installed") }
        until("onEnable") { logged("greeting DroidDeck") }
        assertEquals(0, inst.count())

        inst.call("press")
        inst.call("press")
        until("two presses") { inst.count() == 2 }
        inst.state.set(listOf("draft"), "Buy milk")
        inst.call("addNote")
        until("the note") { inst.notes() == 1 }
        assertEquals("", inst.value("draft"))
    }

    @Test fun disableUnregisters() {
        val first = enable()
        first.call("press")
        until("a press") { first.count() == 1 }

        disable()
        assertNull(PluginRegistry.page("hello"))
        assertNull(PluginRegistry.detail("$id:s1"))
        assertFalse(PluginRegistry.routeLive("$id:s1"))
        assertFalse(AddonManager.running.containsKey(id))
        assertTrue(logged("turned off"))
        assertTrue(first.state.get(emptyList()).let { it == null || (it as Map<*, *>).isEmpty() })

        val again = enable()
        assertTrue(again !== first)
        assertEquals(1, again.count())
        assertEquals(1, AddonManager.installed.count { it.id == id })
    }

    @Test fun uninstallKeepsData() {
        val inst = enable()
        inst.call("press")
        inst.state.set(listOf("draft"), "Keep me")
        inst.call("addNote")
        until("a press and a note") { inst.count() == 1 && inst.notes() == 1 }

        run { AddonManager.uninstall(id, keepData = true) }
        assertTrue(logged("uninstalling"))
        assertNull(PluginRegistry.descriptor(id))
        assertFalse(PluginRegistry.tabs.any { it.route == "hello" })
        assertFalse(AddonManager.installed.any { it.id == id })
        assertEquals(setOf(id), AddonManager.removedBundled)
        assertTrue(File(AddonManager.installation.dataDir(id), "data.sqlite").isFile)

        run { AddonManager.restoreBundled() }
        assertTrue(AddonManager.installed.any { it.id == id })
        assertTrue(AddonManager.removedBundled.isEmpty())
        assertEquals(PluginPhase.OFF, phase())
        assertTrue(PluginRegistry.tabs.any { it.route == "hello" })

        val back = enable()
        assertEquals(1, back.count())
        assertEquals(1, back.notes())
    }

    @Test fun uninstallWipesData() {
        val inst = enable()
        inst.call("press")
        until("a press") { inst.count() == 1 }

        run { AddonManager.uninstall(id, keepData = false) }
        assertFalse(AddonManager.installation.dataDir(id).exists())
        assertTrue(AddonManager.log(id).entries().isEmpty())

        run { AddonManager.restoreBundled() }
        val fresh = enable()
        assertEquals(0, fresh.count())
        assertEquals(0, fresh.notes())
        until("onInstall of the new copy") { logged("installed") }
    }

    @Test fun developerFolder() {
        val folder = File(ctx.cacheDir, "dev-addon").apply { deleteRecursively(); mkdirs() }
        File(folder, "manifest.json").writeText(
            """
            {"id":"dev.counter","name":"Counter","description":"Counts","version":"0.1.0","author":"Test","apiVersion":1,
             "minAppVersion":"0.0.1","entryPoint":"main.lua",
             "navigation":[{"id":"counter","title":"Counter","icon":"Add","screen":"ui/main.json"}]}
            """.trimIndent(),
        )
        File(folder, "main.lua").writeText("function onLoad() app.storage.set('seen', true) end")
        File(folder, "ui").mkdirs()
        File(folder, "ui/main.json").writeText("""{"type":"Screen","children":[{"type":"Text","text":"Hi"}]}""")

        assertEquals("developer mode is off", runCatching { run { AddonManager.prepareFolder(folder.path) } }.exceptionOrNull()?.message)
        run { AddonManager.setDeveloperMode(true) }
        val prepared = run { AddonManager.prepareFolder(folder.path) }
        assertTrue(prepared.problems.isEmpty())
        assertNull(run { AddonManager.install(prepared, emptySet()) })
        assertEquals(PluginPhase.ACTIVE, PluginRegistry.status("dev.counter").phase)
        assertNotNull(PluginRegistry.page("counter"))
        assertTrue(File(AddonManager.installation.dataDir("dev.counter"), "kv.json").isFile)

        run { AddonManager.uninstall("dev.counter", keepData = false) }
        assertNull(PluginRegistry.descriptor("dev.counter"))
        assertFalse(AddonManager.installation.dataDir("dev.counter").exists())
        assertTrue(folder.isDirectory)
        assertTrue(PluginGate.saved(ctx, "dev.counter") == null)
        run { AddonManager.setDeveloperMode(false) }
    }
}
