package com.droiddeck.plugin

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.vector.ImageVector

/** Where a plugin's tab sits in a fresh tab layout. Users can move it afterwards. */
enum class Placement { BAR, MORE, HIDDEN }

/**
 * A tab the plugin owns. It is part of the saved tab layout even while the plugin is off, so a disabled plugin keeps
 * its place when the user reorders the other tabs.
 */
class PluginTab(
    val route: String,
    @StringRes val title: Int,
    val icon: ImageVector,
    val placement: Placement = Placement.MORE,
    /** The tab this one follows in a fresh layout; null puts it last. */
    val after: String? = null,
)

/** A Settings tab of the plugin's own, opened by `settings:<key>` and `droiddeck://settings/<key>`. */
class PluginSettingsSection(val key: String, @StringRes val title: Int)

/** A setting Settings search can find. It points at the plugin's section, or at Settings › Plugins without one. */
class PluginSearchEntry(@StringRes val title: Int, val words: List<String> = emptyList())

/**
 * Everything the host may know about a plugin without starting it. Reading a descriptor never starts work: only
 * [create] and the plugin's [DroidDeckPlugin.register] do.
 */
class PluginDescriptor(
    val id: String,
    @StringRes val title: Int,
    @StringRes val description: Int,
    val enabledByDefault: Boolean,
    val tabs: List<PluginTab> = emptyList(),
    /** Further routes the plugin owns: an entry ending in `:` is a prefix (`rom:`), any other an exact route. */
    val routes: List<String> = emptyList(),
    val settings: PluginSettingsSection? = null,
    val search: List<PluginSearchEntry> = emptyList(),
    /**
     * Origins of the plugin's rows in the shared download queue (`recomps` for `recomps:<port>`). The host pauses
     * them when the plugin turns off and holds their saved jobs until it is on again.
     */
    val downloads: List<String> = emptyList(),
    val create: () -> DroidDeckPlugin,
) {
    init {
        require(ID.matches(id)) { "plugin id '$id' must be lowercase letters, digits and dashes" }
        require(downloads.none { ':' in it }) { "download origins of '$id' are given without the ':'" }
    }

    /** Every exact route and prefix this plugin claims, for the host's conflict check. */
    val claims: List<String>
        get() = tabs.map { it.route } + routes + listOfNotNull(settings?.let { "settings:${it.key}" })

    fun owns(route: String): Boolean = claims.any { if (it.endsWith(':')) route.startsWith(it) else route == it }

    /** Whether a download queue row with [origin] (`<origin>:<detail>`) belongs to this plugin. */
    fun ownsDownload(origin: String): Boolean = origin.substringBefore(':') in downloads

    fun copy(create: () -> DroidDeckPlugin): PluginDescriptor =
        PluginDescriptor(id, title, description, enabledByDefault, tabs, routes, settings, search, downloads, create)

    companion object {
        private val ID = Regex("[a-z][a-z0-9-]*")
    }
}
