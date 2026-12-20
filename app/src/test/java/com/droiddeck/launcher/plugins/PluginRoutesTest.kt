package com.droiddeck.launcher.plugins

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import com.droiddeck.plugin.DroidDeckPlugin
import com.droiddeck.plugin.PluginDescriptor
import com.droiddeck.plugin.PluginHost
import com.droiddeck.plugin.PluginSettingsSection
import com.droiddeck.plugin.PluginTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginRoutesTest {
    private val none = object : DroidDeckPlugin { override fun register(host: PluginHost) {} }

    private fun d(id: String, tabs: List<String> = emptyList(), routes: List<String> = emptyList(), settings: String? = null) =
        PluginDescriptor(id, 1, 1, true, tabs.map { PluginTab(it, 1, Icons.Filled.Star) }, routes, settings?.let { PluginSettingsSection(it, 1) }) { none }

    @Test fun prefixesOverlapTheRoutesUnderThem() {
        assertTrue(PluginRoutes.overlap("rom:", "rom:a:b"))
        assertTrue(PluginRoutes.overlap("rom:", "rom:x:"))
        assertFalse(PluginRoutes.overlap("rom:", "romance"))
        assertFalse(PluginRoutes.overlap("sound:", "soundtracks"))
        assertTrue(PluginRoutes.overlap("backup", "backup"))
    }

    @Test fun pluginsMayNarrowCorePrefixesButNotTakeCoreRoutes() {
        assertNull(PluginRoutes.conflict(d("emulators", routes = listOf("app:rom:", "emu:", "rom:"), settings = "emulators"), emptyList()))
        assertEquals("app:", PluginRoutes.conflict(d("a", routes = listOf("app:")), emptyList()))
        assertEquals("app:1", PluginRoutes.conflict(d("a", routes = listOf("app:1")), emptyList()))
        assertEquals("games", PluginRoutes.conflict(d("a", tabs = listOf("games")), emptyList()))
        assertEquals("settings:overview", PluginRoutes.conflict(d("a", settings = "overview"), emptyList()))
        assertEquals("setup:", PluginRoutes.conflict(d("a", routes = listOf("setup:")), emptyList()))
        assertNull(PluginRoutes.conflict(d("backup", tabs = listOf("backup"), routes = listOf("setup:backup")), emptyList()))
    }

    @Test fun twoPluginsCannotClaimTheSameRoutes() {
        val music = d("music", tabs = listOf("soundtracks"), routes = listOf("sound:"))
        assertEquals("sound:", PluginRoutes.conflict(d("other", routes = listOf("sound:")), listOf(music)))
        assertEquals("sound:1", PluginRoutes.conflict(d("other", routes = listOf("sound:1")), listOf(music)))
        assertNull(PluginRoutes.conflict(d("other", routes = listOf("sounds:")), listOf(music)))
        assertEquals("x", PluginRoutes.conflict(d("twice", tabs = listOf("x"), routes = listOf("x")), emptyList()))
    }
}
