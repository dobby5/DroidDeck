// What the add-on knows: the merged catalog, the games the player has, the ports installed, and the jobs it runs in
// the Downloads queue. Pages are drawn from this through View.
import com.droiddeck.addon.DownloadStatus
import com.droiddeck.addon.Game
import com.droiddeck.addon.PackageInfo
import com.droiddeck.addon.Slices
import com.droiddeck.addon.ZipPick
import com.droiddeck.addon.app
import com.droiddeck.addon.await
import com.droiddeck.addon.jso
import com.droiddeck.addon.keys
import com.droiddeck.addon.obj
import com.droiddeck.addon.pause
import kotlin.js.Date
import kotlin.js.JSON
import kotlin.math.min

enum class JobKind(val wire: String) { APK("apk"), DATA("data"), STORE("store") }

/** A download of a game's files from Steam or GOG, kept in storage while it runs so it resumes after a restart. */
external interface StoreJob {
    var port: String
    var need: String?
    var store: String
    var id: String
    var os: String
    var branch: String
    var target: String
    var bytes: Double
    var label: String
}

class CopyPlan(
    val port: Port,
    val need: DataNeed?,
    val source: String,
    /** A folder, or with [zip] the archive's path. */
    val target: String,
    val zip: Boolean,
    val only: List<String>,
    val move: Boolean,
    val keepExisting: Boolean,
)

private external interface FeedMeta {
    val etag: String?
    val at: Double
}

object State {
    private const val CHECK_EVERY_MS = 6 * 60 * 60 * 1000
    private const val CACHE_VERSION = 2

    var ports: List<Port> = emptyList()
    var loading = false
    var loaded = false
    var found: Map<String, List<Found>> = emptyMap()
    /** Every installed build of each port, the one the add-on last installed first. */
    var installed: Map<String, List<Installed>> = emptyMap()
    var conflicts: Map<String, List<String>> = emptyMap()
    val errors = HashMap<String, String>()
    var info: Map<String, PackageInfo> = emptyMap()
    var checkedAt = 0.0

    /** Called whenever something a page shows changed. */
    private var changed: () -> Unit = { version++ }

    /** Counts the changes, so a page can keep what it worked out until the next one. */
    var version = 0
        private set

    fun onChange(fn: () -> Unit) {
        changed = {
            version++
            fn()
        }
    }

    private fun storedList(key: String): List<String> = app.storage.get<Array<String>>(key)?.toList() ?: emptyList()

    private fun <T> table(key: String): MutableMap<String, T> {
        val out = LinkedHashMap<String, T>()
        val o = record(app.storage.get<Any>(key))
        if (o == null) return out
        for (k in keys(o)) out[k] = o[k].unsafeCast<T>()
        return out
    }

    fun delivered(): Map<String, String> = stringMap(app.storage.get<Any>("delivered"))
    fun partial(): List<String> = storedList("partial")
    fun incompatible(): List<String> = storedList("incompatible")

    fun deliveryKey(portId: String, need: DataNeed?): String = "$portId|${need?.id ?: ""}"

    fun deliveredAny(portId: String): Boolean {
        val marks = partial()
        return delivered().any { (k, v) -> k.startsWith("$portId|") && !GameData.isPartial(marks, v) }
    }

    private fun markPartial(path: String) {
        app.storage.set("partial", GameData.begin(partial(), path))
    }

    private fun markDelivered(key: String, path: String, folder: Boolean) {
        app.storage.set("partial", GameData.finish(partial(), path, folder))
        app.storage.set("delivered", delivered() + (key to path))
    }

    fun setError(portId: String, message: String?) {
        if (message == null) errors.remove(portId) else errors[portId] = message
        changed()
    }

    private val UNSAFE_KEY = Regex("[^A-Za-z0-9_.-]")

    private val safeIds = HashMap<String, String>()

    fun jobKey(kind: JobKind, portId: String): String = "${kind.wire}.${safeIds.getOrPut(portId) { portId.replace(UNSAFE_KEY, "_") }}".take(64)

    private var jobs: HashMap<String, DownloadStatus>? = null

