package com.droiddeck.launcher.addons

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.droiddeck.launcher.plugins.PluginRegistry
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Folders add-ons share with other apps through `app.folders.share`. Each add-on's list is kept in `shared.json` beside
 * (not inside) its files. A share is served by [AddonDocumentsProvider] and [AddonFileProvider] only while its add-on
 * is enabled, holds `files.share`, and still has the folder granted, also after the app restarts, as when an
 * emulator opens a game DroidDeck handed it after DroidDeck itself was stopped.
 */
internal class AddonShares(private val owners: () -> List<Owner>) {
    class Owner(val id: String, val dataDir: File)

    class Share(val addon: String, val path: String, val label: String) {
        val file: File get() = File(path)
    }

    private class Cached(val stamp: String, val shares: List<Share>)

    private val cache = HashMap<String, Cached>()

    /** Every share that is served now. */
    fun all(): List<Share> = owners().flatMap(::of)

    /** The share holding [file], or null when no add-on shares it. */
    fun owner(file: File): Share? {
        val path = FolderGrants.canonical(file)
        return all().filter { path == it.path || path.startsWith(it.path + File.separator) }.maxByOrNull { it.path.length }
    }

    fun of(owner: Owner): List<Share> {
        val list = File(owner.dataDir, FILE)
        val grants = File(owner.dataDir, FolderGrants.FILE)
        val stamp = "${list.lastModified()}|${list.length()}|${grants.lastModified()}|${grants.length()}"
        synchronized(cache) { cache[owner.id]?.takeIf { it.stamp == stamp }?.let { return it.shares } }
        val roots = FolderGrants(grants).kept()
        val shares = read(list).filter { (path, _) -> roots.any { path == it || path.startsWith(it + File.separator) } }
            .map { (path, label) -> Share(owner.id, path, label) }
        synchronized(cache) { cache[owner.id] = Cached(stamp, shares) }
        return shares
    }

    companion object {
        const val FILE = "shared.json"
        const val MAX_SHARES = 32

        fun documentsAuthority(context: Context) = "${context.packageName}.addondocuments"
        fun filesAuthority(context: Context) = "${context.packageName}.addonfiles"

        fun treeUri(context: Context, folder: String): Uri = DocumentsContract.buildTreeDocumentUri(documentsAuthority(context), folder)

        /** [file] as a document of the tree of the share that holds it. A document ID is the absolute path. */
        fun documentUri(context: Context, share: Share, file: File): Uri =
            DocumentsContract.buildDocumentUriUsingTree(treeUri(context, share.path), FolderGrants.canonical(file))

        fun fileUri(context: Context, file: File): Uri =
            Uri.Builder().scheme("content").authority(filesAuthority(context)).path(FolderGrants.canonical(file)).build()

        fun read(list: File): List<Pair<String, String>> = runCatching {
            val a = JSONArray(list.readText())
            (0 until a.length()).map { a.getJSONObject(it) }.map { it.getString("path") to it.optString("label") }
        }.getOrDefault(emptyList())

        fun write(list: File, shares: List<Pair<String, String>>) {
            list.parentFile?.mkdirs()
            val tmp = File(list.path + ".tmp")
            tmp.writeText(JSONArray(shares.map { (path, label) -> JSONObject().put("path", path).put("label", label) }).toString())
            if (!tmp.renameTo(list)) { list.delete(); tmp.renameTo(list) }
        }

        /** The shares of enabled add-ons that hold `files.share`. */
        val live: AddonShares by lazy {
            AddonShares {
                if (!AddonManager.ready) emptyList()
                else AddonManager.installation.list()
                    .filter { "files.share" in it.granted && PluginRegistry.enabled(it.id) }
                    .map { Owner(it.id, AddonManager.installation.dataDir(it.id)) }
            }
        }
    }
}
