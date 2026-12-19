package com.droiddeck.plugins.music

import android.content.Context
import com.droiddeck.plugin.DroidDeckPlugin
import com.droiddeck.plugin.Placement
import com.droiddeck.plugin.PluginDescriptor
import com.droiddeck.plugin.PluginGate
import com.droiddeck.plugin.PluginHost
import com.droiddeck.plugin.PluginTab

const val MUSIC_ID = "music"
const val MUSIC_TAB = "soundtracks"
const val SOUND_PREFIX = "sound:"

/**
 * Whether Music is turned on, from its saved choice. For the playback service, which other apps and the system can
 * start; it keeps playback off while Music is off.
 */
fun musicEnabled(context: Context): Boolean = PluginGate.enabled(context, MUSIC_ID, true)

/**
 * What the app gives the Music plugin. The soundtracks tab shares the library's page with Games, so the app keeps
 * drawing it; the plugin decides whether soundtracks are listed and whether anything plays.
 */
interface MusicFeature {
    /** Lists soundtracks and the user's music again. */
    fun started(context: Context)

    /** Stops playback, releases the player, its session and notification, and takes music out of every view. */
    fun stopped(context: Context)
}

fun musicDescriptor(feature: () -> MusicFeature) = PluginDescriptor(
    id = MUSIC_ID,
    title = R.string.rail_music,
    description = R.string.music_plugin_description,
    enabledByDefault = true,
    tabs = listOf(PluginTab(MUSIC_TAB, R.string.rail_music, SoundtrackIcon, Placement.MORE, after = "recomps")),
    routes = listOf(SOUND_PREFIX),
    create = { MusicPlugin(feature()) },
)

class MusicPlugin(private val feature: MusicFeature) : DroidDeckPlugin {
    private var context: Context? = null

    override fun register(host: PluginHost) {
        context = host.context
        feature.started(host.context)
    }

    override suspend fun stop() {
        context?.let(feature::stopped)
    }
}
