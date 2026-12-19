package com.droiddeck.launcher.ui

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.plugins.PluginRegistry
import com.droiddeck.plugins.emulators.EMULATORS_ID
import com.droiddeck.plugins.emulators.EMULATOR_PREFIX
import com.droiddeck.plugins.emulators.EmulatorsFeature

/** The Emulators plugin's view of the emulator and ROM lists the launcher builds with its library. */
internal object EmulatorsBridge : EmulatorsFeature {
    /** The launcher activity, while one exists: it rebuilds or clears its emulator and ROM lists. */
    @Volatile var onChanged: ((on: Boolean) -> Unit)? = null

    val active: Boolean get() = PluginRegistry.isActive(EMULATORS_ID)

    override fun started(context: Context) { onChanged?.invoke(true) }

    override fun stopped(context: Context) { onChanged?.invoke(false) }

    override fun route(origin: String) = EMULATOR_PREFIX + origin.substringAfter(':')

    @Composable
    private fun Scrolled(modifier: Modifier, content: @Composable () -> Unit) {
        val narrow = LocalNarrowPane.current
        Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = if (narrow) 16.dp else 22.dp, vertical = if (narrow) 12.dp else 18.dp)) {
            content()
        }
    }

    @Composable
    override fun Emulator(route: String, modifier: Modifier) {
        val front = LocalPluginFrontEnd.current ?: return
        Scrolled(modifier) {
            val e = front.s.emulators.firstOrNull { EMULATOR_PREFIX + it.id == route }
            if (e == null) Note(stringResource(R.string.content_not_installed)) else EmulatorPage(e, front.s, front.a, front.onSelect)
        }
    }

    @Composable
    override fun Rom(route: String, modifier: Modifier) {
        val front = LocalPluginFrontEnd.current ?: return
        Scrolled(modifier) {
            val pair = romFor(front.s, route)
            if (pair == null) Note(stringResource(R.string.content_rom_gone)) else {
                val (e, g) = pair
                val lead = remember { androidx.compose.ui.focus.FocusRequester() }
                RomDetail(g.id, front.s, front.a, lead, e.name, onBack = { front.onSelect(EMULATOR_PREFIX + e.id) }, onSelect = front.onSelect, prefer = e.id)
            }
        }
    }

    @Composable
    override fun Settings() {
        val front = LocalPluginFrontEnd.current ?: return
        val host = LocalPluginMenuHost.current ?: return
        EmulatorSettings(front.s, front.a, host)
    }
}
