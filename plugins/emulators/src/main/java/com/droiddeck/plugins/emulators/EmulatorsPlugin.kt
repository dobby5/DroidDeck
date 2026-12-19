package com.droiddeck.plugins.emulators

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.droiddeck.plugin.DownloadProvider
import com.droiddeck.plugin.DroidDeckPlugin
import com.droiddeck.plugin.PluginDescriptor
import com.droiddeck.plugin.PluginGate
import com.droiddeck.plugin.PluginHost
import com.droiddeck.plugin.PluginSearchEntry
import com.droiddeck.plugin.PluginSettingsSection

const val EMULATORS_ID = "emulators"
const val EMULATOR_PREFIX = "emu:"
const val ROM_PREFIX = "rom:"
const val LIBRARY_ROM_PREFIX = "app:rom:"
const val EMULATORS_ORIGIN = "emulators"

/**
 * Whether Emulators is turned on, from its saved choice. For the ROM providers and receivers Android may start before
 * the launcher is up; they neither list nor open anything while it is off.
 */
fun emulatorsEnabled(context: Context): Boolean = PluginGate.enabled(context, EMULATORS_ID, true)

/**
 * What the app gives the Emulators plugin: the emulator and ROM lists it builds with the library, their pages and
 * settings, and the update checks. The plugin decides when they run.
 */
interface EmulatorsFeature {
    /** Lists emulators and ROMs in the library and on the Desktop page again. */
    fun started(context: Context)

    /** Takes emulators and ROMs out of the library and the Desktop page and stops scans, art fetches and checks. */
    fun stopped(context: Context)

    /** The route a download row of an Android emulator install opens. */
    fun route(origin: String): String

    @Composable
    fun Emulator(route: String, modifier: Modifier)

    @Composable
    fun Rom(route: String, modifier: Modifier)

    @Composable
    fun Settings()
}

fun emulatorsDescriptor(feature: () -> EmulatorsFeature) = PluginDescriptor(
    id = EMULATORS_ID,
    title = R.string.emulators_plugin_title,
    description = R.string.emulators_plugin_description,
    enabledByDefault = true,
    routes = listOf(EMULATOR_PREFIX, ROM_PREFIX, LIBRARY_ROM_PREFIX),
    settings = PluginSettingsSection(EMULATORS_ID, R.string.setup_tab_emulators),
    search = listOf(
        PluginSearchEntry(R.string.emu_roms_title, listOf("roms", "folder", "games", "retroarch")),
        PluginSearchEntry(R.string.emu_updates_interval, listOf("update", "emulator", "android")),
        PluginSearchEntry(R.string.emu_updates_check, listOf("update", "emulator", "android")),
    ),
    downloads = listOf(EMULATORS_ORIGIN),
    create = { EmulatorsPlugin(feature()) },
)

class EmulatorsPlugin(private val feature: EmulatorsFeature) : DroidDeckPlugin {
    private var context: Context? = null

    override fun register(host: PluginHost) {
        context = host.context
        host.navigation.detail(EMULATOR_PREFIX, parent = "desktop", padded = false) { route, modifier -> feature.Emulator(route, modifier) }
        host.navigation.detail(
            ROM_PREFIX, parent = "desktop", back = { EMULATOR_PREFIX + it.removePrefix(ROM_PREFIX).substringBefore(':') }, padded = false,
        ) { route, modifier -> feature.Rom(route, modifier) }
        host.settings.content { feature.Settings() }
        host.downloads.provider(EMULATORS_ORIGIN, object : DownloadProvider {
            override val label = R.string.setup_tab_emulators
            override fun route(origin: String) = feature.route(origin)
        })
        feature.started(host.context)
    }

    override suspend fun stop() {
        context?.let(feature::stopped)
    }
}
