package com.droiddeck.launcher.addons

import com.droiddeck.launcher.plugins.PluginRegistry
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Folders add-ons mount in game sessions through `app.session.mount`, each at a path under `/mnt/`. Each add-on's list
 * is kept in `mounts.json` beside (not inside) its files. A mount takes effect in the sessions that start while its
 * add-on is enabled, holds `session.mounts`, and still has the folder granted.
 */
internal class AddonMounts(private val owners: () -> List<AddonShares.Owner>) {
    class Mount(val addon: String, val path: String, val guest: String)

    fun all(): List<Mount> = owners().flatMap(::of)

    fun of(owner: AddonShares.Owner): List<Mount> {
        val roots = FolderGrants(File(owner.dataDir, FolderGrants.FILE)).kept()
        return read(File(owner.dataDir, FILE))
            .filter { (path, _) -> roots.any { path == it || path.startsWith(it + File.separator) } }
            .map { (path, guest) -> Mount(owner.id, path, guest) }
    }

    /** [host] inside a session, through the mount that holds it, or null. */
    fun guestPath(host: File): String? {
        val path = FolderGrants.canonical(host)
        val m = all().filter { path == it.path || path.startsWith(it.path + File.separator) }.maxByOrNull { it.path.length } ?: return null
        return m.guest + path.removePrefix(m.path).replace(File.separatorChar, '/')
    }

    /** The host folder a session's [guest] path lies in, through a mount, or null. */
    fun hostPath(guest: String): File? {
        if (!guest.startsWith("/") || guest.split('/').any { it == ".." }) return null
        val m = all().filter { guest == it.guest || guest.startsWith(it.guest + "/") }.maxByOrNull { it.guest.length } ?: return null
        return File(m.path + guest.removePrefix(m.guest))
    }

    companion object {
        const val FILE = "mounts.json"
        const val MAX_MOUNTS = 8

        private val GUEST = Regex("/mnt/[a-z0-9][a-z0-9._-]{0,63}(/[A-Za-z0-9 ._-]{1,64}){0,3}")
        // The core's own mount points.
        private val RESERVED = listOf("droiddeck", "dd-", "media_rw", "bannerlator")

        /** [raw] as a mount point an add-on may use, or null. */
        fun guest(raw: String): String? {
            val g = raw.trimEnd('/')
            if (!GUEST.matches(g) || g.split('/').any { it == "." || it == ".." }) return null
            val top = g.removePrefix("/mnt/").substringBefore('/')
            return g.takeIf { RESERVED.none { top.startsWith(it) } }
        }

        fun read(list: File): List<Pair<String, String>> = runCatching {
            val a = JSONArray(list.readText())
            (0 until a.length()).map { a.getJSONObject(it) }.map { it.getString("path") to it.getString("guest") }
        }.getOrDefault(emptyList())

        fun write(list: File, mounts: List<Pair<String, String>>) {
            list.parentFile?.mkdirs()
            val tmp = File(list.path + ".tmp")
            tmp.writeText(JSONArray(mounts.map { (path, guest) -> JSONObject().put("path", path).put("guest", guest) }).toString())
            if (!tmp.renameTo(list)) { list.delete(); tmp.renameTo(list) }
        }

        /** The mounts of enabled add-ons that hold `session.mounts`. */
        val live: AddonMounts by lazy {
            AddonMounts {
                if (!AddonManager.ready) emptyList()
                else AddonManager.installation.list()
                    .filter { "session.mounts" in it.granted && PluginRegistry.enabled(it.id) }
                    .map { AddonShares.Owner(it.id, AddonManager.installation.dataDir(it.id)) }
            }
        }
    }
}
