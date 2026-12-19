package com.droiddeck.launcher.emulators

import android.content.Context
import com.droiddeck.launcher.runtime.DesktopCatalog

/**
 * Updates for the emulators that run in the Linux session. A package the catalog pins to a build has an update when
 * that build differs from the installed one; a GitHub package, when a newer release publishes its asset's SHA-256.
 * A version the player picked by hand stays until they turn updates back on.
 */
object ContainerEmulatorUpdates {
    private fun prefs(context: Context) = context.getSharedPreferences("emulator_updates", Context.MODE_PRIVATE)

    fun pinned(context: Context, id: String): String? = prefs(context).getString("container.pinned.$id", null)

    fun setPinned(context: Context, id: String, version: String?) {
        prefs(context).edit().apply { if (version == null) remove("container.pinned.$id") else putString("container.pinned.$id", version) }.apply()
    }

    fun latest(context: Context, id: String): EmulatorReleases.Release? =
        AndroidEmulatorUpdates.fromJson(prefs(context).getString("container.latest.$id", null))

    fun setLatest(context: Context, id: String, release: EmulatorReleases.Release?) {
        prefs(context).edit().apply {
            if (release == null) remove("container.latest.$id") else putString("container.latest.$id", AndroidEmulatorUpdates.toJson(release))
        }.apply()
    }

    /** The version to update to, or null. */
    internal fun available(entry: DesktopCatalog.Entry, installed: String?, pinned: String?, latest: EmulatorReleases.Release?): String? {
        if (installed.isNullOrEmpty() || pinned != null) return null
        if (entry.fromRelease) {
            val release = latest?.takeIf { it.sha256 != null } ?: return null
            return release.version.takeIf { it != installed && EmulatorReleases.compare(it, installed) > 0 }
        }
        return entry.version.takeIf { it.isNotEmpty() && it != installed }
    }

    fun available(context: Context, entry: DesktopCatalog.Entry): String? =
        available(entry, DesktopCatalog.installed(context, entry.id), pinned(context, entry.id), latest(context, entry.id))

    /** Looks for new releases of the installed GitHub packages. Runs on a worker thread. */
    fun check(context: Context, entries: List<DesktopCatalog.Entry>) {
        for (entry in entries.filter { it.fromRelease }) {
            if (DesktopCatalog.installed(context, entry.id) == null) continue
            DesktopCatalog.releases(entry).firstOrNull()?.let { setLatest(context, entry.id, it) }
        }
    }
}
