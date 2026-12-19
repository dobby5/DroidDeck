package com.droiddeck.launcher.plugins

import android.content.Context
import com.droiddeck.plugin.DroidDeckPlugin
import com.droiddeck.plugin.PluginHost

/** Installs the bundled catalog with plugins that register nothing, so tabs and routes exist without starting features. */
internal fun installBundledPlugins(context: Context) {
    PluginRegistry.install(context, BundledPlugins.all(context).map { d ->
        d.copy { object : DroidDeckPlugin { override fun register(host: PluginHost) {} } }
    })
}