    /** Runs [fn] with every job read from one list of the queue, as a page of several hundred rows asks for each. */
    fun <T> withJobs(fn: () -> T): T {
        if (jobs != null) return fn()
        val all = HashMap<String, DownloadStatus>()
        for (s in app.downloads.list()) all[s.key] = s
        jobs = all
        try {
            return fn()
        } finally {
            jobs = null
        }
    }

    /** False only inside [withJobs] when the queue holds nothing. */
    fun mayHaveJobs(): Boolean = jobs?.isNotEmpty() ?: true

    fun job(kind: JobKind, portId: String): DownloadStatus? {
        val key = jobKey(kind, portId)
        val list = jobs
        return if (list != null) list[key] else app.downloads.status(key)
    }

    fun isActive(s: DownloadStatus?): Boolean = s != null && (s.state == "queued" || s.state == "running" || s.state == "paused")

    fun active(kind: JobKind, portId: String): DownloadStatus? = job(kind, portId)?.takeIf { isActive(it) }

    fun failed(kind: JobKind, portId: String): String? {
        val s = job(kind, portId)
        return if (s != null && s.state == "failed") s.error else null
    }

    // An action held while the player grants something in Android's settings. It runs when they come back with it granted;
    // coming back without it drops the action, and with it the rest of an "Update all".
    private class Waiting(val granted: () -> Boolean, val action: () -> Unit)

    private var waiting: Waiting? = null

    fun whenAllowed(granted: () -> Boolean, ask: () -> Unit, action: () -> Unit) {
        if (granted()) {
            waiting = null
            action()
            return
        }
        waiting = Waiting(granted, action)
        ask()
    }

    fun resumeWaiting() {
        val w = waiting
        waiting = null
        if (w == null) return
        if (w.granted()) w.action() else queue.clear()
    }

    private fun read(path: String): dynamic = if (app.files.exists(path)) JSON.parse<Any?>(app.files.read(path)) else null

    private class FeedAnswer(val json: dynamic, val changed: Boolean)

    private fun feedMeta(etag: String?, at: Double): FeedMeta = obj("etag" to etag, "at" to at).unsafeCast<FeedMeta>()

    /** A feed's shaped JSON, revalidated with its ETag; [FeedAnswer.changed] when the answer is new. */
    private suspend fun feed(f: Feed, shape: Any, force: Boolean, offline: Boolean): FeedAnswer {
        val file = "feeds/${f.id}.json"
        val metas = table<FeedMeta>("feeds")
        val meta = metas[f.id]
        val cached = app.files.exists(file)
        if (offline || (cached && meta != null && !force && Date.now() - meta.at < CHECK_EVERY_MS)) return FeedAnswer(read(file), false)
        return try {
            val etag = meta?.etag
            val headers = if (cached && etag != null) mapOf("If-None-Match" to etag) else emptyMap()
            val r = app.net.request(url = f.url, headers = headers, timeout = 60000, json = shape).await()
            if (r.status == 304 && cached) {
                app.storage.set("feeds", metas + (f.id to feedMeta(etag, Date.now())))
                FeedAnswer(read(file), false)
            } else {
                if (!r.ok || r.json == null) throw Exception("HTTP ${r.status}")
                app.files.write(file, JSON.stringify(r.json))
                app.storage.set("feeds", metas + (f.id to feedMeta(stringOrNull(r.headers["etag"]), Date.now())))
                FeedAnswer(r.json, true)
            }
        } catch (e: Throwable) {
            app.log.warn("${f.id}: ${message(e)}")
            FeedAnswer(read(file), false)
        }
    }

    /** The merged catalog, read in slices so no callback outlasts the engine's budget. */
    private suspend fun build(recompa: dynamic, buddy: dynamic, plans: dynamic, abis: List<String>): List<Port> {
        val slices = Slices()
        val ours = ArrayList<Port>()
        val ports = records(at(recompa, "ports"))
        for (i in ports.indices step 4) {
            ours += Catalog.fromRecompaPorts(ports.subList(i, min(i + 4, ports.size)), abis)
            slices.next()
        }
        val android = LinkedHashMap<String, AndroidPlan>()
        val byGame = record(at(plans, "plans"))
        if (byGame != null) {
            for (key in keys(byGame)) {
                Catalog.androidPlan(byGame[key])?.let { android[key.lowercase()] = it }
                slices.next()
            }
        }
        val theirs = ArrayList<Port>()
        val games = records(at(buddy, "games"))
        for (i in games.indices step 20) {
            theirs += Catalog.fromDecompBuddyGames(games.subList(i, min(i + 20, games.size)), android)
            slices.next()
        }
        val merged = Catalog.Merger(ours)
        for (p in theirs) {
            merged.add(p)
            slices.next()
        }
        return Catalog.withForkOverrides(merged.ports)
    }

