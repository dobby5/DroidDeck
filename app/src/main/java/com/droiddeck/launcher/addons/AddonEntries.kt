package com.droiddeck.launcher.addons

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.droiddeck.launcher.plugins.PluginRegistry
import java.io.File

/**
 * Entries add-ons contribute through `app.entries`: Library entries, which sort into All, Favorites, search and the
 * add-on's own Library tab, and Desktop dock cards. They live while the add-on runs.
 */
internal object AddonEntries {
    const val PREFIX = "addon:"

    /** An app's icon, drawn for the image source `package:<name>` by [AddonImages.AppIconFetcher]. */
    data class AppIcon(val packageName: String)

    class Item(
        val addon: String,
        val id: String,
        val title: String,
        /** A [File], an [AppIcon] or null. */
        val image: Any?,
        val wide: Any?,
        val group: String?,
        val badge: String?,
        val installed: Boolean,
        val screen: String?,
        val params: Map<String, Any?>,
        val subtitle: String? = null,
        val progress: Int? = null,
        val available: Boolean = false,
        val emulator: String? = null,
        val action: String? = null,
    ) {
        val key: String get() = key(addon, id)
        val source: String get() = source(addon)
    }

    var library by mutableStateOf<Map<String, List<Item>>>(emptyMap())
        private set
    var desktop by mutableStateOf<Map<String, List<Item>>>(emptyMap())
        private set
    /** The Library tab label of each add-on with entries, by source. */
    var labels by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    private val main = Handler(Looper.getMainLooper())

    fun key(addon: String, id: String) = "$PREFIX$addon:$id"
    fun source(addon: String) = "$PREFIX$addon"

    fun libraryItems(): List<Item> = library.values.flatten()

    /** The Library tabs of add-ons, in the order of their labels. */
    fun libraryTabs(): List<String> = library.filterValues { it.isNotEmpty() }.keys.map(::source).sortedBy { labels[it]?.lowercase() ?: it }

    fun isTab(source: String) = source.startsWith(PREFIX) && library[source.removePrefix(PREFIX)]?.isNotEmpty() == true

    fun item(key: String): Item? {
        if (!key.startsWith(PREFIX)) return null
        val rest = key.removePrefix(PREFIX)
        val addon = rest.substringBefore(':')
        return library[addon]?.firstOrNull { it.key == key } ?: desktop[addon]?.firstOrNull { it.key == key }
    }

    fun set(addon: String, shelf: String, items: List<Item>, label: String?) = main.post {
        when (shelf) {
            LIBRARY -> {
                library = library + (addon to items)
                labels = if (label == null) labels - source(addon) else labels + (source(addon) to label)
            }
            else -> desktop = desktop + (addon to items)
        }
    }

    fun clear(addon: String) = main.post {
        library = library - addon
        desktop = desktop - addon
        labels = labels - source(addon)
    }

    /** Opens [item]'s screen as a page that goes back to [parent], or calls its action. */
    fun activate(item: Item, parent: String) {
        val inst = AddonManager.running[item.addon] ?: return
        when {
            item.action != null -> inst.call(item.action, mapOf("id" to item.id))
            item.screen != null -> runCatching { inst.push(item.screen, item.params, parent) }.onSuccess { PluginRegistry.openRequest = it }
        }
    }

    const val LIBRARY = "library"
    const val DESKTOP = "desktop"
}
