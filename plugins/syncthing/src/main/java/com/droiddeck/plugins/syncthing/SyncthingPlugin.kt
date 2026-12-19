package com.droiddeck.plugins.syncthing

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Sync
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.droiddeck.plugin.DroidDeckPlugin
import com.droiddeck.plugin.Placement
import com.droiddeck.plugin.PluginDescriptor
import com.droiddeck.plugin.PluginHost
import com.droiddeck.plugin.PluginTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val SYNCTHING_ID = "syncthing"
const val SYNC_TAB = "sync"

/** Where Syncthing's notification leads. */
const val SYNC_NAV = "setup:sync"

/**
 * What the app gives the Syncthing plugin: the native process with its configuration, service and pages. Whether
 * it syncs while the plugin is on still follows the user's Syncthing settings.
 */
interface SyncthingFeature {
    /** Problems the tab's badge shows; read in composition. */
    val needsAttention: Boolean

    /** Follows the run mode, Wi-Fi and the launcher's visibility from now on. */
    fun attach(context: Context)

    fun foreground(on: Boolean)

    /** Stops the service and the native process and unregisters its callbacks. */
    fun detach(context: Context)

    /** Blocks until the process has gone; false when it is still running. */
    fun awaitStopped(): Boolean

    /** Ends the native process at once. */
    fun kill()

    /** Opens the Syncthing tab, as its notification asks. */
    fun open()

    @Composable
    fun Page(modifier: Modifier)
}

fun syncthingDescriptor(feature: () -> SyncthingFeature) = PluginDescriptor(
    id = SYNCTHING_ID,
    title = R.string.rail_sync,
    description = R.string.syncthing_plugin_description,
    enabledByDefault = true,
    tabs = listOf(PluginTab(SYNC_TAB, R.string.rail_sync, Icons.Filled.Sync, Placement.MORE, after = "storage")),
    routes = listOf(SYNC_NAV),
    create = { SyncthingPlugin(feature()) },
)

class SyncthingPlugin(private val feature: SyncthingFeature) : DroidDeckPlugin {
    private var context: Context? = null

    override fun register(host: PluginHost) {
        context = host.context
        host.navigation.page(SYNC_TAB, badge = { feature.needsAttention }) { modifier -> feature.Page(modifier) }
        host.navigation.intercept(SYNC_NAV) { feature.open(); true }
        host.onCrash(feature::kill)
        feature.attach(host.context)
        host.scope.launch { host.events.foreground.collect(feature::foreground) }
    }

    override suspend fun stop() {
        val context = context ?: return
        feature.detach(context)
        val stopped = withContext(Dispatchers.IO) { feature.awaitStopped() }
        check(stopped) { "Syncthing did not exit" }
    }
}
