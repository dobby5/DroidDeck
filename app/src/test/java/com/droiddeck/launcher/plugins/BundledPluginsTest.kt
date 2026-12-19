package com.droiddeck.launcher.plugins

import android.content.Context
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.launcher.ui.SettingsSection
import com.droiddeck.plugin.PluginGate
import com.droiddeck.plugin.PluginPhase
import com.droiddeck.plugins.emulators.EMULATORS_ID
import com.droiddeck.plugins.emulators.EmulatorsFeature
import com.droiddeck.plugins.emulators.emulatorsDescriptor
import com.droiddeck.plugins.emulators.emulatorsEnabled
import com.droiddeck.plugins.recomps.RECOMPS_ID
import com.droiddeck.plugins.recomps.RecompsFeature
import com.droiddeck.plugins.recomps.recompsDescriptor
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
class BundledPluginsTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    private class Emulators : EmulatorsFeature {
        val calls = mutableListOf<String>()
        override fun started(context: Context) { calls += "started" }
        override fun stopped(context: Context) { calls += "stopped" }
        override fun route(origin: String) = "emu:" + origin.substringAfter(':')
        @Composable override fun Emulator(route: String, modifier: Modifier) {}
        @Composable override fun Rom(route: String, modifier: Modifier) {}
        @Composable override fun Settings() {}
    }

    private class Recomps : RecompsFeature {
        val opened = mutableListOf<String>()
        val resumed = mutableListOf<String>()
        override val updates = 2
        override fun check(context: Context) {}
        override fun open(portId: String) { opened += portId }
        override fun resume(context: Context, job: String): Boolean { resumed += job; return true }
        @Composable override fun Page(modifier: Modifier) {}
    }

    private class Music : com.droiddeck.plugins.music.MusicFeature {
        val calls = mutableListOf<String>()
        override fun started(context: Context) { calls += "started" }
        override fun stopped(context: Context) { calls += "stopped" }
    }

    private class Sync : com.droiddeck.plugins.syncthing.SyncthingFeature {
        val calls = mutableListOf<String>()
        var exits = true
        override val needsAttention = true
        override fun attach(context: Context) { calls += "attach" }
        override fun foreground(on: Boolean) { calls += "foreground $on" }
        override fun detach(context: Context) { calls += "detach" }
        override fun awaitStopped(): Boolean { calls += "await"; return exits }
        override fun kill() { calls += "kill" }
        override fun open() { calls += "open" }
        @Composable override fun Page(modifier: Modifier) {}
    }

    private val music = Music()
    private val sync = Sync()
    private val emulators = Emulators()
    private val recomps = Recomps()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Lets a stop that waits on another thread finish. */
    private fun settle(id: String) {
        val end = System.currentTimeMillis() + 5_000
        while (PluginRegistry.status(id).phase == PluginPhase.STOPPING && System.currentTimeMillis() < end) {
            Thread.sleep(10)
            idle()
        }
    }

    @Before fun install() {
        ctx.getSharedPreferences(PluginGate.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        PluginRegistry.install(ctx, listOf(emulatorsDescriptor { emulators }, recompsDescriptor { recomps }, com.droiddeck.plugins.music.musicDescriptor { music },
            com.droiddeck.plugins.syncthing.syncthingDescriptor { sync }))
        idle()
    }

    @After fun tearDown() = PluginRegistry.uninstall()

    @Test fun theCatalogIsValidAndInOrder() {
        PluginRegistry.uninstall()
        installBundledPlugins(ctx)
        assertTrue(PluginRegistry.slots.all { it.rejected == null })
        assertEquals(listOf(EMULATORS_ID, RECOMPS_ID, "music", "syncthing", "example"), PluginRegistry.slots.map { it.descriptor.id })
        assertEquals(listOf("recomps", "soundtracks", "sync", "hello"), PluginRegistry.tabs.map { it.route })
    }

    @Test fun emulatorsOwnTheirRoutesSettingsAndDownloads() {
        assertTrue(PluginRegistry.isActive(EMULATORS_ID))
        assertEquals(listOf("started"), emulators.calls)
        assertEquals("desktop", PluginRegistry.detail("emu:dolphin")?.parent)
        assertEquals("emu:dolphin", PluginRegistry.detail("rom:dolphin:abc")?.back?.invoke("rom:dolphin:abc"))
        assertNull(PluginRegistry.detail("app:rom:abc"))
        assertEquals(EMULATORS_ID, PluginRegistry.owner("app:rom:abc")?.id)
        assertNull(PluginRegistry.owner("app:620"))
        assertEquals("emu:dolphin", PluginRegistry.provider("emulators:dolphin")?.route("emulators:dolphin"))
        assertTrue(SettingsSection.entries.any { it.key == EMULATORS_ID })
        assertEquals(1, PluginRegistry.content(EMULATORS_ID).size)

        PluginRegistry.setEnabled(EMULATORS_ID, false)
        idle()
        assertEquals(PluginPhase.OFF, PluginRegistry.status(EMULATORS_ID).phase)
        assertEquals(listOf("started", "stopped"), emulators.calls)
        assertFalse(emulatorsEnabled(ctx))
        assertNull(PluginRegistry.detail("emu:dolphin"))
        assertFalse(PluginRegistry.routeLive("app:rom:abc"))
        assertFalse(PluginRegistry.downloadAllowed("emulators:dolphin"))
        assertFalse(SettingsSection.entries.any { it.key == EMULATORS_ID })
        assertNotNull(SettingsSection.known(EMULATORS_ID))
        assertEquals("settings:$EMULATORS_ID", PluginRoutes.entry(PluginRegistry.descriptor(EMULATORS_ID)!!))
        assertTrue(PluginRegistry.isActive(RECOMPS_ID))
    }

    @Test fun musicOwnsItsTabAndSoundtrackRoutesButLeavesTheirDrawingToTheLibrary() {
        assertEquals(listOf("started"), music.calls)
        assertEquals("music", PluginRegistry.owner("soundtracks")?.id)
        assertEquals("music", PluginRegistry.owner("sound:620")?.id)
        assertNull(PluginRegistry.page("soundtracks"))
        assertTrue(PluginRegistry.routeLive("sound:620"))
        PluginRegistry.setEnabled("music", false)
        idle()
        assertEquals(listOf("started", "stopped"), music.calls)
        assertFalse(com.droiddeck.plugins.music.musicEnabled(ctx))
        assertFalse(PluginRegistry.routeLive("soundtracks"))
        assertEquals("soundtracks", PluginRoutes.entry(PluginRegistry.descriptor("music")!!))
    }

    @Test fun syncthingFollowsTheLauncherUntilItsProcessHasExited() {
        assertEquals(listOf("attach", "foreground false"), sync.calls)
        assertTrue(PluginRegistry.page("sync")!!.badge())
        assertEquals("storage", PluginRegistry.tabs.first { it.route == "sync" }.after)
        assertTrue(PluginRegistry.intercept(com.droiddeck.plugins.syncthing.SYNC_NAV))
        assertEquals("open", sync.calls.last())

        PluginRegistry.setEnabled("syncthing", false)
        settle("syncthing")
        assertEquals(listOf("detach", "await"), sync.calls.takeLast(2))
        assertEquals(PluginPhase.OFF, PluginRegistry.status("syncthing").phase)
        assertFalse(PluginRegistry.routeLive("sync"))
    }

    @Test fun aSyncthingThatWillNotExitLeavesThePluginInError() {
        sync.exits = false
        PluginRegistry.setEnabled("syncthing", false)
        settle("syncthing")
        assertEquals(PluginPhase.ERROR, PluginRegistry.status("syncthing").phase)
    }

    @Test fun recompsRowsOpenTheirPortAndShowTheBadge() {
        val provider = PluginRegistry.provider("recomps:pvz")!!
        assertEquals("recomps", provider.route("recomps:pvz"))
        assertEquals(listOf("pvz"), recomps.opened)
        assertTrue(provider.resume("{}"))
        assertEquals(listOf("{}"), recomps.resumed)
        assertTrue(PluginRegistry.page("recomps")!!.badge())
        assertEquals("stores", PluginRegistry.tabs.first { it.route == "recomps" }.after)
    }
}