    private suspend fun load(force: Boolean, offline: Boolean): List<Port> {
        val abis = app.packages.abis().toList()
        val a = feed(Catalog.RECOMPA, Catalog.RECOMPA_SHAPE, force, offline)
        val b = feed(Catalog.DECOMP_BUDDY, Catalog.DECOMP_BUDDY_SHAPE, force, offline)
        val c = feed(Catalog.DECOMP_BUDDY_PLANS, Catalog.PLANS_SHAPE, force, offline)
        val cache = record(read("ports.json"))
        if (cache != null && num(cache, "version") == CACHE_VERSION.toDouble() && strings(cache.abis) == abis && !a.changed && !b.changed && !c.changed) {
            val slices = Slices()
            val stored = records(cache.ports)
            val out = ArrayList<Port>(stored.size)
            for (i in stored.indices step 20) {
                out += Catalog.restorePorts(stored.subList(i, min(i + 20, stored.size)))
                slices.next()
            }
            return out
        }
        val ports = build(a.json, b.json, c.json, abis)
        if (ports.isNotEmpty()) {
            val slices = Slices()
            val stored = js("[]")
            for (p in ports) {
                stored.push(Catalog.store(p))
                slices.next()
            }
            app.files.write("ports.json", JSON.stringify(obj("version" to CACHE_VERSION, "abis" to abis, "ports" to stored)))
        }
        return ports
    }

    private suspend fun matches(ports: List<Port>): Map<String, List<Found>> {
        var games: Array<Game> = emptyArray()
        try {
            games = app.library.games().await()
        } catch (e: Throwable) {
            app.log.warn("library: ${message(e)}")
        }
        val index = Match.Index(Match.copies(games))
        pause()
        val slices = Slices()
        val out = HashMap<String, List<Found>>()
        for (p in ports) {
            val f = Match.find(p, index)
            if (f.isNotEmpty()) out[p.id] = f
            slices.next()
        }
        return out
    }

    private suspend fun scanInstalled(ports: List<Port>) {
        val portPackages = table<String>("portPackages")
        val names = (ports.flatMap { Catalog.packages(it) } + portPackages.values).distinct().filter { Apks.validPackage(it) }
        val info = LinkedHashMap<String, PackageInfo>()
        for (i in names.indices step 500) {
            for (p in app.packages.info(names.subList(i, min(i + 500, names.size))).await()) info[p.name] = p
        }
        val facts = Facts(info, table("records"), portPackages) { pkg ->
            try {
                app.packages.digest(pkg).await()
            } catch (e: Throwable) {
                null
            }
        }
        val installed = HashMap<String, List<Installed>>()
        val conflicts = HashMap<String, List<String>>()
        for (port in ports) {
            val mine = portPackages[port.id]
            if (!(mine != null && mine in info) && Catalog.packages(port).none { it in info }) continue
            val r = Apks.scan(port, facts)
            if (r.installed.isNotEmpty()) installed[port.id] = r.installed
            if (r.conflicts.isNotEmpty()) conflicts[port.id] = r.conflicts
        }
        this.info = info
        this.installed = installed
        this.conflicts = conflicts
    }

    private var again = false

    /** Reads the catalogs (from the network when [force] or they are old), the library and the installed ports. */
    suspend fun refresh(force: Boolean = false, offline: Boolean = false) {
        if (loading) {
            if (!offline) again = true
            return
        }
        loading = true
        changed()
        try {
            val ports = load(force, offline)
            val found = matches(ports)
            this.ports = ports
            this.found = found
            scanInstalled(ports)
            val sees = app.folders.access()
            app.storage.set("partial", GameData.prune(partial()) { !sees || exists(it) || busyPath(it) })
            if (!offline) loaded = true
            checkedAt = Date.now()
        } catch (e: Throwable) {
            app.log.error("refresh: ${message(e)}")
        } finally {
            loading = false
            changed()
            if (again) {
                again = false
                launch { refresh() }
            }
        }
    }

