package com.droiddeck.launcher.plugins

import com.droiddeck.plugin.PluginDescriptor
import com.droiddeck.plugins.example.ExampleDescriptor

/** The plugins this build ships, in the order the plugin manager lists them. Reading it starts nothing. */
internal object BundledPlugins {
    val descriptors: List<PluginDescriptor> by lazy {
        listOf(
            ExampleDescriptor,
        )
    }
}
