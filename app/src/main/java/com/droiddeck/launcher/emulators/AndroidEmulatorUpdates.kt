package com.droiddeck.launcher.emulators

import android.content.Context
import org.json.JSONObject

/**
 * Update checks for the Android emulators DroidDeck downloads directly. Play installs update through Play.
 * A version the player picked by hand is pinned: no update is offered for it until they turn updates back on.
 */
object AndroidEmulatorUpdates {
    const val START = "start"
    const val DAILY = "daily"
    const val WEEKLY = "weekly"
    const val NEVER = "never"
    val INTERVALS = listOf(START, DAILY, WEEKLY, NEVER)
    const val REMIND_MS = 24 * 3600_000L
    private const val DAY_MS = 24 * 3600_000L

    @Volatile private var checkedThisStart = false

    private fun prefs(context: Context) = context.getSharedPreferences("emulator_updates", Context.MODE_PRIVATE)

    fun interval(context: Context): String = prefs(context).getString("interval", DAILY)?.takeIf { it in INTERVALS } ?: DAILY

    fun setInterval(context: Context, value: String) {
        prefs(context).edit().putString("interval", value.takeIf { it in INTERVALS } ?: DAILY).apply()
    }

    fun lastCheck(context: Context): Long = prefs(context).getLong("lastCheck", 0L)

    internal fun due(interval: String, last: Long, now: Long, checkedThisStart: Boolean): Boolean = when (interval) {
        START -> !checkedThisStart
        DAILY -> now - last >= DAY_MS || now < last
        WEEKLY -> now - last >= 7 * DAY_MS || now < last
        else -> false
    }

    fun due(context: Context, now: Long = System.currentTimeMillis()): Boolean =
        due(interval(context), lastCheck(context), now, checkedThisStart)

    internal fun toJson(r: EmulatorReleases.Release): String = JSONObject().put("version", r.version).put("url", r.url)
        .put("sha256", r.sha256 ?: "").put("size", r.size).put("published", r.published).put("prerelease", r.prerelease).toString()

    internal fun fromJson(s: String?): EmulatorReleases.Release? = s?.let {
        runCatching {
            val o = JSONObject(it)
            EmulatorReleases.Release(o.getString("version"), o.getString("url"), o.optString("sha256").takeIf { h -> h.length == 64 },
                o.optLong("size"), o.optString("published"), o.optBoolean("prerelease"))
        }.getOrNull()
    }

    fun latest(context: Context, id: String): EmulatorReleases.Release? = fromJson(prefs(context).getString("latest.$id", null))

    fun setLatest(context: Context, id: String, release: EmulatorReleases.Release?) {
        prefs(context).edit().apply { if (release == null) remove("latest.$id") else putString("latest.$id", toJson(release)) }.apply()
    }

    /** What DroidDeck installed for [pkg]: the release and the install it made, so a reinstall from elsewhere is noticed. */
    class Record(val identity: String, val version: String, val updated: Long)

    fun record(context: Context, pkg: String): Record? = prefs(context).getString("installed.$pkg", null)?.let {
        runCatching { JSONObject(it).let { o -> Record(o.getString("identity"), o.getString("version"), o.getLong("updated")) } }.getOrNull()
    }

    fun setRecord(context: Context, pkg: String, release: EmulatorReleases.Release, updated: Long) {
        prefs(context).edit().putString("installed.$pkg",
            JSONObject().put("identity", release.identity).put("version", release.version).put("updated", updated).toString()).apply()
    }

    fun pinned(context: Context, id: String): String? = prefs(context).getString("pinned.$id", null)

    fun setPinned(context: Context, id: String, version: String?) {
        prefs(context).edit().apply { if (version == null) remove("pinned.$id") else putString("pinned.$id", version) }.apply()
    }

    fun skipped(context: Context, id: String): String? = prefs(context).getString("skipped.$id", null)

    fun skip(context: Context, id: String, release: EmulatorReleases.Release) {
        prefs(context).edit().putString("skipped.$id", release.identity).apply()
    }

    fun remindLater(context: Context, id: String, now: Long = System.currentTimeMillis()) {
        prefs(context).edit().putLong("remind.$id", now + REMIND_MS).apply()
    }

    private fun remindAt(context: Context, id: String): Long = prefs(context).getLong("remind.$id", 0L)

    /** Whether [latest] is a newer build than the one installed. */
    internal fun newer(latest: EmulatorReleases.Release, installed: AndroidEmulators.Installed, record: Record?): Boolean {
        if (record != null && record.updated == installed.updated) {
            if (record.identity == latest.identity) return false
            return EmulatorReleases.compare(latest.version, record.version) >= 0
        }
        return EmulatorReleases.newer(latest.version, installed.versionName)
    }

    /** The update to offer for [app], or null: none found, Play's to update, pinned, or another key signed it. */
    fun available(context: Context, app: AndroidEmulators.App, installed: AndroidEmulators.Installed?): EmulatorReleases.Release? {
        installed ?: return null
        if (!app.canDownload || !installed.official || installed.origin == AndroidEmulators.Origin.PLAY) return null
        if (pinned(context, app.id) != null) return null
        val latest = latest(context, app.id) ?: return null
        return latest.takeIf { newer(it, installed, record(context, installed.pkg)) }
    }

    /** The update to ask about before a game starts: not skipped and not put off. */
    fun toAsk(context: Context, app: AndroidEmulators.App, installed: AndroidEmulators.Installed?, now: Long = System.currentTimeMillis()): EmulatorReleases.Release? {
        val update = available(context, app, installed) ?: return null
        if (skipped(context, app.id) == update.identity) return null
        if (remindAt(context, app.id) > now) return null
        return update
    }

    /** Looks for new builds of the installed emulators. Runs on a worker thread. */
    fun check(context: Context, fetch: (EmulatorReleases.Source) -> EmulatorReleases.Release? = { EmulatorReleases.latest(it) }): Int {
        checkedThisStart = true
        var found = 0
        for (app in AndroidEmulators.catalog(context)) {
            val source = app.download ?: continue
            if (AndroidEmulators.installed(context, app) == null) continue
            val release = fetch(source) ?: continue
            setLatest(context, app.id, release)
            if (available(context, app, AndroidEmulators.installed(context, app)) != null) found++
        }
        prefs(context).edit().putLong("lastCheck", System.currentTimeMillis()).apply()
        return found
    }
}
