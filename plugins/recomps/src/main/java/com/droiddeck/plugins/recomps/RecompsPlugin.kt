package com.droiddeck.plugins.recomps

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.droiddeck.plugin.DownloadProvider
import com.droiddeck.plugin.DroidDeckPlugin
import com.droiddeck.plugin.Placement
import com.droiddeck.plugin.PluginDescriptor
import com.droiddeck.plugin.PluginHost
import com.droiddeck.plugin.PluginTab
import kotlinx.coroutines.launch

const val RECOMPS_ID = "recomps"
const val RECOMPS_TAB = "recomps"
const val RECOMPS_ORIGIN = "recomps"

/**
 * What the app gives the Recomps plugin: the port catalogs, their page and their queue jobs. The plugin decides when
 * they run; the app keeps the code they share with the stores and the download queue.
 */
interface RecompsFeature {
    /** Ports with an update waiting. Read in composition, it keeps the tab's badge current. */
    val updates: Int

    /** Checks the catalogs for updates when the last check is old enough. */
    fun check(context: Context)

    /** Opens [portId]'s page the next time the tab is drawn. */
    fun open(portId: String)

    /** Queues a copy or store download saved before a restart again; false drops it. */
    fun resume(context: Context, job: String): Boolean

    @Composable
    fun Page(modifier: Modifier)
}

fun recompsDescriptor(feature: () -> RecompsFeature) = PluginDescriptor(
    id = RECOMPS_ID,
    title = R.string.rail_ports,
    description = R.string.recomps_description,
    enabledByDefault = true,
    tabs = listOf(PluginTab(RECOMPS_TAB, R.string.rail_ports, Icons.Filled.DataObject, Placement.MORE, after = "stores")),
    downloads = listOf(RECOMPS_ORIGIN),
    create = { RecompsPlugin(feature()) },
)

class RecompsPlugin(private val feature: RecompsFeature) : DroidDeckPlugin {
    override fun register(host: PluginHost) {
        host.navigation.page(RECOMPS_TAB, badge = { feature.updates > 0 }) { modifier -> feature.Page(modifier) }
        host.downloads.provider(RECOMPS_ORIGIN, object : DownloadProvider {
            override val label = R.string.rail_ports

            override fun route(origin: String): String {
                origin.substringAfter(':', "").takeIf { it.isNotEmpty() }?.let(feature::open)
                return RECOMPS_TAB
            }

            override fun resume(job: String) = feature.resume(host.context, job)
        })
        host.scope.launch { host.events.foreground.collect { if (it) feature.check(host.context) } }
    }
}
