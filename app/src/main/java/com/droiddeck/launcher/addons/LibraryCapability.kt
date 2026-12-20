package com.droiddeck.launcher.addons

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.droiddeck.addons.runtime.AddonContext
import com.droiddeck.addons.runtime.Capability
import com.droiddeck.addons.runtime.HostCall
import com.droiddeck.addons.runtime.objectArg
import com.droiddeck.addons.runtime.stringArg
import com.droiddeck.addons.runtime.text
import com.droiddeck.addons.script.ScriptError
import com.droiddeck.launcher.stores.CatalogItem
import com.droiddeck.launcher.stores.InstalledStoreGame
import com.droiddeck.launcher.stores.Store
import com.droiddeck.launcher.stores.StoreInstalls
import com.droiddeck.launcher.stores.StoresState
import com.droiddeck.launcher.stores.download.DownloadVerb
import com.droiddeck.launcher.stores.gog.GogExportJob
import com.droiddeck.launcher.stores.steam.SteamClient
import com.droiddeck.launcher.stores.steam.SteamEngine
import com.droiddeck.launcher.stores.steam.SteamExportJob
import com.droiddeck.launcher.stores.steam.SteamLibraryFolders
import com.droiddeck.launcher.stores.steam.SteamStore
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * `app.library`: the games of every store the user owns or installed (`library.read`), a game's files exported
 * straight from Steam or GOG into a granted folder (`library.read`, `downloads`, `folders`), and installs and
 * uninstalls through the stores (`library.manage`). Folders of installed games become granted while the add-on runs.
 */
