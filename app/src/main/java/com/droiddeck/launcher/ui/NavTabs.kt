package com.droiddeck.launcher.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.droiddeck.launcher.agent.AgentHost
import com.droiddeck.launcher.plugins.PluginRegistry
import com.droiddeck.launcher.session.SessionPrefs
import com.droiddeck.plugin.Placement
import com.droiddeck.plugin.PluginTab

internal enum class TabPlace { BAR, MORE, HIDDEN }

internal object DeveloperTools {
    var on by mutableStateOf(false)
        private set

    fun load(context: Context) {
        on = SessionPrefs.developerTools(context)
        DevPreview.shortcuts = SessionPrefs.previewShortcuts(context)
    }

    fun set(context: Context, enabled: Boolean) {
        on = enabled
        SessionPrefs.setDeveloperTools(context, enabled)
    }
}

internal object NavTabs {
    const val MORE = "more"
    val CORE = listOf("steam", "desktop", "games", "frozen", "downloads", "setup", "updates", "stores", "components", "storage", "decky", "boot-movies", "npu", "companions", "nexus", "android-apps", "agent")
    private val CORE_SHELVED = setOf("frozen", "stores", "components", "storage", "decky", "boot-movies", "npu", "companions", "nexus", "agent")
    private val CORE_HIDDEN = setOf("android-apps", "agent")
    private val CORE_SHELVED_WHEN_NEW = setOf("frozen", "storage", "decky", "boot-movies", "npu", "companions", "nexus", "agent")
    private val OLD_ORDER = listOf("steam", "games", "soundtracks", "stores", "downloads", "desktop", "agent", "components", "android-apps", "storage", "sync", "setup", "updates")
    private val OLD_SHELVED = setOf("soundtracks", "agent", "storage", "sync")
    private const val LAYOUT_VERSION = 3

    /** Every tab the layout knows: the core tabs and each bundled plugin's, whether that plugin runs or not. */
    val ALL: List<String> get() = withPlugins(CORE, PluginRegistry.tabs)
    val DEFAULT_SHELVED: Set<String> get() = CORE_SHELVED + pluginTabs(Placement.MORE)
    val DEFAULT_HIDDEN: Set<String> get() = CORE_HIDDEN + pluginTabs(Placement.HIDDEN)
    private val SHELVED_WHEN_NEW: Set<String> get() = CORE_SHELVED_WHEN_NEW + pluginTabs(Placement.MORE)

    private fun pluginTabs(placement: Placement) = PluginRegistry.tabs.filter { it.placement == placement }.map { it.route }.toSet()

    fun withPlugins(core: List<String>, tabs: List<PluginTab>): List<String> {
        val out = core.toMutableList()
        var waiting = tabs.filter { it.route !in out }.distinctBy { it.route }
        while (waiting.isNotEmpty()) {
            val (ready, rest) = waiting.partition { it.after == null || it.after in out }
            if (ready.isEmpty()) break
            for (tab in ready) {
                val at = tab.after?.let(out::indexOf) ?: -1
                if (at >= 0) out.add(at + 1, tab.route) else out.add(tab.route)
            }
            waiting = rest
        }
        waiting.forEach { out.add(it.route) }
        return out
    }

    var order by mutableStateOf(ALL)
        private set
    var shelved by mutableStateOf(emptySet<String>())
        private set
    var hidden by mutableStateOf(emptySet<String>())
        private set

    fun load(context: Context) {
        migrate(context)
        val saved = SessionPrefs.navTabOrder(context)
        order = arrange(saved)
        shelved = (SessionPrefs.navTabShelved(context) ?: DEFAULT_SHELVED).intersect(ALL.toSet()) +
            if (saved.isEmpty()) emptySet() else SHELVED_WHEN_NEW - saved.toSet()
        hidden = (SessionPrefs.navTabHidden(context) ?: DEFAULT_HIDDEN).intersect(ALL.toSet()) - "setup"
    }

    /** Adds the tabs [ALL] gained since [order] was read, each at its default place; for previews that install plugins late. */
    internal fun includeNew() { order = arrange(order) }

    /**
     * Follows tabs that came or went while the app runs, such as an add-on's: new ones take their default place, and
     * the order drops the ones that left.
     */
    fun tabsChanged(context: Context) {
        val known = order.toSet()
        val fresh = ALL.filter { it !in known }
        order = arrange(order)
        shelved = shelved + fresh.filter { it in DEFAULT_SHELVED }
        hidden = hidden + fresh.filter { it in DEFAULT_HIDDEN }
        SessionPrefs.setNavTabOrder(context, order)
        SessionPrefs.setNavTabShelved(context, shelved)
        SessionPrefs.setNavTabHidden(context, hidden)
    }

