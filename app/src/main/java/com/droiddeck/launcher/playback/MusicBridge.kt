package com.droiddeck.launcher.playback

import android.content.Context
import com.droiddeck.launcher.plugins.PluginRegistry
import com.droiddeck.plugins.music.MUSIC_ID
import com.droiddeck.plugins.music.MusicFeature

/** The Music plugin's view of the soundtrack lists the launcher builds with its library, and of the player. */
internal object MusicBridge : MusicFeature {
    /** The launcher activity, while one exists: it rescans or clears its soundtracks. */
    @Volatile var onChanged: ((on: Boolean) -> Unit)? = null

    val active: Boolean get() = PluginRegistry.isActive(MUSIC_ID)

    override fun started(context: Context) { onChanged?.invoke(true) }

    override fun stopped(context: Context) {
        SoundtrackController.shutDown(context)
        onChanged?.invoke(false)
    }
}
