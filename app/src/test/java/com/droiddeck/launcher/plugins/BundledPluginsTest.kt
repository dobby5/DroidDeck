package com.droiddeck.launcher.plugins

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.plugin.PluginGate
import com.droiddeck.plugin.PluginPhase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private class Music : com.droiddeck.plugins.music.MusicFeature {
        val calls = mutableListOf<String>()
        override fun started(context: Context) { calls += "started" }
        override fun stopped(context: Context) { calls += "stopped" }
    }

    private val music = Music()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Before fun install() {
        ctx.getSharedPreferences(PluginGate.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        PluginRegistry.install(ctx, listOf(com.droiddeck.plugins.music.musicDescriptor { music }))
        idle()
    }

    @After fun tearDown() = PluginRegistry.uninstall()

    @Test fun theCatalogIsValidAndInOrder() {
        PluginRegistry.uninstall()
        installBundledPlugins(ctx)
        assertTrue(PluginRegistry.slots.all { it.rejected == null })
        assertEquals(listOf("music", "example", "recomps", "syncthing"), PluginRegistry.slots.map { it.descriptor.id })
        assertEquals(listOf("soundtracks", "hello", "recomps", "sync"), PluginRegistry.tabs.map { it.route })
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
}
