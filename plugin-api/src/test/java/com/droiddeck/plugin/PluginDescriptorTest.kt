package com.droiddeck.plugin

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginDescriptorTest {
    private val none = object : DroidDeckPlugin { override fun register(host: PluginHost) {} }

    private val emulators = PluginDescriptor(
        "emulators", 1, 2, true,
        tabs = listOf(PluginTab("roms", 3, Icons.Filled.Star)),
        routes = listOf("emu:", "rom:", "app:rom:"),
        settings = PluginSettingsSection("emulators", 4),
    ) { none }

    @Test fun ownsItsTabsPrefixesAndSettingsSection() {
        assertTrue(emulators.owns("roms"))
        assertTrue(emulators.owns("emu:retroarch"))
        assertTrue(emulators.owns("app:rom:abc"))
        assertTrue(emulators.owns("settings:emulators"))
        assertFalse(emulators.owns("app:123"))
        assertFalse(emulators.owns("emu"))
        assertFalse(emulators.owns("settings:launcher"))
        assertEquals(listOf("roms", "emu:", "rom:", "app:rom:", "settings:emulators"), emulators.claims)
    }

    @Test(expected = IllegalArgumentException::class) fun rejectsIdsThatAreNotLowercaseWords() {
        PluginDescriptor("Bad Id", 1, 2, true) { none }
    }

    @Test fun copyKeepsEverythingButTheFactory() {
        val other = object : DroidDeckPlugin { override fun register(host: PluginHost) {} }
        val copy = emulators.copy { other }
        assertEquals(emulators.claims, copy.claims)
        assertEquals(other, copy.create())
    }
}
