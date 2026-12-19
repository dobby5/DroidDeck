package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.plugins.PluginRegistry
import com.droiddeck.launcher.plugins.SettingRow
import com.droiddeck.launcher.plugins.Slot
import com.droiddeck.plugin.PluginPhase

/** A plugin the user tried to reach while it was off, and the route to open once it is on. */
internal object PluginOffer {
    var pending by mutableStateOf<Pair<String, String>?>(null)

    fun show(id: String, route: String) { pending = id to route }
}

/** Settings › Plugins: every bundled plugin with its switch, state and, for plugins without a section, its settings. */
@Composable
internal fun PluginsSettings(host: MenuHost) {
    PluginOfferBanner()
    SettingsGroup(stringResource(R.string.plugins_group)) {
        for (slot in PluginRegistry.slots) PluginRow(slot, host)
    }
    Note(stringResource(R.string.plugins_hint))
    for (slot in PluginRegistry.slots) {
        val d = slot.descriptor
        if (d.settings != null || slot.status.phase != PluginPhase.ACTIVE) continue
        if (PluginRegistry.rows(d.id).isEmpty() && PluginRegistry.content(d.id).isEmpty()) continue
        SettingsGroup(stringResource(R.string.plugins_settings, stringResource(d.title)), key = "plugin-${d.id}") { PluginSettingsRows(d.id, host) }
        PluginRegistry.content(d.id).forEach { it() }
    }
}

/** A plugin's own Settings tab: the rows the host draws, then what the plugin draws. */
@Composable
internal fun PluginSection(id: String, host: MenuHost, front: PluginFrontEnd) {
    if (PluginRegistry.rows(id).isNotEmpty()) {
        SettingsGroup(stringResource(PluginRegistry.descriptor(id)?.title ?: R.string.setup_tab_plugins)) { PluginSettingsRows(id, host) }
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalPluginFrontEnd provides front, LocalPluginMenuHost provides host) {
        PluginRegistry.content(id).forEach { it() }
    }
}

/** The settings page a plugin's own settings content is drawn in, for bridges that reuse the launcher's rows. */
internal val LocalPluginMenuHost = androidx.compose.runtime.staticCompositionLocalOf<MenuHost?> { null }

@Composable
private fun PluginOfferBanner() {
    val (id, route) = PluginOffer.pending ?: return
    val slot = PluginRegistry.slot(id) ?: return
    LaunchedEffect(slot.status.phase) {
        if (slot.status.phase == PluginPhase.ACTIVE) {
            PluginOffer.pending = null
            PluginRegistry.openRequest = route
        }
    }
    SettingsGroup(stringResource(R.string.plugins_offer_title)) {
        SettingsRow(stringResource(R.string.plugins_offer, stringResource(slot.descriptor.title)), stringResource(slot.descriptor.description)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton(stringResource(R.string.plugins_not_now), compact = true) { PluginOffer.pending = null }
                SecondaryButton(stringResource(R.string.plugins_turn_on), compact = true, modifier = Modifier.testTag("plugin-offer-$id")) {
                    if (slot.status.phase == PluginPhase.ERROR) PluginRegistry.retry(id) else PluginRegistry.setEnabled(id, true)
                }
            }
        }
    }
}

@Composable
private fun PluginRow(slot: Slot, host: MenuHost) {
    val d = slot.descriptor
    val status = slot.status
    val title = stringResource(d.title)
    val state = when (status.phase) {
        PluginPhase.STARTING -> stringResource(R.string.plugins_starting)
        PluginPhase.STOPPING -> if (status.waiting.isEmpty()) stringResource(R.string.plugins_stopping)
            else stringResource(R.string.plugins_waiting, status.waiting.map { stringResource(it) }.distinct().joinToString(", "))
        PluginPhase.ERROR -> stringResource(R.string.plugins_error, status.error ?: "")
        PluginPhase.ACTIVE, PluginPhase.OFF -> null
    }
    val hint = listOfNotNull(stringResource(d.description), stringResource(R.string.plugins_id, d.id), state).joinToString("\n")
    SettingsRow(title, hint, sideBySide = true) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (status.phase == PluginPhase.ERROR && slot.rejected == null) {
                SecondaryButton(stringResource(R.string.plugins_retry), compact = true, modifier = Modifier.testTag("plugin-retry-${d.id}")) { PluginRegistry.retry(d.id) }
            }
            ToggleSwitch(slot.choice, enabled = slot.rejected == null, label = title, modifier = Modifier.testTag("plugin-${d.id}")) { on ->
                host.open = null
                PluginRegistry.setEnabled(d.id, on)
            }
        }
    }
}

@Composable
private fun PluginSettingsRows(id: String, host: MenuHost) {
    for (row in PluginRegistry.rows(id)) {
        val summary = row.summary.takeIf { it != 0 }?.let { stringResource(it) }
        when (row) {
            is SettingRow.Toggle -> ToggleRow(host, "plugin-$id-${row.key}", stringResource(row.title), summary, row.value.value, sideBySide = true) { row.value.value = it }
            is SettingRow.Text -> {
                var editing by remember(row) { mutableStateOf(false) }
                val title = stringResource(row.title)
                SettingsRow(title, listOfNotNull(summary, row.value.value).joinToString("\n"), sideBySide = true) {
                    SecondaryButton(stringResource(R.string.plugins_edit), compact = true, modifier = Modifier.testTag("plugin-$id-${row.key}")) { editing = true }
                }
                if (editing) TextEntryDialog(title, row.value.value, onDismiss = { editing = false }) { row.value.value = it; editing = false }
            }
        }
    }
}

/** Shown where a page of a plugin that is off would be. */
@Composable
internal fun PluginOffPage(id: String, route: String, modifier: Modifier) {
    val d = PluginRegistry.descriptor(id) ?: return
    Column(modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PageHeader(stringResource(R.string.plugins_off_title, stringResource(d.title)))
        Note(stringResource(d.description))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(stringResource(R.string.plugins_open_manager)) {
                PluginOffer.show(id, route)
                SetupTabs.openSection = SettingsSection.PLUGINS
            }
        }
    }
}
