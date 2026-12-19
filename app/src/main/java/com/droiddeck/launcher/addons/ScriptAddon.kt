package com.droiddeck.launcher.addons

import android.os.Handler
import android.os.Looper
import androidx.compose.ui.Modifier
import com.droiddeck.addons.format.Manifest
import com.droiddeck.addons.install.Installation
import com.droiddeck.addons.runtime.AddonInstance
import com.droiddeck.launcher.plugins.PluginHostImpl
import com.droiddeck.launcher.plugins.SettingRow
import com.droiddeck.plugin.DownloadProvider
import com.droiddeck.plugin.DroidDeckPlugin
import com.droiddeck.plugin.PluginHost
import com.droiddeck.plugin.PluginText
import com.droiddeck.plugin.PluginValue

/**
 * An installed add-on as a plugin: [load] verifies the package and runs its scripts on the add-on's thread, [register]
 * shows its navigation entries, screens and settings, and [stop] ends the instance with everything it registered.
 */
internal class ScriptAddon(private val id: String) : DroidDeckPlugin {
    private var instance: AddonInstance? = null

    override suspend fun load(host: PluginHost) {
        val entry = AddonManager.installation.get(id) ?: error("$id is not installed")
        val inst = AddonManager.newInstance(id)
        val start = when (entry.pending) {
            Installation.PENDING_INSTALL -> AddonInstance.Start.INSTALL
            Installation.PENDING_UPDATE -> AddonInstance.Start.UPDATE
            else -> AddonInstance.Start.LOAD
        }
        inst.load(start, entry.previous)
        instance = inst
    }

    override fun register(host: PluginHost) {
        val inst = instance ?: error("$id was not loaded")
        val m = inst.manifest
        val home = m.navigation.firstOrNull()?.id ?: "setup"
        for (nav in m.navigation) {
            host.navigation.page(
                nav.id,
                badge = { inst.badges[nav.id] == true },
                count = { (inst.badges[nav.id] as? Number)?.toInt() ?: 0 },
            ) { modifier -> AddonPage(inst, nav.screen, emptyMap(), nav.id, modifier) }
        }
        host.navigation.detail(
            id + AddonInstance.ROUTE,
            parent = home,
            back = { route -> inst.entry(route)?.parent ?: home },
        ) { route, modifier ->
            val e = inst.entry(route)
            if (e == null) AddonGone(modifier) else AddonPage(inst, e.screen, e.params, route, modifier)
        }
        if ("downloads" in m.permissions) {
            host.downloads.provider(id, object : DownloadProvider {
                override val title = PluginText.Provided { inst.resolve(m.name) }
                override fun route(origin: String) = home
            })
        }
        val impl = host as? PluginHostImpl
        for (spec in m.settings) impl?.row(row(inst, spec))
        m.settingsScreen?.let { screen -> host.settings.content { AddonPage(inst, screen, emptyMap(), "settings:$id", Modifier, embedded = true) } }
        AddonManager.started(id, inst)
        Handler(Looper.getMainLooper()).post { if (host.active) inst.enabled() }
    }

    override suspend fun stop() {
        val inst = instance ?: return
        instance = null
        AddonManager.stopped(id)
        inst.unload()
    }

    private fun row(inst: AddonInstance, spec: Manifest.SettingSpec): SettingRow {
        val title = PluginText.Provided { inst.resolve(spec.title) }
        val summary = spec.summary?.let { s -> PluginText.Provided { inst.resolve(s) } }
        fun <T> value(read: (Any?) -> T): PluginValue<T> = object : PluginValue<T> {
            override var value: T
                get() = read(inst.settings.values[spec.key])
                set(v) { runCatching { inst.setSetting(spec.key, v) } }
        }
        return when (spec.type) {
            "toggle" -> SettingRow.Toggle(spec.key, title, summary, value { it == true })
            "number" -> SettingRow.Number(spec.key, title, summary, value { (it as? Number)?.toDouble() ?: 0.0 }, spec.min, spec.max)
            "choice" -> SettingRow.Choice(spec.key, title, summary, value { it }, spec.options.map { o -> o.value to PluginText.Provided { inst.resolve(o.label) } })
            else -> SettingRow.Text(spec.key, title, summary, value { it as? String ?: "" })
        }
    }
}
