package com.droiddeck.launcher.plugins

import com.droiddeck.plugin.PluginDescriptor

/** The routes the core launcher draws itself; no plugin may claim them. */
internal object PluginRoutes {
    val CORE = setOf(
        "steam", "desktop", "games", "frozen", "downloads", "setup", "updates", "stores", "store", "components",
        "storage", "decky", "boot-movies", "npu", "companions", "nexus", "android-apps", "agent", "more",
        "settings", "setup:launcher", "setup:integration", "stores:downloads",
    )

    /** Core prefixes. A plugin may claim a longer prefix under one (`app:rom:` under `app:`), never the prefix itself. */
    val CORE_PREFIXES = listOf("app:", "user:")

    private fun prefix(r: String) = r.endsWith(':')

    /** Whether two claims can match the same route. */
    fun overlap(a: String, b: String): Boolean = when {
        a == b -> true
        prefix(a) && prefix(b) -> a.startsWith(b) || b.startsWith(a)
        prefix(a) -> b.startsWith(a)
        prefix(b) -> a.startsWith(b)
        else -> false
    }

    private fun againstCore(claim: String, coreSettings: Set<String>): Boolean =
        claim in CORE || claim in coreSettings ||
            CORE.any { prefix(claim) && it.startsWith(claim) } ||
            CORE_PREFIXES.any { core -> if (prefix(claim)) core.startsWith(claim) else claim.startsWith(core) }

    /** The first claim of [d] that collides with the core or with an already accepted plugin, or null. */
    fun conflict(d: PluginDescriptor, accepted: List<PluginDescriptor>, coreSettings: Set<String> = CORE_SETTINGS): String? {
        val claims = d.claims
        claims.groupingBy { it }.eachCount().entries.firstOrNull { it.value > 1 }?.let { return it.key }
        for (claim in claims) {
            if (againstCore(claim, coreSettings)) return claim
            if (accepted.any { other -> other.claims.any { overlap(it, claim) } }) return claim
        }
        d.downloads.groupingBy { it }.eachCount().entries.firstOrNull { it.value > 1 }?.let { return "${it.key}:" }
        d.downloads.firstOrNull { origin -> origin.isBlank() || accepted.any { origin in it.downloads } }?.let { return "$it:" }
        return null
    }

    /** Why [r] cannot be shown for [d], or null when every registration is one [d] declared and nobody else uses. */
    fun invalid(d: PluginDescriptor, r: Registrations, live: Live): String? {
        val tabs = d.tabs.map { it.route }.toSet()
        r.pages.groupingBy { it.route }.eachCount().entries.firstOrNull { it.value > 1 }?.let { return "page ${it.key} registered twice" }
        r.pages.firstOrNull { it.route !in tabs }?.let { return "page ${it.route} is not a declared tab" }
        r.details.firstOrNull { !d.routes.contains(it.prefix) || !it.prefix.endsWith(':') }?.let { return "detail ${it.prefix} is not a declared prefix" }
        r.details.firstOrNull { !d.owns(it.parent) && it.parent !in CORE }?.let { return "detail parent ${it.parent} is unknown" }
        r.intercepts.firstOrNull { !d.owns(it.first) }?.let { return "intercept ${it.first} is not an owned route" }
        r.providers.groupingBy { it.first }.eachCount().entries.firstOrNull { it.value > 1 }?.let { return "download provider ${it.key} registered twice" }
        r.providers.firstOrNull { (origin, _) -> origin !in d.downloads }?.let { return "download provider ${it.first} is not a declared origin" }
        r.providers.firstOrNull { (origin, _) -> origin in live.providers }?.let { return "download provider ${it.first} is taken" }
        r.rows.groupingBy { it.key }.eachCount().entries.firstOrNull { it.value > 1 }?.let { return "setting ${it.key} registered twice" }
        return null
    }

    /** A route that opens [d] or, while it is off, offers to turn it on: its first tab, its settings or its first exact route. */
    fun entry(d: PluginDescriptor): String? =
        d.tabs.firstOrNull()?.route ?: d.settings?.let { "settings:${it.key}" } ?: d.routes.firstOrNull { !it.endsWith(':') }

    private val CORE_SETTINGS = setOf("overview", "performance", "controller", "glasses", "launcher", "plugins", "developer")
        .map { "settings:$it" }.toSet()
}