internal class LibraryCapability(
    private val context: Context,
    private val source: Source = Source.Live(context),
) : Capability {
    override val name = "library"

    /** Where games come from; tests pass their own. */
    interface Source {
        fun installed(): List<Game>
        fun owned(): List<CatalogItem>
        fun steamPlan(appId: Int, os: String, branch: String): Map<String, Any?>

        class Live(private val context: Context) : Source {
            override fun installed(): List<Game> {
                val out = mutableListOf<Game>()
                val seen = HashSet<String>()
                StoresState.installed.forEach { g ->
                    if (seen.add(FolderGrants.canonical(g.folder))) out += Game(apiName(g.sidecar.store), g.sidecar.id, g.sidecar.title, g.folder, 0L, g)
                }
                runCatching {
                    SteamLibraryFolders.installed(SteamClient.libraries(context)).forEach { (appId, app) ->
                        val dir = app.installDir ?: return@forEach
                        val folder = File(app.library.host, "steamapps/common/$dir")
                        if (folder.isDirectory && seen.add(FolderGrants.canonical(folder))) {
                            out += Game(STEAM, appId.toString(), app.name, folder, app.sizeOnDisk, null, File(app.library.host, "steamapps/appmanifest_$appId.acf"))
                        }
                    }
                }
                return out
            }

            override fun owned(): List<CatalogItem> = StoresState.library.values.flatten().filter { it.accessible }

            override fun steamPlan(appId: Int, os: String, branch: String): Map<String, Any?> {
                val answer = SteamEngine.planFor(context, appId, SteamClient.language(context), os, branch)
                val branches = answer.optJSONArray("branches")?.let { a ->
                    (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { mapOf("name" to it.optString("name"), "description" to it.optString("description"), "buildId" to it.optLong("buildId")) }
                }.orEmpty()
                return mapOf(
                    "downloadBytes" to answer.optLong("downloadBytes"), "installBytes" to answer.optLong("installBytes"), "buildId" to answer.optLong("buildId"),
                    "branches" to branches, "error" to if (answer.optBoolean("ok")) null else SteamStore.errorText(context, answer),
                )
            }
        }
    }

    /** An installed game; [store] is a store's install record, [manifest] Steam's for a game of its container. */
    class Game(val store: String, val id: String, val title: String, val folder: File, val size: Long, val record: InstalledStoreGame?, val manifest: File? = null)

    private val io = Executors.newFixedThreadPool(2) { r -> Thread(r, "addon-library").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private val plans = ConcurrentHashMap<String, Map<String, Any?>>()

    override fun functions(addon: AddonContext): Map<String, HostCall> {
        val grants = FolderGrants.of(addon)
        return mapOf(
            "games" to HostCall.Later { _, result ->
                addon.require("library.read")
                io.execute {
                    result(runCatching {
                        val installed = source.installed()
                        installed.forEach { grants.allow(it.folder, keep = false) }
                        installed.map { g ->
                            mapOf("store" to g.store, "id" to g.id, "title" to g.title, "installed" to true, "folder" to FolderGrants.canonical(g.folder), "size" to g.size)
                        } + source.owned().map { item ->
                            mapOf("store" to apiName(item.store), "id" to item.id, "title" to item.title, "installed" to false, "size" to item.sizeBytes, "cover" to item.imageUrl)
                        }
                    })
                }
            },
            "refresh" to HostCall.Now {
                addon.require("library.read")
                main.post { Store.entries.filter { StoresState.isSignedIn(it) }.forEach { StoresState.loadLibrary(context, it) } }
                null
            },
            "steamPlan" to HostCall.Later { args, result ->
                addon.require("library.read")
                val appId = appId(args.getOrNull(0))
                val os = os(args.getOrNull(1) as? String ?: "windows")
                val branch = branch(args.getOrNull(2) as? String ?: "public")
                io.execute {
                    result(runCatching {
                        val key = "$appId|$os|$branch"
                        plans[key] ?: source.steamPlan(appId, os, branch).also { p ->
                            if (p["error"] == null || (p["branches"] as? List<*>).orEmpty().isNotEmpty()) plans[key] = p
                        }
                    })
                }
            },
            "export" to HostCall.Later { args, result ->
                addon.require("library.read")
                addon.require("downloads")
                addon.require("folders")
                val raw = args.objectArg(0, "library.export")
                val row = AddonJobs.row(raw, "library.export")
                val target = grants.resolve(raw.text("target") ?: throw ScriptError("library.export needs a 'target' folder"), "library.export")
                val store = raw.text("store")
                val id = raw.text("id") ?: throw ScriptError("library.export needs the game's 'id'")
                val job = when (store) {
                    STEAM -> {
                        val appId = appId(id)
                        val os = os(raw.text("os") ?: "windows")
                        val branch = branch(raw.text("branch") ?: "public")
                        ({ SteamExportJob(context, appId, os, branch, target) })
                    }
                    Store.GOG.id -> {
                        val item = source.owned().firstOrNull { it.store == Store.GOG && it.id == id } ?: throw ScriptError("library.export: the GOG game $id is not in the library")
                        ({ GogExportJob(context, item, target) })
                    }
                    else -> throw ScriptError("library.export: games export from 'steam' or 'gog'")
                }
                AddonJobs.enqueue(context, addon, row, DownloadVerb.FETCH, result) { run ->
                    AddonJobs.holding(listOf(target), context.getString(com.droiddeck.launcher.R.string.addons_folder_busy)) {
                        val inner = job()
                        run.onCancel = inner::cancel
                        inner.run(run.handle)?.let { path -> AddonJobs.Done(path, mapOf("path" to path)) }
                    }
                }
            },
            "install" to HostCall.Now { args ->
                addon.require("library.manage")
                val item = owned(args.stringArg(0, "library.install"), args.stringArg(1, "library.install"))
                main.post { StoresState.requestInstall(context, item) }
                null
            },
            "uninstall" to HostCall.Later { args, result ->
                addon.require("library.manage")
                val store = args.stringArg(0, "library.uninstall")
                val id = args.stringArg(1, "library.uninstall")
                io.execute {
                    val game = source.installed().firstOrNull { it.store == store && it.id == id }
                    if (game == null) return@execute result(Result.failure(ScriptError("library.uninstall: $store:$id is not installed")))
                    val done = { main.post { StoresState.notifyLibraryChanged(context) }; result(Result.success(null)) }
                    main.post {
                        val record = game.record
                        when {
                            record != null -> StoresState.uninstall(context, record) { done() }
                            SteamClient.clientMayRun() -> result(Result.failure(ScriptError(context.getString(com.droiddeck.launcher.R.string.steam_store_close_steam))))
                            SteamStore.key(appId(id)) in StoresState.uninstalling -> result(Result.failure(ScriptError("library.uninstall: the game is already being uninstalled")))
                            else -> SteamStore.uninstall(context, appId(id), game.manifest, fallback = {
                                StoreInstalls.deleteTree(game.folder)
                                game.manifest?.delete()
                                !game.folder.exists() && game.manifest?.exists() != true
                            }) { done() }
                        }
                    }
                }
            },
        )
    }

    private fun owned(store: String, id: String): CatalogItem =
        source.owned().firstOrNull { apiName(it.store) == store && it.id == id } ?: throw ScriptError("$store:$id is not in the library")

    companion object {
        private val BRANCH = Regex("[A-Za-z0-9_.-]{1,64}")
        const val STEAM = "steam"

        /** A store as scripts name it: Steam is "steam", though the launcher's id for it is "steamstore". */
        fun apiName(store: Store): String = if (store == Store.STEAM) STEAM else store.id

        fun appId(raw: Any?): Int = when (raw) {
            is Number -> raw.toDouble().takeIf { it == Math.floor(it) && it > 0 && it < Int.MAX_VALUE }?.toInt()
            is String -> raw.toIntOrNull()?.takeIf { it > 0 }
            else -> null
        } ?: throw ScriptError("'$raw' is not a Steam app ID")

        fun os(raw: String) = raw.takeIf { it in setOf("windows", "linux", "macos") } ?: throw ScriptError("the OS is 'windows', 'linux' or 'macos'")

        fun branch(raw: String) = raw.takeIf(BRANCH::matches) ?: throw ScriptError("'$raw' is not a Steam branch name")
    }
}
