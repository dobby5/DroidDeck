package com.droiddeck.launcher.plugins

import android.content.Context
import android.os.Looper
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.launcher.R
import com.droiddeck.launcher.ui.NavTabs
import com.droiddeck.launcher.ui.SettingsIndex
import com.droiddeck.plugin.DownloadProvider
import com.droiddeck.plugin.DroidDeckPlugin
import com.droiddeck.plugin.PluginDescriptor
import com.droiddeck.plugin.PluginGate
import com.droiddeck.plugin.PluginHost
import com.droiddeck.plugin.PluginPhase
import com.droiddeck.plugin.PluginSearchEntry
import com.droiddeck.plugin.PluginSettingsSection
import com.droiddeck.plugin.PluginTab
import com.droiddeck.plugin.WorkTicket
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PluginRegistryTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    /** A stand-in plugin that registers one tab, a detail prefix, a setting and a download provider. */
    private class Fake(val id: String, val failRegister: Boolean = false, val failStop: Boolean = false) : DroidDeckPlugin {
        var host: PluginHost? = null
        var stopped = 0
        var ticket: WorkTicket? = null

        override fun register(host: PluginHost) {
            this.host = host
            host.navigation.page(id) { }
            host.settings.field("name", R.string.plugins_edit, host.settings.text("name", ""))
            if (failRegister) error("register failed")
            host.navigation.detail("$id:", id) { _, _ -> }
            host.downloads.provider(id, object : DownloadProvider {
                override val label = R.string.plugins_group
                override fun route(origin: String) = id
            })
        }

        override suspend fun stop() {
            stopped++
            if (failStop) error("stop failed")
        }
    }

    private val made = mutableMapOf<String, MutableList<Fake>>()

    private fun descriptor(id: String, default: Boolean = true, routes: List<String> = listOf("$id:"), make: () -> Fake = { Fake(id) }) =
        PluginDescriptor(
            id, R.string.plugins_group, R.string.plugins_hint, default,
            tabs = listOf(PluginTab(id, R.string.plugins_group, Icons.Filled.Star)),
            routes = routes,
            settings = if (id == "emu") PluginSettingsSection("emu", R.string.plugins_group) else null,
            search = listOf(PluginSearchEntry(R.string.plugins_edit, listOf(id))),
            downloads = listOf(id),
        ) { make().also { made.getOrPut(id) { mutableListOf() } += it } }

    private val five = listOf("example", "recomps", "emu", "music", "sync")

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private class FakeQueue : PluginQueue {
        var busy = false
        val paused = mutableListOf<List<String>>()
        val activated = mutableListOf<List<String>>()
        override fun pause(origins: List<String>) { paused += origins }
        override fun busy(origins: List<String>) = busy
        override fun activated(context: Context, origins: List<String>) { activated += origins }
    }

    private val queue = FakeQueue()

    private fun install(vararg descriptors: PluginDescriptor) {
        PluginRegistry.install(ctx, descriptors.toList())
        idle()
    }

    @Before fun clean() {
        PluginRegistry.queue = queue
        ctx.getSharedPreferences(PluginGate.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        five.forEach { ctx.getSharedPreferences("plugin.$it", Context.MODE_PRIVATE).edit().clear().commit() }
    }

    @After fun tearDown() {
        PluginRegistry.uninstall()
        PluginRegistry.queue = AppQueue
    }

    @Test fun turningOffPausesItsDownloadsAndWaitsForStepsThatCannotStop() {
        install(descriptor("recomps"))
        assertEquals(listOf(listOf("recomps")), queue.activated)
        queue.busy = true
        PluginRegistry.setEnabled("recomps", false)
        idle()
        assertEquals(listOf(listOf("recomps")), queue.paused)
        assertEquals(PluginPhase.STOPPING, PluginRegistry.status("recomps").phase)
        assertEquals(listOf(R.string.plugins_waiting_download), PluginRegistry.status("recomps").waiting)
        assertFalse(PluginRegistry.downloadAllowed("recomps:pvz"))
        queue.busy = false
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
        assertEquals(PluginPhase.OFF, PluginRegistry.status("recomps").phase)
        assertNull(PluginRegistry.provider("recomps:pvz"))
        assertEquals("recomps", PluginRegistry.downloadOwner("recomps:pvz")?.id)
        assertTrue(PluginRegistry.downloadAllowed(null))
        assertTrue(PluginRegistry.downloadAllowed("elsewhere:1"))
        PluginRegistry.setEnabled("recomps", true)
        idle()
        assertTrue(PluginRegistry.downloadAllowed("recomps:pvz"))
        assertEquals(2, queue.activated.size)
    }

    @Test fun aProviderForAnUndeclaredOriginIsRejected() {
        val d = PluginDescriptor("odd", R.string.plugins_group, R.string.plugins_hint, true) {
            object : DroidDeckPlugin {
                override fun register(host: PluginHost) {
                    host.downloads.provider("other", object : DownloadProvider {
                        override val label = R.string.plugins_group
                        override fun route(origin: String) = "setup"
                    })
                }
            }
        }
        install(d)
        assertEquals(PluginPhase.ERROR, PluginRegistry.status("odd").phase)
        assertNull(PluginRegistry.provider("other:1"))
    }

    @Test fun everyCombinationRegistersOnlyItsActivePlugins() {
        for (mask in 0 until 32) {
            clean()
            made.clear()
            val on = five.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.toSet()
            five.forEach { PluginGate.save(ctx, it, it in on) }
            install(*five.map { descriptor(it) }.toTypedArray())
            for (id in five) {
                assertEquals("mask $mask $id", id in on, PluginRegistry.isActive(id))
                assertEquals("mask $mask $id instances", if (id in on) 1 else 0, made[id].orEmpty().size)
                assertEquals(id in on, PluginRegistry.page(id) != null)
                assertEquals(id in on, PluginRegistry.provider("$id:1") != null)
                assertEquals(id in on, PluginRegistry.detail("$id:x") != null)
                assertEquals(id in on, PluginRegistry.routeLive(id))
                assertEquals(id in on, SettingsIndex.current().any { it.plugin == id })
                assertEquals(id in on, SettingsIndex.current().any { it.place == com.droiddeck.launcher.ui.SettingsPlace.TAB && it.tab == id })
            }
            assertEquals(on.contains("emu"), com.droiddeck.launcher.ui.SettingsSection.entries.any { it.key == "emu" })
            listOf("setup", "games", "desktop").forEach { assertTrue(PluginRegistry.routeLive(it)) }
            assertEquals(five.toSet(), NavTabs.ALL.filter { it in five }.toSet())
            PluginRegistry.uninstall()
        }
    }

    @Test fun aDuplicateIdOrTakenRouteKeepsOnlyThatPluginOff() {
        install(
            descriptor("music"),
            descriptor("music", routes = listOf("other:")),
            descriptor("sync", routes = listOf("app:")),
            descriptor("recomps", routes = listOf("music:")),
            descriptor("emu"),
        )
        assertTrue(PluginRegistry.isActive("music"))
        assertTrue(PluginRegistry.isActive("emu"))
        val rejected = PluginRegistry.slots.filter { it.rejected != null }.map { it.descriptor.id }
        assertEquals(listOf("music", "sync", "recomps"), rejected)
        PluginRegistry.slots.filter { it.rejected != null }.forEach { assertEquals(PluginPhase.ERROR, it.status.phase) }
        assertNull(PluginRegistry.page("sync"))
        assertEquals(1, made["music"]!!.size)
        assertFalse("recomps" in made)
    }

    @Test fun aFailedRegisterLeavesNothingBehindAndCanBeRetried() {
        var fail = true
        install(descriptor("recomps") { Fake("recomps", failRegister = fail) }, descriptor("music"))
        assertEquals(PluginPhase.ERROR, PluginRegistry.status("recomps").phase)
        assertEquals("register failed", PluginRegistry.status("recomps").error)
        assertNull(PluginRegistry.page("recomps"))
        assertTrue(PluginRegistry.rows("recomps").isEmpty())
        assertFalse(PluginRegistry.routeLive("recomps"))
        assertTrue(PluginRegistry.isActive("music"))
        assertFalse(made["recomps"]!!.single().host!!.active)
        fail = false
        PluginRegistry.retry("recomps")
        idle()
        assertTrue(PluginRegistry.isActive("recomps"))
        assertNotNull(PluginRegistry.page("recomps"))
    }

    @Test fun aFailedStopStaysVisibleButRemovesTheRegistrations() {
        install(descriptor("sync") { Fake("sync", failStop = true) })
        PluginRegistry.setEnabled("sync", false)
        idle()
        assertEquals(PluginPhase.ERROR, PluginRegistry.status("sync").phase)
        assertEquals("stop failed", PluginRegistry.status("sync").error)
        assertNull(PluginRegistry.page("sync"))
        assertFalse(PluginGate.enabled(ctx, "sync", true))
    }

    @Test fun turningOffWaitsForWorkAndRefusesNewWork() {
        install(descriptor("emu"))
        val fake = made["emu"]!!.single()
        val ticket = fake.host!!.work.begin(R.string.plugins_edit)!!
        PluginRegistry.setEnabled("emu", false)
        idle()
        val status = PluginRegistry.status("emu")
        assertEquals(PluginPhase.STOPPING, status.phase)
        assertEquals(listOf(R.string.plugins_edit), status.waiting)
        assertNull(fake.host!!.work.begin(R.string.plugins_edit))
        assertEquals(0, fake.stopped)
        assertFalse(PluginRegistry.isActive("emu"))
        ticket.end()
        idle()
        assertEquals(PluginPhase.OFF, PluginRegistry.status("emu").phase)
        assertEquals(1, fake.stopped)
        assertNull(PluginRegistry.page("emu"))
    }

    @Test fun rapidTogglingEndsWithOneInstanceAndIgnoresTheOldOne() {
        install(descriptor("music"))
        repeat(5) {
            PluginRegistry.setEnabled("music", false)
            PluginRegistry.setEnabled("music", true)
        }
        idle()
        assertTrue(PluginRegistry.isActive("music"))
        val all = made["music"]!!
        val current = all.last()
        all.dropLast(1).forEach { old ->
            assertEquals(1, old.stopped)
            assertFalse(old.host!!.active)
            old.host!!.navigation.open("music")
            old.host!!.navigation.page("music") { }
        }
        assertNull(PluginRegistry.openRequest)
        assertEquals("music", PluginRegistry.page("music")!!.plugin)
        assertTrue(current.host!!.active)
        assertEquals(0, current.stopped)
        current.host!!.navigation.open("music")
        assertEquals("music", PluginRegistry.openRequest)
    }

    @Test fun valuesSurviveTurningOffAndARestart() {
        install(descriptor("example"))
        val first = made["example"]!!.single()
        first.host!!.settings.text("name", "").value = "Deck"
        PluginRegistry.setEnabled("example", false)
        idle()
        first.host!!.settings.text("name", "").value = "late"
        PluginRegistry.setEnabled("example", true)
        idle()
        assertEquals("Deck", made["example"]!!.last().host!!.settings.text("name", "").value)
        PluginRegistry.uninstall()
        install(descriptor("example"))
        assertEquals("Deck", made["example"]!!.last().host!!.settings.text("name", "").value)
    }

    @Test fun aCrashWhileStartingKeepsThePluginOffUntilRetried() {
        ctx.getSharedPreferences(PluginGate.PREFS, Context.MODE_PRIVATE).edit().putBoolean("starting.music", true).commit()
        install(descriptor("music"), descriptor("sync"))
        assertEquals(PluginPhase.ERROR, PluginRegistry.status("music").phase)
        assertFalse("music" in made)
        assertTrue(PluginRegistry.isActive("sync"))
        PluginRegistry.retry("music")
        idle()
        assertTrue(PluginRegistry.isActive("music"))
    }

    @Test fun aDisabledDefaultNeverCreatesAnInstance() {
        install(descriptor("example", default = false))
        assertEquals(PluginPhase.OFF, PluginRegistry.status("example").phase)
        assertEquals(0, PluginRegistry.created("example"))
        assertFalse(PluginRegistry.routeLive("example"))
        assertFalse(PluginRegistry.routeLive("example:1"))
        assertTrue(PluginRegistry.routeLive("games"))
    }

    @Test fun pluginTabsKeepTheirPlaceInTheLayout() {
        assertEquals(listOf("a", "x", "b", "y"), NavTabs.withPlugins(listOf("a", "b"), listOf(
            PluginTab("x", R.string.plugins_group, Icons.Filled.Star, after = "a"),
            PluginTab("y", R.string.plugins_group, Icons.Filled.Star),
        )))
        assertEquals(listOf("a", "x", "z", "b", "w"), NavTabs.withPlugins(listOf("a", "b"), listOf(
            PluginTab("z", R.string.plugins_group, Icons.Filled.Star, after = "x"),
            PluginTab("w", R.string.plugins_group, Icons.Filled.Star, after = "missing"),
            PluginTab("x", R.string.plugins_group, Icons.Filled.Star, after = "a"),
        )))
    }
}
