package com.droiddeck.launcher.addons

import android.content.Context
import android.os.Build
import android.os.Environment
import com.droiddeck.addons.runtime.AddonContext
import com.droiddeck.addons.runtime.AddonInstance
import com.droiddeck.addons.runtime.Capability
import com.droiddeck.addons.runtime.HostCall
import com.droiddeck.addons.runtime.objectArg
import com.droiddeck.addons.runtime.stringArg
import com.droiddeck.addons.runtime.text
import com.droiddeck.addons.script.ScriptError
import com.droiddeck.launcher.R
import com.droiddeck.launcher.files.AllFilesAccess
import com.droiddeck.launcher.files.FolderCopy
import com.droiddeck.launcher.stores.StoreGameSidecar
import com.droiddeck.launcher.stores.download.DownloadQueue
import com.droiddeck.launcher.stores.download.DownloadVerb
import com.droiddeck.launcher.stores.steam.SteamClient
import com.droiddeck.launcher.stores.steam.SteamStore
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * `app.folders`, permission `folders`: files outside the add-on's own, in folders the user confirmed in a launcher
 * dialog or game folders `app.library` reported. Paths are absolute; each is checked against [FolderGrants].
 */
internal class FoldersCapability(
    private val context: Context,
    private val storageRoot: () -> File = { Environment.getExternalStorageDirectory() },
    private val ask: (AddonPrompts.Folder) -> Unit = AddonPrompts::ask,
    private val games: () -> List<LibraryCapability.Game> = { LibraryCapability.Source.Live(context).installed() },
) : Capability {
    override val name = "folders"

    private val io = Executors.newFixedThreadPool(2) { r -> Thread(r, "addon-folders").apply { isDaemon = true } }

    override fun functions(addon: AddonContext): Map<String, HostCall> {
        val grants = FolderGrants.of(addon)
        fun path(args: List<Any?>, i: Int, call: String): File {
            addon.require("folders")
            return grants.resolve(args.stringArg(i, call), call)
        }
        fun later(block: () -> Any?): HostCall = HostCall.Later { _, result -> io.execute { result(runCatching(block)) } }
        return mapOf(
            "granted" to HostCall.Now { addon.require("folders"); grants.roots() },
            "storageRoot" to HostCall.Now { storageRoot().path },
            "pick" to HostCall.Later { args, result ->
                addon.require("folders")
                val options = args.getOrNull(0) as? Map<*, *> ?: emptyMap<String, Any?>()
                val title = (options["title"] as? String)?.trim()?.take(200)?.ifEmpty { null }
                val launcher = when (options["scope"]) {
                    null, "shared" -> false
                    "launcher" -> true.also { addon.require("process.native") }
                    else -> throw ScriptError("folders.pick: scope is 'shared' or 'launcher'")
                }
                val suggested = (options["suggested"] as? String)?.let { if (launcher) launcherFolder(it, "suggested") else suggestion(it) }
                val start = (options["start"] as? String)?.takeIf { launcher }?.let { launcherFolder(it, "start") }
                val place = (options["place"] as? String)?.takeIf { launcher }?.let { launcherFolder(it, "place") }
                val folderName = (options["name"] as? String)?.trim()?.take(120)?.ifEmpty { null }
                val name = (addon as? AddonInstance)?.resolve(addon.manifest.name) ?: addon.manifest.name
                lateinit var request: AddonPrompts.Folder
                request = AddonPrompts.Folder(name, title, suggested, launcher, start, folderName, place) { dir ->
                    if (dir == null || !addon.active) return@Folder result(Result.success(null))
                    val picked = runCatching { if (launcher) launcherFolder(dir.path, "chosen") else pickable(dir) }
                    picked.getOrNull()?.let { grants.allow(it, keep = true) }
                    result(picked.map { it.path })
                }
                addon.onStop { AddonPrompts.drop(request) }
                ask(request)
            },
            "release" to HostCall.Now { args -> addon.require("folders"); grants.release(args.stringArg(0, "folders.release")) },
            "stat" to HostCall.Now { args -> stat(path(args, 0, "folders.stat")) },
            "writable" to HostCall.Now { args -> writable(path(args, 0, "folders.writable")) },
            "locate" to HostCall.Later { args, result ->
                val dir = path(args, 0, "folders.locate")
                val name = args.stringArg(1, "folders.locate")
                io.execute { result(runCatching { FolderCopy.locate(dir, name)?.path }) }
            },
            "holds" to HostCall.Later { args, result ->
                val dir = path(args, 0, "folders.holds")
                val names = (args.getOrNull(1) as? List<*>)?.map { it as? String ?: throw ScriptError("folders.holds takes a list of names") }
                    ?: throw ScriptError("folders.holds takes a list of names")
                if (names.size > 200) throw ScriptError("folders.holds takes at most 200 names")
                io.execute { result(runCatching { names.filter { FolderCopy.locate(dir, it) != null } }) }
            },
            "list" to HostCall.Later { args, result ->
                val dir = path(args, 0, "folders.list")
                io.execute {
                    result(runCatching {
                        val entries = dir.listFiles() ?: throw ScriptError("folders.list: ${dir.path} is not a folder")
                        entries.sortedBy { it.name }.take(MAX_LIST).mapNotNull { f -> stat(f)?.plus("name" to f.name) }
                    })
                }
            },
            "walk" to HostCall.Later { args, result ->
                val dir = path(args, 0, "folders.walk")
                val options = (args.getOrNull(1) as? Map<*, *>).orEmpty()
                val depth = (options["depth"] as? Number)?.toInt()?.coerceIn(1, MAX_WALK_DEPTH) ?: MAX_WALK_DEPTH
                val limit = (options["limit"] as? Number)?.toInt()?.coerceIn(1, MAX_WALK) ?: MAX_WALK
                val skip = (options["skip"] as? List<*>).orEmpty().map { (it as? String ?: throw ScriptError("folders.walk: skip holds folder names")).lowercase() }.toSet()
                val inside = (options["skipInside"] as? List<*>).orEmpty().map { it as? String ?: throw ScriptError("folders.walk: skipInside holds names") }.toSet()
                io.execute { result(runCatching { walk(dir, depth, limit, skip, inside) }) }
            },
            "zipEntries" to HostCall.Later { args, result ->
                val zip = path(args, 0, "folders.zipEntries")
                io.execute {
                    result(runCatching {
                        java.util.zip.ZipFile(zip).use { z ->
                            z.entries().asSequence().filterNot { it.isDirectory }.take(MAX_ZIP_ENTRIES).map { mapOf("name" to it.name, "size" to it.size) }.toList()
                        }
                    }.recoverCatching { e -> if (e is IOException) throw ScriptError("folders.zipEntries: ${zip.path} is not a ZIP archive") else throw e })
                }
            },
            "size" to HostCall.Later { args, result ->
                val dir = path(args, 0, "folders.size")
                io.execute { result(runCatching { if (dir.isFile) dir.length() else if (dir.isDirectory) FolderCopy.size(dir) else 0L }) }
            },
            "remove" to HostCall.Later { args, result ->
                val file = path(args, 0, "folders.remove")
                if (grants.roots().any { it == file.path }) throw ScriptError("folders.remove: release a granted folder instead of removing it")
                io.execute { result(runCatching { FolderCopy.delete(file) }) }
            },
            "copy" to HostCall.Later { args, result ->
                addon.require("folders")
                val raw = args.objectArg(0, "folders.copy")
                val row = AddonJobs.row(raw, "folders.copy")
                val source = grants.resolve(raw.text("source") ?: throw ScriptError("folders.copy needs a 'source'"), "folders.copy")
                val target = grants.resolve(raw.text("target") ?: throw ScriptError("folders.copy needs a 'target'"), "folders.copy")
                val zip = raw["zip"] == true
                val move = raw["move"] == true
                val keepExisting = raw["keepExisting"] == true
                val oneFile = raw["oneFile"] == true
                if (keepExisting && (!zip || move)) throw ScriptError("folders.copy: keepExisting is for a ZIP copy that is not a move")
                val names = (raw["only"] as? List<*>).orEmpty().map { it as? String ?: throw ScriptError("folders.copy: only holds names") }
                val keep = (raw["keep"] as? List<*>).orEmpty().map { it as? String ?: throw ScriptError("folders.copy: keep holds relative paths") }.toSet()
                if (oneFile && names.size != 1) throw ScriptError("folders.copy: oneFile takes exactly one name in 'only'")
                if (zip && !target.name.endsWith(".zip", ignoreCase = true)) throw ScriptError("folders.copy: a ZIP copy's target is the archive's path, ending in .zip")
                if (FolderCopy.overlaps(source, target)) throw ScriptError("folders.copy: ${FolderCopy.Overlap().message}")
                val record = File(addon.dataDir, "copies/${digest(target.path)}.json")
                AddonJobs.enqueue(context, addon, row, DownloadVerb.COPY, result) { run ->
                    AddonJobs.holding(listOf(target, source), context.getString(R.string.addons_folder_busy)) {
                        val origin = if (move) origin(source, everything = names.isEmpty()) else null
                        guarded(origin) {
                            val only = names.map { n -> FolderCopy.locate(source, n) ?: if (move && !zip && FolderCopy.locate(target, n) != null) File(source, File(n).name) else throw IOException("$n is not in ${source.path}") }
                            if (oneFile && only[0].isDirectory) throw IOException("${names[0]} is a folder, not a file")
                            val single = oneFile || (only.size == 1 && only[0].isFile)
                            val plan = FolderCopy.Plan(source, target, zip, only.distinct(), record, move, keep + origin?.keep.orEmpty(), single, keepExisting)
                            val out = try {
                                FolderCopy.copy(plan, cancelled = { run.stopped }) { p -> run.handle.progress(p.done, p.total) }
                            } catch (_: InterruptedException) {
                                return@guarded null
                            }
                            if (!zip) record.delete()
                            val from = origin?.let { mapOf("store" to it.store, "id" to it.id, "whole" to it.whole) }
                            AddonJobs.Done(out.path, mapOf("path" to out.path, "size" to (if (out.isFile) out.length() else FolderCopy.size(out)), "origin" to from))
                        }
                    }
                }
            },
            "bytes" to HostCall.Later { args, result ->
                val file = path(args, 0, "folders.bytes")
                val (offset, length) = range(args, "folders.bytes", MAX_BYTES)
                io.execute { result(runCatching { String(read(file, offset, length), Charsets.ISO_8859_1) }) }
            },
            "extract" to HostCall.Later { args, result ->
                val file = path(args, 0, "folders.extract")
                val (offset, length) = range(args, "folders.extract", MAX_EXTRACT)
                val to = args.stringArg(3, "folders.extract")
                addon.files.resolve(to)
                io.execute { result(runCatching { read(file, offset, length).also { addon.files.writeBytes(to, it) }.size }) }
            },
            "share" to HostCall.Now { args ->
                addon.require("files.share")
                val dir = path(args, 0, "folders.share")
                if (!dir.isDirectory) throw ScriptError("folders.share: ${dir.path} is not a folder")
                if (!inside(dir, grants.kept())) throw ScriptError("folders.share: only a folder the user confirmed, or one inside it, can be shared")
                val label = (args.getOrNull(1) as? String)?.trim()?.take(80).orEmpty()
                synchronized(shareLock) {
                    val list = File(addon.dataDir, AddonShares.FILE)
                    val others = AddonShares.read(list).filterNot { it.first == dir.path }
                    if (others.size >= AddonShares.MAX_SHARES) throw ScriptError("folders.share: an add-on shares at most ${AddonShares.MAX_SHARES} folders")
                    AddonShares.write(list, others + (dir.path to label))
                }
                null
            },
            "unshare" to HostCall.Now { args ->
                addon.require("files.share")
                val path = FolderGrants.canonical(File(args.stringArg(0, "folders.unshare")))
                synchronized(shareLock) {
                    val list = File(addon.dataDir, AddonShares.FILE)
                    val all = AddonShares.read(list)
                    all.any { it.first == path }.also { if (it) AddonShares.write(list, all.filterNot { s -> s.first == path }) }
                }
            },
            "shared" to HostCall.Now {
                addon.require("files.share")
                shares(addon).map { mapOf("path" to it.path, "label" to it.label) }
            },
            "uri" to HostCall.Now { args ->
                addon.require("files.share")
                val file = path(args, 0, "folders.uri")
                val share = shares(addon).filter { file.path == it.path || file.path.startsWith(it.path + File.separator) }.maxByOrNull { it.path.length }
                    ?: throw ScriptError("folders.uri: ${file.path} is in no folder the add-on shares")
                when (args.getOrNull(1) ?: "document") {
                    "document" -> AddonShares.documentUri(context, share, file)
                    "tree" -> if (file.isDirectory) AddonShares.treeUri(context, file.path) else throw ScriptError("folders.uri: a tree URI is for a folder")
                    "file" -> if (file.isFile) AddonShares.fileUri(context, file) else throw ScriptError("folders.uri: a file URI is for a file")
                    else -> throw ScriptError("folders.uri: the kind is 'document', 'tree' or 'file'")
                }.toString()
            },
            "access" to HostCall.Now { !AllFilesAccess.missing() },
            "askAccess" to HostCall.Now {
                addon.require("folders")
                if (!AllFilesAccess.missing()) return@Now false
                runCatching { AllFilesAccess.open(context) }.isSuccess
            },
        )
    }

    /**
     * The store install a move takes files from. [Origin.whole]: the move takes all of the install. Either way the move
     * is guarded as an uninstall is, so the store starts no download, update or repair of the game meanwhile.
     */
    private class Origin(val key: String, val store: String, val id: String, val steam: Boolean, val whole: Boolean, val keep: Set<String>)

    private fun origin(source: File, everything: Boolean): Origin? {
        val path = FolderGrants.canonical(source)
        for (g in games()) {
            val folder = FolderGrants.canonical(g.folder)
            if (path != folder && !FolderCopy.inside(File(path), File(folder))) continue
            val whole = path == folder && everything
            val record = g.record
            return if (record != null) Origin(record.key, g.store, g.id, steam = false, whole, if (whole) setOf(StoreGameSidecar.FILE_NAME) else emptySet())
            else Origin(SteamStore.key(LibraryCapability.appId(g.id)), g.store, g.id, steam = true, whole, emptySet())
        }
        return null
    }

    private fun <T> guarded(o: Origin?, block: () -> T): T {
        if (o == null) return block()
        if (o.steam && SteamClient.clientMayRun()) throw IOException(context.getString(R.string.addons_move_close_steam))
        val busy = context.getString(R.string.addons_move_store_busy)
        if (DownloadQueue.isActive(o.key) || !DownloadQueue.stopForRemoval(context, o.key)) throw IOException(busy)
        try {
            return block()
        } finally {
            DownloadQueue.releaseRemoval(o.key)
        }
    }

    /** A folder the add-on suggests: on shared storage, below its top folder, and not DroidDeck's own. */
    private fun suggestion(raw: String): File {
        if (!File(raw).isAbsolute) throw ScriptError("folders.pick: the suggested folder must be an absolute path")
        val dir = File(FolderGrants.canonical(File(raw)))
        val root = File(FolderGrants.canonical(storageRoot()))
        if (dir == root || !FolderCopy.inside(dir, root)) throw ScriptError("folders.pick: suggest a folder on shared storage below ${root.path}")
        if (own(dir)) throw ScriptError("folders.pick: DroidDeck's own folders cannot be suggested")
        return dir
    }

    /** A folder in the launcher's own storage, as only an add-on with native programs may be given. */
    private fun launcherFolder(raw: String, what: String): File {
        if (!File(raw).isAbsolute) throw ScriptError("folders.pick: the $what folder must be an absolute path")
        val dir = File(FolderGrants.canonical(File(raw)))
        if (!LauncherFolders.allows(context, dir)) throw ScriptError("folders.pick: the $what folder is not in the launcher's storage an add-on may use")
        return dir
    }

    private fun pickable(dir: File): File {
        val canonical = File(FolderGrants.canonical(dir))
        if (canonical.parentFile == null || own(canonical)) throw ScriptError("the chosen folder cannot be given to an add-on")
        return canonical
    }

    private fun own(dir: File): Boolean {
        val mine = listOfNotNull(context.dataDir, context.getExternalFilesDir(null)?.parentFile, context.externalCacheDir?.parentFile)
        return mine.any { FolderCopy.inside(dir, it) || FolderCopy.inside(it, dir) }
    }

    private val shareLock = Any()

    private fun shares(addon: AddonContext): List<AddonShares.Share> =
        AddonShares { listOf(AddonShares.Owner(addon.id, addon.dataDir)) }.all()

    private fun inside(dir: File, roots: List<String>) = roots.any { dir.path == it || dir.path.startsWith(it + File.separator) }

    private fun range(args: List<Any?>, call: String, max: Int): Pair<Long, Int> {
        val offset = (args.getOrNull(1) as? Number)?.toLong() ?: 0L
        val length = (args.getOrNull(2) as? Number)?.toLong() ?: throw ScriptError("$call takes a length as argument 3")
        if (offset < 0 || length < 0 || length > max) throw ScriptError("$call reads from offset 0 or later, at most $max bytes")
        return offset to length.toInt()
    }

    private fun read(file: File, offset: Long, length: Int): ByteArray {
        if (!file.isFile) throw ScriptError("${file.path} is not a file")
        java.io.RandomAccessFile(file, "r").use { f ->
            if (offset >= f.length()) return ByteArray(0)
            val out = ByteArray(minOf(length.toLong(), f.length() - offset).toInt())
            f.seek(offset)
            f.readFully(out)
            return out
        }
    }

    /**
     * The files and folders under [root], at most [depth] levels down, by path relative to it with `/`. Hidden entries
     * and folders named in [skip] are left out, and so is what lies in a folder that holds an entry named in [inside],
     * which is listed as a folder only. Links are not followed.
     */
    private fun walk(root: File, depth: Int, limit: Int, skip: Set<String>, inside: Set<String>): Map<String, Any?> {
        if (!root.isDirectory) throw ScriptError("folders.walk: ${root.path} is not a folder")
        val out = ArrayList<Map<String, Any?>>()
        var truncated = false
        fun visit(dir: File, prefix: String, level: Int) {
            val children = dir.listFiles()?.sortedBy { it.name.lowercase() } ?: return
            for (f in children) {
                if (f.name.startsWith(".") || java.nio.file.Files.isSymbolicLink(f.toPath())) continue
                if (out.size >= limit) { truncated = true; return }
                val rel = prefix + f.name
                if (f.isDirectory) {
                    if (f.name.lowercase() in skip) continue
                    val sealed = inside.isNotEmpty() && inside.any { File(f, it).exists() }
                    out += mapOf("path" to rel, "kind" to "folder", "size" to 0L, "modified" to f.lastModified(), "sealed" to sealed)
                    if (!sealed && level < depth) visit(f, "$rel/", level + 1)
                } else if (f.isFile) {
                    out += mapOf("path" to rel, "kind" to "file", "size" to f.length(), "modified" to f.lastModified())
                }
                if (truncated) return
            }
        }
        visit(root, "", 1)
        return mapOf("entries" to out, "truncated" to truncated)
    }

    private fun stat(f: File): Map<String, Any?>? = when {
        f.isDirectory -> mapOf("kind" to "folder", "size" to 0L, "modified" to f.lastModified())
        f.isFile -> mapOf("kind" to "file", "size" to f.length(), "modified" to f.lastModified())
        else -> null
    }

    // Android keeps another app's Android/data and Android/obb folders from DroidDeck from Android 11 on.
    private fun writable(dir: File): Boolean {
        val rel = dir.path.removePrefix(FolderGrants.canonical(storageRoot())).replace(File.separatorChar, '/').trim('/').lowercase()
        if (Build.VERSION.SDK_INT >= 30 && (rel.startsWith("android/data/") || rel.startsWith("android/obb/"))) return false
        var d: File? = dir
        while (d != null && !d.exists()) d = d.parentFile
        return d != null && d.isDirectory && d.canWrite()
    }

    private fun digest(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

    companion object {
        private const val MAX_LIST = 2000
        private const val MAX_WALK = 10_000
        private const val MAX_WALK_DEPTH = 8
        private const val MAX_ZIP_ENTRIES = 50_000
        private const val MAX_BYTES = 1 shl 20
        private const val MAX_EXTRACT = 8 shl 20
    }
}
