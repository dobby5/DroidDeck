package com.droiddeck.launcher.sync

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.droiddeck.launcher.ui.LocalPluginFrontEnd
import com.droiddeck.launcher.ui.SyncTabPage
import com.droiddeck.plugins.syncthing.SyncthingFeature

/** The Syncthing plugin's view of the native process, its service and its tab. */
internal object SyncthingBridge : SyncthingFeature {
    override val needsAttention: Boolean get() = Syncthing.needsAttention

    override fun attach(context: Context) = Syncthing.attach(context)

    override fun foreground(on: Boolean) = Syncthing.foreground(on)

    override fun detach(context: Context) = Syncthing.detach(context)

    override fun awaitStopped() = Syncthing.awaitStopped()

    override fun kill() = Syncthing.kill()

    override fun open() = Syncthing.requestOpen()

    @Composable
    override fun Page(modifier: Modifier) {
        val front = LocalPluginFrontEnd.current ?: return
        SyncTabPage(front.s, modifier)
    }
}