    fun reset(context: Context) {
        order = ALL
        shelved = DEFAULT_SHELVED
        hidden = DEFAULT_HIDDEN
        SessionPrefs.setNavTabOrder(context, order)
        SessionPrefs.setNavTabShelved(context, shelved)
        SessionPrefs.setNavTabHidden(context, hidden)
    }

    fun isDefault(): Boolean = order == ALL && shelved == DEFAULT_SHELVED && hidden == DEFAULT_HIDDEN

    // Before layout 2, switches for game stores, soundtracks and the agent tab, and the home-screen requirement for Apps,
    // decided which tabs existed. A layout someone had already touched keeps showing what it showed then.
    // Layout 3 moved Frozen under More, where it stays when freezing is off.
    private fun migrate(context: Context) {
        val version = SessionPrefs.navTabLayoutVersion(context)
        if (version >= LAYOUT_VERSION) return
        val legacy = SessionPrefs.legacyTabSwitches(context)
        if (version < 2 && legacy.touched) {
            if (SessionPrefs.navTabOrder(context).isEmpty()) SessionPrefs.setNavTabOrder(context, OLD_ORDER)
            if (SessionPrefs.navTabShelved(context) == null) SessionPrefs.setNavTabShelved(context, OLD_SHELVED)
            val hide = (SessionPrefs.navTabHidden(context) ?: emptySet()).toMutableSet()
            if (!legacy.stores) hide += setOf("stores", "downloads")
            if (!legacy.soundtracks) hide += "soundtracks"
            if (!legacy.agent) hide += "agent"
            if (!com.droiddeck.launcher.HomeApp.isHomeScreenEnabled(context) || !com.droiddeck.launcher.HomeApp.isDefault(context)) hide += "android-apps"
            SessionPrefs.setNavTabHidden(context, hide)
        }
        SessionPrefs.navTabShelved(context)?.let { SessionPrefs.setNavTabShelved(context, it + "frozen") }
        SessionPrefs.finishTabSwitchMigration(context, LAYOUT_VERSION)
    }

    fun arrange(saved: List<String>): List<String> {
        val listed = saved.filter { it in ALL }.distinct()
        val missing = ALL.filterNot { it in listed }
        val out = listed.toMutableList()
        for (key in missing) {
            val before = ALL.subList(0, ALL.indexOf(key)).lastOrNull { it in out }
            out.add(if (before == null) 0 else out.indexOf(before) + 1, key)
        }
        return out
    }

    fun available(s: FrontEndState, key: String): Boolean = when (key) {
        "agent" -> AgentHost.available
        COMPANIONS_TAB -> s.dualScreenDevice
        // Nexus Mods allows a public app only with an OAuth client it registered.
        NEXUS_TAB -> com.droiddeck.launcher.nexus.NexusOAuth.available
        else -> PluginRegistry.routeLive(key)
    }

    // Apps only has content when DroidDeck is the home app, so it follows that state on each change and
    // otherwise stays wherever the user put it.
    fun syncHomeApps(context: Context, homeSelected: Boolean) {
        val seen = SessionPrefs.appsTabHomeSeen(context)
        SessionPrefs.setAppsTabHomeSeen(context, homeSelected)
        if (seen == homeSelected || (seen == null && !homeSelected)) return
        setHidden(context, "android-apps", !homeSelected)
    }

    fun hideable(key: String) = key != "setup"

    fun place(s: FrontEndState, key: String): TabPlace = when {
        key in hidden -> TabPlace.HIDDEN
        key in shelved -> TabPlace.MORE
        else -> TabPlace.BAR
    }

    fun listed(s: FrontEndState) = order.filter { available(s, it) }

    fun more(s: FrontEndState) = listed(s).filter { place(s, it) == TabPlace.MORE }

    fun bar(s: FrontEndState): List<String> = listed(s).filter { place(s, it) == TabPlace.BAR } + MORE

    fun setHidden(context: Context, key: String, hide: Boolean) {
        hidden = if (hide && hideable(key)) hidden + key else hidden - key
        SessionPrefs.setNavTabHidden(context, hidden)
    }

    fun rearrange(context: Context, s: FrontEndState, bar: List<String>, more: List<String>) {
        val placed = bar + more
        if (placed.toSet() != listed(s).toSet()) return
        val next = placed.iterator()
        order = order.map { if (it in placed) next.next() else it }
        shelved = shelved - placed.toSet() + more
        SessionPrefs.setNavTabOrder(context, order)
        SessionPrefs.setNavTabShelved(context, shelved)
    }
}