    suspend fun refreshInstalled() {
        if (ports.isEmpty()) return
        scanInstalled(ports)
        changed()
    }

    /** At most every 6 hours, once the catalogs were read before: an unchanged catalog costs three small requests. */
    fun checkInBackground() {
        if (loading || Date.now() - checkedAt < CHECK_EVERY_MS || !app.files.exists("ports.json")) return
        launch { refresh(loaded) }
    }

    private fun exists(path: String): Boolean = try {
        app.folders.stat(path) != null
    } catch (e: Throwable) {
        true
    }

    private val activeTargets = HashMap<String, String>()

    private fun busyPath(path: String): Boolean = app.downloads.list().any { s ->
        val target = activeTargets[s.key]
        isActive(s) && (s.key.startsWith("data.") || s.key.startsWith("store.")) && target != null && GameData.within(target, path)
    }

    fun installedOf(portId: String): List<Installed> = installed[portId] ?: emptyList()

    fun firstInstalled(portId: String): Installed? = installedOf(portId).firstOrNull()

    fun preferredApk(port: Port): Apk? = Apks.preferredApk(port, firstInstalled(port.id), incompatible())

    fun update(port: Port): Apk? {
        val i = firstInstalled(port.id) ?: return null
        return Apks.updateFor(port, i)
    }

    fun updates(): List<Port> = ports.filter { update(it) != null }

    private val queue = ArrayList<String>()

    /** One at a time: each update is a download and then Android's own install, which may ask to confirm. */
    suspend fun updateAll() {
        queue.clear()
        queue += updates().map { it.id }
        while (queue.isNotEmpty()) {
            val id = queue.removeAt(0)
            val port = ports.find { it.id == id }
            val a = if (port != null) update(port) else null
            if (port == null || a == null) continue
            if (!installApk(port, a)) break
        }
    }

    fun queued(): Int = queue.size

    /** False when the install did not finish, or waits on a permission first. */
    suspend fun installApk(port: Port, a: Apk): Boolean {
        if (!app.packages.canInstall()) {
            whenAllowed({ app.packages.canInstall() }, { app.packages.allowInstalls() }) {
                launch { if (installApk(port, a) && queue.isNotEmpty()) updateAll() }
            }
            return false
        }
        setError(port.id, null)
        val zip = a.url.lowercase().endsWith(".zip") || a.fileName.lowercase().endsWith(".zip")
        try {
            val r = app.downloads.installApk(
                key = jobKey(JobKind.APK, port.id), url = a.url, label = app.locale.get(Strings.job_apk, port.name), size = a.size,
                cover = port.cover, sha256 = a.sha256, expectPackage = a.pkg, expectSigners = a.signers.ifEmpty { null },
                zip = if (zip) ZipPick(path = a.entryPath, entry = a.zipEntry, sha256 = a.entrySha256) else null,
            ).await()
            val info = app.packages.info(listOf(r.packageName)).await().firstOrNull()
            if (info != null) {
                app.storage.set(
                    "records",
                    table<Any?>("records") + (r.packageName to obj("tag" to a.tag, "repo" to a.repo, "versionCode" to info.versionCode, "updatedAt" to info.updatedAt)),
                )
            }
            app.storage.set("portPackages", table<String>("portPackages") + (port.id to r.packageName))
            return true
        } catch (e: Throwable) {
            val m = message(e)
            if (m != "cancelled") setError(port.id, installError(m))
            val pkg = a.pkg
            if (cpuError(m) && pkg != null && pkg !in incompatible()) app.storage.set("incompatible", incompatible() + pkg)
            return false
        } finally {
            refreshInstalled()
        }
    }

    private val MISSING = Regex("^(.+) is not in (.+)$")

