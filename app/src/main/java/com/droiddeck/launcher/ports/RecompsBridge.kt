package com.droiddeck.launcher.ports

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.droiddeck.launcher.ui.LocalPluginFrontEnd
import com.droiddeck.launcher.ui.PortsPage
import com.droiddeck.launcher.ui.PortsView
import com.droiddeck.plugins.recomps.RecompsFeature
import org.json.JSONObject

/** The Recomps plugin's view of the port catalogs, their page and their jobs in the shared download queue. */
internal object RecompsBridge : RecompsFeature {
    override val updates: Int get() = PortsState.updates.size

    override fun check(context: Context) = PortsState.checkInBackground(context)

    override fun open(portId: String) { PortsView.open = portId }

    override fun resume(context: Context, job: String): Boolean {
        PortsState.resumeStore(context, JSONObject(job))
        return true
    }

    @Composable
    override fun Page(modifier: Modifier) {
        val front = LocalPluginFrontEnd.current ?: return
        PortsPage(front.s, front.a, modifier)
    }
}
