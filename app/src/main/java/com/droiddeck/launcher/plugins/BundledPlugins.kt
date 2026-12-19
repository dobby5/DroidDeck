package com.droiddeck.launcher.plugins

import android.content.Context
import com.droiddeck.launcher.addons.AddonManager
import com.droiddeck.plugin.PluginDescriptor
import com.droiddeck.launcher.playback.MusicBridge
import com.droiddeck.launcher.ports.RecompsBridge
import com.droiddeck.launcher.sync.SyncthingBridge
import com.droiddeck.launcher.ui.EmulatorsBridge
import com.droiddeck.plugins.emulators.emulatorsDescriptor
import com.droiddeck.plugins.music.musicDescriptor
import com.droiddeck.plugins.recomps.recompsDescriptor
import com.droiddeck.plugins.syncthing.syncthingDescriptor

/** The plugins this build ships, in the order the plugin manager lists them. Reading it starts nothing. */
internal object BundledPlugins {
    val descriptors: List<PluginDescriptor> by lazy {
        listOf(
            emulatorsDescriptor { EmulatorsBridge },
            recompsDescriptor { RecompsBridge },
            musicDescriptor { MusicBridge },
            syncthingDescriptor { SyncthingBridge },
        )
    }

    /** The compiled plugins followed by the installed add-ons; prepares the add-on installation first. */
    fun all(context: Context): List<PluginDescriptor> = descriptors + AddonManager.init(context)
}
