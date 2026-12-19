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
    val title: PluginText,
    val icon: ImageVector,
    val placement: Placement = Placement.MORE,
    /** The tab this one follows in a fresh layout; null puts it last. */
    val after: String? = null,
) {
    constructor(route: String, @StringRes title: Int, icon: ImageVector, placement: Placement = Placement.MORE, after: String? = null) :
        this(route, PluginText.Resource(title), icon, placement, after)
}

/** A Settings tab of the plugin's own, opened by `settings:<key>` and `droiddeck://settings/<key>`. */
class PluginSettingsSection(val key: String, val title: PluginText) {
    constructor(key: String, @StringRes title: Int) : this(key, PluginText.Resource(title))
}

/** A setting Settings search can find. It points at the plugin's section, or at Settings › Plugins without one. */
class PluginSearchEntry(val title: PluginText, val words: List<String> = emptyList()) {
    constructor(@StringRes title: Int, words: List<String> = emptyList()) : this(PluginText.Resource(title), words)
}

/**
 * Everything the host may know about a plugin without starting it. Reading a descriptor never starts work: only
 * [create] and the plugin's [DroidDeckPlugin.register] do.
 */
class PluginDescriptor(
    val id: String,
    val title: PluginText,
    val description: PluginText,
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
    constructor(
        id: String,
        @StringRes title: Int,
        @StringRes description: Int,
        enabledByDefault: Boolean,
        tabs: List<PluginTab> = emptyList(),
        routes: List<String> = emptyList(),
        settings: PluginSettingsSection? = null,
        search: List<PluginSearchEntry> = emptyList(),
        downloads: List<String> = emptyList(),
        create: () -> DroidDeckPlugin,
    ) : this(id, PluginText.Resource(title), PluginText.Resource(description), enabledByDefault, tabs, routes, settings, search, downloads, create)

    init {
        require(ID.matches(id)) { "plugin id '$id' must be lowercase letters and digits, separated by '.', '_' or '-'" }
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
        private val ID = Regex("[a-z][a-z0-9]*([._-][a-z0-9]+)*")
    }
}