    private fun copyError(m: String, move: Boolean): String {
        val missing = MISSING.find(m)
        if (missing != null) return app.locale.get(Strings.missing_file, missing.groupValues[1])
        if ("the target is inside the source" in m) return app.locale.get(Strings.overlap)
        if (m == "cancelled") return ""
        return app.locale.get(if (move) Strings.move_failed else Strings.copy_failed, m)
    }

    suspend fun copyData(c: CopyPlan) {
        val key = jobKey(JobKind.DATA, c.port.id)
        val one = c.need?.fileName
        val oneFile = one != null
        val only = if (one != null) listOf(one) else c.only
        val result = if (c.zip) c.target else if (oneFile) GameData.join(c.target, GameData.baseName(only[0])) else c.target
        if (c.keepExisting && GameData.isTreePartial(partial(), c.source)) {
            setError(c.port.id, app.locale.get(Strings.zip_source_incomplete))
            return
        }
        setError(c.port.id, null)
        // A ZIP and a single file are written beside their place and renamed into it, so only a folder can be left half done.
        if (!c.zip && !oneFile) markPartial(result)
        activeTargets[key] = result
        val name = c.port.game.trim().ifEmpty { c.port.name }
        try {
            val r = app.folders.copy(
                key = key, label = app.locale.get(if (c.move) Strings.job_move else Strings.job_copy, name), cover = c.port.cover,
                source = c.source, target = c.target, only = only, zip = c.zip, move = c.move, keepExisting = c.keepExisting, oneFile = oneFile,
            ).await()
            markDelivered(deliveryKey(c.port.id, c.need), r.path, !c.zip && !oneFile)
            val origin = r.origin
            if (origin != null && origin.whole) {
                app.log.info("moved ${origin.store}:${origin.id} into ${r.path}; uninstalling what is left of it")
                try {
                    app.library.uninstall(origin.store, origin.id).await()
                } catch (e: Throwable) {
                    app.log.warn("uninstall after move: ${message(e)}")
                }
                launch { refresh(false, true) }
            }
        } catch (e: Throwable) {
            val m = copyError(message(e), c.move)
            if (m != "") setError(c.port.id, m)
        } finally {
            activeTargets.remove(key)
            changed()
        }
    }

    fun storeJob(port: String, need: String?, store: String, id: String, os: String, branch: String, target: String, bytes: Double, label: String): StoreJob =
        jso {
            this.port = port
            this.need = need
            this.store = store
            this.id = id
            this.os = os
            this.branch = branch
            this.target = target
            this.bytes = bytes
            this.label = label
        }

    /** The game's files straight from Steam or GOG into [StoreJob.target], without installing it; resumed after a restart. */
    suspend fun fromStore(j: StoreJob) {
        val key = jobKey(JobKind.STORE, j.port)
        val port = ports.find { it.id == j.port }
        setError(j.port, null)
        markPartial(j.target)
        activeTargets[key] = j.target
        app.storage.set("jobs", table<StoreJob>("jobs") + (key to j))
        try {
            val r = app.library.export(
                key = key, label = j.label, size = j.bytes, cover = port?.cover, store = j.store, id = j.id, target = j.target, os = j.os, branch = j.branch,
            ).await()
            markDelivered("${j.port}|${j.need ?: ""}", r.path, true)
        } catch (e: Throwable) {
            val m = message(e)
            if (m != "cancelled") setError(j.port, m)
        } finally {
            activeTargets.remove(key)
            app.storage.set("jobs", table<StoreJob>("jobs") - key)
            changed()
        }
    }

    fun resumeStoreJobs() {
        for ((key, j) in table<StoreJob>("jobs")) {
            if (!isActive(app.downloads.status(key))) launch { fromStore(j) }
        }
    }

    fun cancel(kind: JobKind, portId: String) {
        app.downloads.cancel(jobKey(kind, portId))
    }

    /** Ports of a game a Library page shows: by Steam app ID when the catalog names one, else by title. */
    fun portsFor(store: String, id: String, title: String, steamAppId: Int?): List<Port> {
        if (title.trim() == "" && steamAppId == null) return emptyList()
        val copy = Copy(if (steamAppId != null) "steam" else store, steamAppId?.toString() ?: id, title, null)
        val index = Match.Index(listOf(copy))
        return ports.filter { Match.find(it, index).isNotEmpty() }
    }
}
