// What the pages show, built from State: plain values for the screens, and the actions their buttons name.
import com.droiddeck.addon.DownloadStatus
import com.droiddeck.addon.GameAction
import com.droiddeck.addon.LocaleKey
import com.droiddeck.addon.SteamPlan
import com.droiddeck.addon.app
import com.droiddeck.addon.await
import com.droiddeck.addon.gameAction
import com.droiddeck.addon.jso
import kotlin.math.max

enum class Filter(val wire: String) {
    ALL("all"), YOURS("yours"), INSTALLED("installed"), UPDATES("updates");

    companion object {
        fun of(wire: String?): Filter = entries.firstOrNull { it.wire == wire } ?: ALL
    }
}

enum class Sort(val wire: String, val label: LocaleKey) {
    SUGGESTED("suggested", Strings.sort_suggested),
    POPULAR("popular", Strings.sort_popular),
    UPDATED("updated", Strings.sort_updated),
    ADDED("added", Strings.sort_added),
    TITLE_ASC("title_asc", Strings.sort_title_asc),
    TITLE_DESC("title_desc", Strings.sort_title_desc);

    companion object {
        fun of(wire: String?): Sort = entries.firstOrNull { it.wire == wire } ?: SUGGESTED
    }
}

enum class Status(val text: LocaleKey, val tone: String) {
    UPDATE(Strings.state_update, "warn"),
    READY(Strings.state_ready, "ok"),
    INSTALLED(Strings.filter_installed, "ok"),
    FOUND(Strings.state_found, "busy"),
    OWNED(Strings.state_owned, "plain"),
}

class PortRow(val port: Port, val found: List<Found>, val installed: Installed?)

/** The Library's button for a game with several ports shows just those, under the game's name. */
class Only(val title: String, val ids: List<String>)

class ListState(var query: String = "", var filter: Filter = Filter.ALL, var sort: Sort = Sort.SUGGESTED, var only: Only? = null)

// The values the screens bind to.

external interface Tile {
    var id: String
    var name: String
    var cover: String
    var shot: String
    var badge: String
    var tone: String
    var store: String
    var line: String
}

external interface Counts {
    var all: Int
    var yours: Int
    var installed: Int
    var updates: Int
}

external interface SortChoice {
    var value: String
    var label: String
}

external interface PortList {
    var shown: Array<Tile>
    var count: Int
    var counts: Counts
    var loading: Boolean
    var note: String
    var allLabel: String
    var updates: Int
    var updateAll: String
    var updating: Boolean
    var sorts: Array<SortChoice>
}

external interface Button {
    var has: Boolean
    var text: String
    var id: String
    var enabled: Boolean
    var link: Boolean
}

external interface Step {
    /** `ok`, `warn` or `busy`. */
    var state: String
    var title: String
    var detail: String
    var tag: String
    var button: Button
    var second: Button
    var last: Boolean
}

external interface Option {
    /** `choice` or `note`. */
    var kind: String
    var label: String
    var status: String
    var selected: Boolean
    var enabled: Boolean
    var copy: String
    var id: String
}

external interface EditRow {
    var label: String
    var value: String
    var open: Boolean
    var toggle: String
    var toggleText: String
    var options: Array<Option>
}

external interface FilesGroup {
    var title: String
    var aboutTitle: String
    var about: String
    var rows: Array<EditRow>
}

external interface Chips {
    var version: String
    var ownership: String
    var owned: Boolean
    var vulkan: String
    var dual: String
}

external interface PageActions {
    var cancel: Button
    var install: Button
    var play: Button
    var openInstalled: Button
    var update: Button
}

external interface Readiness {
    var passing: Int
    var total: Int
    var line: String
    var ready: Boolean
    var title: String
}

external interface About {
    var title: String
    var description: String
    var repos: String
    var via: String
    var project: Button
    var uninstall: Button
}

external interface PortPage {
    var id: String
    var name: String
    var cover: String
    var kind: String
    var chips: Chips
    var actions: PageActions
    var readiness: Readiness
    var steps: Array<Step>
    var files: Array<FilesGroup>
    var builds: Array<Option>
    var about: About
}

object View {
    private fun t(key: LocaleKey, vararg args: Any?): String = app.locale.get(key, *args)

    private val STORES = mapOf(
        "steam" to "Steam", "gog" to "GOG", "epic" to "Epic", "amazon" to "Amazon", "itch" to "itch.io", "humble" to "Humble", "ea" to "EA",
        "ubisoft" to "Ubisoft", "battlenet" to "Battle.net",
    )

    fun storeLabel(id: String): String = STORES[id] ?: (id.take(1).uppercase() + id.drop(1))

    private fun originLabel(origin: String): String = when (origin) {
        "dos" -> "DOS"
        "mac" -> "Mac"
        else -> "PC"
    }

    fun rows(): List<PortRow> = State.ports.map { PortRow(it, State.found[it.id] ?: emptyList(), State.firstInstalled(it.id)) }

    private fun local(r: PortRow): Found? = r.found.find { it.installed }

    private val SPACES = Regex("\\s+")

    fun matchesQuery(r: PortRow, query: String): Boolean {
        if (query.isBlank()) return true
        val words = query.trim().split(SPACES).filter { it != "" }.map { it.lowercase() }
        if (words.isEmpty()) return true
        val hay = (Catalog.titles(r.port) + Catalog.repos(r.port)).map { it.lowercase() }
        return words.all { w -> hay.any { w in it } }
    }

    /** "Your games" are the ones still to set up: an installed port is under "Installed" instead. */
    fun matchesFilter(r: PortRow, f: Filter): Boolean = when (f) {
        Filter.ALL -> true
        Filter.YOURS -> r.found.isNotEmpty() && r.installed == null
        Filter.INSTALLED -> r.installed != null
        Filter.UPDATES -> State.update(r.port) != null
    }

    /** Installed ports first, then games whose files are on this device, then games the player owns. */
    fun rank(r: PortRow): Int = when {
        r.installed != null -> 0
        local(r) != null -> 1
        r.found.isNotEmpty() -> 2
        else -> 3
    }

    fun status(r: PortRow): Status? = when {
        r.installed != null && State.update(r.port) != null -> Status.UPDATE
        r.installed != null && State.deliveredAny(r.port.id) -> Status.READY
        r.installed != null -> Status.INSTALLED
        local(r) != null -> Status.FOUND
        r.found.isNotEmpty() -> Status.OWNED
        else -> null
    }

    private class Keyed(val row: PortRow, val name: String, val rank: Int, val updated: String)

    fun visible(list: List<PortRow>, query: String, filter: Filter, sort: Sort): List<PortRow> {
        val byName = compareBy<Keyed> { it.name }
        val order: Comparator<Keyed> = when (sort) {
            Sort.SUGGESTED -> compareBy<Keyed> { it.rank }.thenByDescending { it.row.port.downloads }.then(byName)
            Sort.POPULAR -> compareByDescending<Keyed> { it.row.port.downloads }.then(byName)
            Sort.UPDATED -> compareByDescending<Keyed> { it.updated }.then(byName)
            Sort.ADDED -> compareByDescending<Keyed> { it.row.port.added }.then(byName)
            Sort.TITLE_ASC -> byName
            Sort.TITLE_DESC -> byName.reversed()
        }
        // Each row's keys are worked out once: a sort of 500 rows compares several thousand pairs.
        return list.filter { matchesQuery(it, query) && matchesFilter(it, filter) }
            .map { Keyed(it, it.port.name.lowercase(), rank(it), Catalog.updated(it.port)) }
            .sortedWith(order)
            .map { it.row }
    }

    private fun working(id: String): Boolean = State.mayHaveJobs() && JobKind.entries.any { State.active(it, id) != null }

    fun tile(r: PortRow): Tile {
        val p = r.port
        val s = status(r)
        val u = State.update(p)
        val busy = working(p.id)
        val line = if (u != null && r.installed != null) "${r.installed.tag ?: r.installed.version ?: ""} → ${u.tag}"
        else if (p.game.lowercase() != p.name.lowercase() && p.game.trim() != "") p.game
        else originLabel(p.origin)
        return jso {
            id = p.id
            name = p.name
            cover = p.cover ?: ""
            shot = p.screenshots.firstOrNull() ?: ""
            badge = if (busy) t(Strings.working) else if (s != null) t(s.text) else ""
            tone = if (busy) "busy" else s?.tone ?: "plain"
            store = if (r.found.isNotEmpty()) storeLabel(r.found[0].copy.store) else ""
            this.line = line
        }
    }

    private class Listing(
        val version: Int, val ports: List<Port>, val found: Map<String, List<Found>>, val installed: Map<String, List<Installed>>,
        val query: String, val filter: Filter, val sort: Sort, val only: Only?,
        val empty: Boolean, val shown: List<PortRow>, val counts: Counts, val pending: Int,
    )

    private var listing: Listing? = null

    // The list is drawn again on every download tick; its rows, order and counts change only with the state.
    private fun listing(v: ListState): Listing {
        listing?.let {
            if (it.version == State.version && it.ports === State.ports && it.found === State.found && it.installed === State.installed &&
                it.query == v.query && it.filter == v.filter && it.sort == v.sort && it.only === v.only
            ) return it
        }
        val all = rows()
        val only = v.only
        val searched = all.filter { matchesQuery(it, v.query) && (only == null || it.port.id in only.ids) }
        fun countOf(f: Filter) = searched.count { matchesFilter(it, f) }
        val counted = jso<Counts> {
            this.all = countOf(Filter.ALL)
            yours = countOf(Filter.YOURS)
            installed = countOf(Filter.INSTALLED)
            updates = countOf(Filter.UPDATES)
        }
        return Listing(
            State.version, State.ports, State.found, State.installed, v.query, v.filter, v.sort, v.only,
            all.isEmpty(), visible(searched, "", v.filter, v.sort), counted, State.updates().size,
        ).also { listing = it }
    }

    fun list(v: ListState): PortList {
        val l = listing(v)
        val only = v.only
        val shown = l.shown
        val counted = l.counts
        val pending = l.pending
        val note = when {
            l.empty -> if (State.loading) "" else t(Strings.empty)
            shown.isEmpty() -> t(if (v.filter == Filter.YOURS && v.query.trim() == "") Strings.none_yours else Strings.none_here)
            else -> ""
        }
        return jso {
            this.shown = shown.map { tile(it) }.toTypedArray()
            count = shown.size
            counts = counted
            loading = State.loading && l.empty
            this.note = note
            allLabel = if (only != null) "${only.title} · ${counted.all}  ✕" else "${t(Strings.filter_all)} · ${counted.all}"
            updates = pending
            updateAll = t(Strings.update_all, pending)
            updating = State.mayHaveJobs() && State.ports.any { State.active(JobKind.APK, it.id) != null }
            sorts = Sort.entries.map { s -> jso<SortChoice> { value = s.wire; label = t(s.label) } }.toTypedArray()
        }
    }

    /** What a job is doing, as the Downloads queue sees it: bytes, speed and time left. */
    fun jobText(d: DownloadStatus, kind: JobKind): String {
        val out = ArrayList<String>()
        when {
            d.state == "queued" -> out += t(Strings.job_queued, max(d.position, 1))
            d.state == "paused" -> out += t(Strings.job_paused)
            d.stage == "install" && kind == JobKind.APK -> out += t(Strings.waiting_android)
            d.total > 0 -> out += "${formatBytes(d.done)} / ${formatBytes(d.total)}"
            else -> out += t(if (kind == JobKind.APK) Strings.downloading_apk else Strings.copying_start)
        }
        if (d.speed > 0) out += formatSpeed(d.speed)
        if (d.eta >= 0 && d.state == "running") out += t(Strings.left, formatEta(d.eta))
        return out.joinToString(" · ")
    }

    private enum class Remote { STEAM, GOG, LOCAL }

    private enum class Dest { PORT, NEW, ZIP, CUSTOM }

    // The detail page keeps the player's choices per need, and the answers of slow questions it asked the host.
    private class Choices {
        var source: String? = null
        var sourcePicked = false
        var customSource: String? = null
        /** Null until the player picks; [Remote.LOCAL] for a folder on the device. */
        var remote: Remote? = null
        var dest: Dest? = null
        var customDest: String? = null
        var onlyNamed = false
        var move = false
        var branch: String? = null
        val open = HashMap<String, Boolean>()
    }

    private class Pick(val repo: String, val pkg: String?)

    private val choices = HashMap<String, Choices>()
    private val picked = HashMap<String, Pick>()
    private val answers = HashMap<String, Any?>()
    private val asking = HashSet<String>()
    private var redraw: () -> Unit = {}

    fun onRedraw(fn: () -> Unit) {
        redraw = fn
    }

    /** The host's answer to [key], asked once with [ask]; null until it comes, and the page is drawn again then. */
    private fun <T> answer(key: String, ask: suspend () -> T): T? {
        if (key in answers) return answers[key].unsafeCast<T?>()
        if (asking.add(key)) {
            launch {
                try {
                    answers[key] = ask()
                } catch (e: Throwable) {
                    app.log.debug("$key: ${message(e)}")
                    answers[key] = null
                }
                asking.remove(key)
                redraw()
            }
        }
        return null
    }

    /** Forgets what the host said about files and folders, after a job ended or the player came back to DroidDeck. */
    fun forgetDisk() {
        for (k in answers.keys.toList()) if (!k.startsWith("plan:")) answers.remove(k)
    }

    private val actions = HashMap<String, () -> Unit>()

    fun run(id: String) {
        actions[id]?.invoke()
    }

    private fun action(id: String, fn: () -> Unit): String {
        actions[id] = fn
        return id
    }

    private val noButton: Button = jso { has = false; text = ""; id = ""; enabled = false; link = false }

    private fun button(text: String, id: String, fn: () -> Unit, enabled: Boolean = true): Button = jso {
        has = true
        this.text = text
        this.id = action(id, fn)
        this.enabled = enabled
        link = false
    }

    private fun step(state: String, title: String, detail: String?, tag: String, b: Button = noButton, second: Button = noButton): Step = jso {
        this.state = state
        this.title = title
        this.detail = detail ?: ""
        this.tag = tag
        button = b
        this.second = second
        last = false
    }

    private fun downloadsLink(portId: String): Button = jso {
        has = true
        text = t(Strings.see_downloads)
        id = action("downloads:$portId") { app.navigation.open("downloads") }
        enabled = true
        link = true
    }

    private fun option(label: String, status: String?, selected: Boolean, id: String, fn: () -> Unit, enabled: Boolean = true, copy: String? = null): Option =
        jso {
            kind = "choice"
            this.label = label
            this.status = status ?: ""
            this.selected = selected
            this.enabled = enabled
            this.copy = copy ?: ""
            this.id = action(id, fn)
        }

    private fun note(text: String): Option = jso {
        kind = "note"
        label = text
        status = ""
        selected = false
        enabled = false
        copy = ""
        id = ""
    }

    private class FilesResult(val steps: List<Step>, val done: Boolean, val zipToImport: Boolean, val group: FilesGroup)

    private fun root(): String = app.folders.storageRoot()

    /** Asks for all-files access first; the action runs when the player comes back with it. */
    private fun withAccess(fn: () -> Unit) {
        State.whenAllowed({ app.folders.access() }, { app.folders.askAccess() }, fn)
    }

    /** [path] itself when a granted folder holds it, else the folder the player confirms for it (null when they cancel). */
    private suspend fun granted(path: String, title: String): String? {
        if (app.folders.granted().any { GameData.within(path, it) }) return path
        return app.folders.pick(title = title, suggested = path).await()
    }

    private fun stagingRoot(): String = GameData.join(root(), GameData.STAGING)

    /** A target under DroidDeck's staging folder: one confirmation covers every port's. */
    private suspend fun grantedTarget(target: String, title: String): String? {
        val base = stagingRoot()
        if (GameData.within(target, base) && app.folders.granted().none { GameData.within(target, it) }) {
            val got = app.folders.pick(title = title, suggested = base).await() ?: return null
            return if (got == base) target else GameData.join(got, target.substring(base.length + 1))
        }
        return granted(target, title)
    }

    private suspend fun holdsGame(dir: String, need: DataNeed?, marks: List<String>): Boolean {
        val s = app.folders.stat(dir)
        if (s == null || s.kind != "folder") return false
        if (need?.fileName != null) {
            val f = app.folders.locate(dir, need.fileName).await()
            return f != null && app.folders.stat(f)?.kind == "file" && !GameData.isPartial(marks, f)
        }
        if (GameData.isPartial(marks, dir)) return false
        if (need != null && need.names.isNotEmpty()) {
            for (n in need.names) {
                val f = app.folders.locate(dir, n).await()
                if (f == null || GameData.isPartial(marks, f)) return false
            }
            return true
        }
        return app.folders.size(dir).await() > 0
    }

    private suspend fun <T> safely(otherwise: T, fn: suspend () -> T): T = try {
        fn()
    } catch (e: Throwable) {
        otherwise
    }

    private class ZipInput(val file: String, val isZip: Boolean)

    private suspend fun openSa2Input(files: List<String>): ZipInput? {
        for (f in files) {
            if (!f.lowercase().endsWith(".zip") || app.folders.stat(f)?.kind != "file") continue
            if (GameData.openSa2Zip(app.folders.zipEntries(f).await().map { Entry(it.name, it.size) })) return ZipInput(f, true)
        }
        for (f in files) {
            if (app.folders.stat(f)?.kind != "folder") continue
            val exe = app.folders.locate(f, "sonic2app.exe").await()
            val resource = GameData.join(f, "resource")
            if (exe != null && (app.folders.stat(exe)?.size ?: 0.0) > 0 && app.folders.stat(resource)?.kind == "folder" && app.folders.size(resource).await() > 0) {
                return ZipInput(f, false)
            }
        }
        return null
    }

    // A build's own folder under Android/data, media or obb.
    private val APP_FOLDER = Regex("/Android/(data|media|obb)/")

    private fun files(r: PortRow, need0: DataNeed?, a: Apk?, inst: Installed?, several: Boolean): FilesResult {
        val p = r.port
        val need = if (need0 != null) GameData.forBuild(need0, Catalog.packages(p), a?.pkg) else null
        val key = "${p.id}/${need?.id ?: ""}"
        val u = choices.getOrPut(key) { Choices() }
        val rootPath = root()
        val zipImport = (need == null || need.fileName == null) && GameData.openSa2UsesZip(a)
        // DroidDeck's store installs are Windows builds, so a port that needs the macOS or Linux build is not offered them.
        // A port that runs only one store's build is never offered another store's copy, download or install.
        val onlyStore = Catalog.storeOnly(p, need)
        val usable = r.found.filter { onlyStore == null || it.copy.store == onlyStore }
        val localCopies = if (need?.os != null) emptyList() else usable.filter { it.installed }
        val ownedOnly = usable.filter { !it.installed }
        val folders = localCopies.mapNotNull { it.copy.folder }
        val chosen = u.source
        val source = if (u.sourcePicked) u.customSource else if (chosen != null && chosen in folders) chosen else folders.firstOrNull()
        val steamAppId = usable.find { it.copy.store == "steam" && it.copy.id != null }?.copy?.id
        val os = need?.os ?: "windows"
        val osName = when (os) {
            "macos" -> "macOS"
            "linux" -> "Linux"
            else -> "Windows"
        }
        // GOG installs the Windows build, so it can download straight into the folder only for ports that use that build.
        val gog = if (os == "windows") usable.find { it.copy.store == "gog" && it.copy.id != null } else null
        val remote: Remote? = when (u.remote) {
            null -> if (u.sourcePicked || localCopies.isNotEmpty()) null else if (steamAppId != null) Remote.STEAM else if (gog != null) Remote.GOG else null
            Remote.LOCAL -> null
            else -> u.remote
        }
        val fromSteam = remote == Remote.STEAM && steamAppId != null
        val appId = steamAppId?.toIntOrNull()
        val publicPlan: SteamPlan? = if (appId != null) answer("plan:$steamAppId|$os|public") { app.library.steamPlan(appId, os, "public").await() } else null
        val branches = publicPlan?.branches?.toList() ?: emptyList()
        val suggested = if (branches.isNotEmpty()) branchFor((if (need != null) Catalog.needText(need) else "") + "\n" + p.description, branches) else null
        val branch = u.branch ?: suggested ?: "public"
        val planKey = "plan:$steamAppId|$os|$branch"
        val plan: SteamPlan? = when {
            appId == null -> null
            branch == "public" -> publicPlan
            else -> answer(planKey) { app.library.steamPlan(appId, os, branch).await() }
        }
        val planKnown = appId != null && planKey in answers
        val sourceSize = if (source != null) answer("size:$source") { app.folders.size(source).await() } ?: 0.0 else 0.0
        val portFolder = need?.path
        val kind = GameData.kindOf(portFolder)
        val ownerPkg = GameData.packageOfFolder(portFolder)
        val ownerInstalled = ownerPkg != null && ownerPkg in State.info
        val portTarget = if (portFolder != null) GameData.defaultTarget(p, need, rootPath) else null
        val sdk = app.packages.sdk()
        val portWritable = portTarget != null && GameData.mayWrite(portFolder, sdk, ownerInstalled)
        val zipFits = need == null || need.zipOk || need.delivery == Delivery.IN_APP_PICKER
        var dest = u.dest ?: when {
            zipImport && remote == null -> Dest.ZIP
            portTarget != null && portWritable -> Dest.PORT
            need != null && need.wantsZip && zipFits -> Dest.ZIP
            else -> Dest.NEW
        }
        // A store download is written as a folder: a ZIP chosen before it gives way to a new folder.
        if (remote != null && dest == Dest.ZIP) dest = Dest.NEW
        if (dest == Dest.PORT && !portWritable) dest = Dest.NEW
        val present: List<String> = if (source != null && need != null && need.fileName == null && need.names.isNotEmpty()) {
            answer("holds:$source|${need.names.joinToString("|")}") { app.folders.holds(source, need.names).await().toList() } ?: emptyList()
        } else emptyList()
        val sourceStore = localCopies.find { it.copy.folder == source }?.copy?.store
        val stagingPath = GameData.staging(p, rootPath)
        val target = when (dest) {
            Dest.PORT -> portTarget
            Dest.CUSTOM -> u.customDest
            else -> stagingPath
        }
        val zip = dest == Dest.ZIP && remote == null
        val preserveZip = zipImport && zip
        val moveFiles = u.move && !preserveZip
        val running: JobKind? = when {
            State.active(JobKind.DATA, p.id) != null -> JobKind.DATA
            State.active(JobKind.STORE, p.id) != null -> JobKind.STORE
            else -> null
        }
        val mayWrite = app.folders.access()
        val name = p.game.trim().ifEmpty { p.name }
        fun zipTarget(to: String) = if (to.lowercase().endsWith(".zip")) to else "$to.zip"

        val goLabel: String
        val goEnabled: Boolean
        val go: () -> Unit
        if (fromSteam) {
            val bytes = if (plan != null) (if (plan.downloadBytes > 0) plan.downloadBytes else plan.installBytes) else 0.0
            goLabel = if (bytes > 0) t(Strings.steam_go, formatBytes(bytes)) else t(Strings.steam_go_unknown)
            goEnabled = plan != null && plan.error == null && target != null
            go = {
                withAccess {
                    launch {
                        val to = grantedTarget(target!!, t(Strings.to))
                        if (to != null) {
                            val label = t(Strings.job_store, name, if (os == "windows") "Steam" else osName)
                            State.fromStore(State.storeJob(p.id, need?.id, "steam", steamAppId!!, os, branch, to, bytes, label))
                        }
                    }
                }
            }
        } else if (remote == Remote.GOG && gog != null) {
            goLabel = t(Strings.store_go, "GOG")
            goEnabled = target != null
            go = {
                withAccess {
                    launch {
                        val to = grantedTarget(target!!, t(Strings.to))
                        if (to != null) State.fromStore(State.storeJob(p.id, need?.id, "gog", gog.copy.id!!, "windows", "public", to, 0.0, t(Strings.job_store, name, "GOG")))
                    }
                }
            }
        } else {
            goLabel = when {
                moveFiles && sourceSize > 0 -> t(Strings.move_size, formatBytes(sourceSize))
                moveFiles -> t(Strings.move)
                sourceSize > 0 -> t(Strings.copy_size, formatBytes(sourceSize))
                else -> t(Strings.copy)
            }
            goEnabled = source != null && target != null
            go = {
                val from = source!!
                val names = if (u.onlyNamed) present else emptyList()
                val move = moveFiles
                withAccess {
                    launch {
                        val to = grantedTarget(target!!, t(Strings.to))
                        if (to != null) State.copyData(CopyPlan(p, need, from, if (zip) zipTarget(to) else to, zip, names, move, preserveZip))
                    }
                }
            }
        }
        fun goButton(label: String) = button(label, "go:$key", go, goEnabled)
        val sourceLine: String? = when {
            fromSteam -> t(if (need?.os != null) Strings.from_steam_os else Strings.from_steam, osName)
            remote == Remote.GOG -> t(Strings.from_store, "GOG")
            source != null -> localCopies.find { it.copy.folder == source }?.let { "${storeLabel(it.copy.store)} · ${it.copy.title}" } ?: source
            else -> null
        }
        val portLabel = when (need?.pathSource) {
            PathSource.INSTRUCTIONS -> Strings.to_text_folder
            PathSource.DECOMP_BUDDY -> Strings.to_buddy_folder
            else -> Strings.to_port_folder
        }
        val destLabel = t(when (dest) {
            Dest.PORT -> portLabel
            Dest.NEW -> Strings.to_new_folder
            Dest.ZIP -> if (zipImport) Strings.to_zip_in_folder else Strings.to_zip
            Dest.CUSTOM -> Strings.to_choose
        })
        val zipPath = if (zipImport) GameData.parent(stagingPath) else "$stagingPath.zip"
        val destPath = if (dest == Dest.ZIP) zipPath else target

        // Files copied before, or by hand, count when the port's folder or the staging one has them.
        val marks = State.partial()
        val recorded0 = State.delivered()[State.deliveryKey(p.id, need)]
        // A copy into another build's private folder doesn't serve this one.
        val recorded = if (recorded0 != null && APP_FOLDER.containsMatchIn(recorded0) && (portTarget == null || !GameData.within(recorded0, portTarget))) null else recorded0
        val diskKey = "disk:$key|$portTarget|$recorded|${marks.joinToString("|")}|$zipImport"
        val zipInput: ZipInput? = if (running == null && zipImport) {
            answer(diskKey) { openSa2Input(listOfNotNull(recorded, "$stagingPath.zip", stagingPath).distinct().filter { !GameData.isTreePartial(marks, it) }) }
        } else null
        val out: String? = when {
            running != null -> null
            zipImport -> zipInput?.file
            else -> answer<String?>(diskKey) {
                if (recorded != null) {
                    val s = app.folders.stat(recorded)
                    if (s != null && (if (s.kind == "folder") safely(false) { holdsGame(recorded, need, marks) } else !GameData.isPartial(marks, recorded))) {
                        return@answer recorded
                    }
                }
                for (dir in listOfNotNull(portTarget, stagingPath)) {
                    if (safely(false) { holdsGame(dir, need, marks) }) return@answer dir
                }
                val z = "$stagingPath.zip"
                if (!GameData.isPartial(marks, z) && zipFits && app.folders.stat(z)?.kind == "file" &&
                    GameData.zipHoldsGame(app.folders.zipEntries(z).await().map { Entry(it.name, it.size) }, need)
                ) return@answer z
                null
            }
        }
        fun stepTitle(k: LocaleKey) = if (several && need != null) "${t(k)}: ${need.label}" else t(k)
        val error = State.failed(JobKind.DATA, p.id) ?: State.failed(JobKind.STORE, p.id) ?: State.errors[p.id]
        val steps = ArrayList<Step>()
        if (out == null && running == null && !mayWrite) {
            steps += step(
                "warn", t(Strings.check_files_access), t(Strings.check_files_access_detail), "port-check-files-access",
                button(t(Strings.allow), "access:$key", { app.folders.askAccess() }),
            )
        }
        val owned = if (localCopies.isEmpty() && need?.os == null) {
            ownedOnly.find { (steamAppId == null || it.copy.store != "steam") && (gog == null || it.copy.store != "gog") }
        } else null
        val tag = "port-check-files"
        val runningJob = if (running != null) State.job(running, p.id) else null
        when {
            running != null && runningJob != null -> {
                val moving = State.active(JobKind.DATA, p.id) != null && u.move
                steps += step(
                    "busy", stepTitle(if (moving) Strings.check_files_busy_move else Strings.check_files_busy), jobText(runningJob, running), tag,
                    downloadsLink(p.id), button(t(Strings.cancel), "cancel-files:$key", { State.cancel(running, p.id) }),
                )
            }
            zipInput != null && !zipInput.isZip -> {
                val folder = zipInput.file
                val sameZip = zip && source == folder && target == folder
                steps += step(
                    "warn", t(Strings.zip_needed), error ?: t(Strings.zip_needed_detail), tag,
                    button(t(Strings.make_zip), "make-zip:$key", {
                        withAccess { launch { State.copyData(CopyPlan(p, need, folder, zipTarget(folder), true, emptyList(), false, true)) } }
                    }),
                    if (!sameZip && goEnabled) goButton(goLabel) else noButton,
                )
            }
            zipInput != null && zipInput.isZip -> {
                steps += step(
                    "ok", t(Strings.zip_import), listOfNotNull(error, t(Strings.zip_import_detail, zipInput.file)).filter { it != "" }.joinToString("\n"), tag,
                    if (goEnabled) goButton(t(if (moveFiles) Strings.move_again else Strings.copy_again)) else noButton,
                )
            }
            out != null -> {
                val picker = need?.delivery == Delivery.IN_APP_PICKER || GameData.within(out, GameData.parent(stagingPath))
                steps += step(
                    "ok", stepTitle(Strings.check_files_ok), listOfNotNull(t(Strings.copied, out), if (picker) t(Strings.copied_pick, p.name) else null).joinToString("\n"),
                    tag, goButton(t(if (moveFiles) Strings.move_again else Strings.copy_again)),
                )
            }
            sourceLine != null -> {
                steps += step("warn", stepTitle(Strings.check_files), error ?: listOfNotNull(sourceLine, destPath).filter { it != "" }.joinToString(" → "), tag, goButton(goLabel))
            }
            owned != null -> {
                val store = storeLabel(owned.copy.store)
                steps += step(
                    "warn", stepTitle(Strings.check_files_get), t(Strings.owned_install_first, store), tag,
                    button(t(Strings.install_game, store), "install-game:$key", {
                        try {
                            app.library.install(owned.copy.store, owned.copy.id!!)
                        } catch (e: Throwable) {
                            app.ui.toast(message(e))
                        }
                    }),
                )
            }
            else -> steps += step("warn", stepTitle(Strings.check_files_find), t(Strings.no_copy), tag, button(t(Strings.to_choose), "pick-source:$key", { pickSource(u) }))
        }
        // Files outside Download reach the port by path, which takes its own file access; Download is for its picker.
        val pkg = inst?.pkg
        if (!zipImport && out != null && pkg != null && !GameData.within(out, GameData.parent(stagingPath))) {
            val access = Apks.storageAccess(State.info[pkg], sdk)
            if (access != null) {
                val all = access == StorageAccess.ALL_FILES
                steps += step(
                    if (all) "ok" else "warn", t(Strings.access_open, p.name), t(if (all) Strings.access_all_files else Strings.access_storage, p.name),
                    "port-check-access", button(t(Strings.allow), "file-access:$key", { app.packages.openSettings(pkg, if (all) "allFiles" else "details") }),
                )
            }
        }

        val about = ArrayList<String>()
        if (need != null) {
            if (zipImport) about += t(Strings.opensa2_instructions)
            else if (need.instructions.trim() != "") about += plainText(need.instructions)
            if (need.fileName != null) about += t(Strings.needs_file, need.fileName)
        } else {
            about += t(Strings.needs_unknown)
        }
        if (need?.os != null) about += t(Strings.needs_os, if (need.os == "macos") "macOS" else "Linux", name)
        if (onlyStore != null) about += t(Strings.needs_store, p.name, storeLabel(onlyStore))

        val rowsOut = ArrayList<EditRow>()
        fun edit(id: String, label: String, value: String, options: List<Option>) {
            val open = u.open[id] == true
            rowsOut += jso<EditRow> {
                this.label = label
                this.value = value
                this.open = open
                toggle = action("toggle:$key:$id") {
                    u.open[id] = !open
                    redraw()
                }
                toggleText = t(if (open) Strings.hide else Strings.change)
                this.options = options.toTypedArray()
            }
        }
        fun set(fn: () -> Unit): () -> Unit = {
            fn()
            redraw()
        }
        val fromOptions = ArrayList<Option>()
        localCopies.forEachIndexed { i, f ->
            val folder = f.copy.folder!!
            val how = t(if (f.how == How.EXACT) Strings.match_exact else Strings.match_title)
            val where = if (source == folder && sourceSize > 0) t(Strings.source_size, folder, formatBytes(sourceSize)) else folder
            fromOptions += option(
                "${storeLabel(f.copy.store)} · ${f.copy.title}", "$how · $where", remote == null && source == folder, "src:$key:$i",
                set {
                    u.source = folder
                    u.sourcePicked = false
                    u.remote = Remote.LOCAL
                },
                true, folder,
            )
        }
        if (steamAppId != null) {
            val planError = plan?.error
            val status = when {
                !planKnown -> t(Strings.steam_checking)
                plan == null -> ""
                planError != null -> planError
                plan.downloadBytes <= 0 -> t(Strings.steam_disk, formatBytes(plan.installBytes))
                else -> t(Strings.steam_size, formatBytes(plan.downloadBytes), formatBytes(plan.installBytes))
            }
            fromOptions += option(
                if (need?.os != null) t(Strings.from_steam_os, osName) else t(Strings.from_steam), status, fromSteam, "src-steam:$key",
                set { u.remote = Remote.STEAM },
            )
            if (fromSteam && branches.size > 1) {
                fromOptions += note(t(Strings.steam_version))
                fun order(name: String) = if (name == "public") 0 else if (name == suggested) 1 else 2
                for (b in branches.sortedBy { order(it.name) }) {
                    val label = if (b.name == "public") t(Strings.steam_latest) else b.description.trim().ifEmpty { b.name }
                    fromOptions += option(label, if (b.name == suggested) t(Strings.suggested) else null, branch == b.name, "branch:$key:${b.name}", set { u.branch = b.name })
                }
            }
        }
        if (gog != null) fromOptions += option(t(Strings.from_store, "GOG"), null, remote == Remote.GOG, "src-gog:$key", set { u.remote = Remote.GOG })
        val custom = u.customSource
        if (custom != null) {
            fromOptions += option(
                t(Strings.from_folder), custom, remote == null && source == custom, "src-custom:$key",
                set {
                    u.source = custom
                    u.sourcePicked = true
                    u.remote = Remote.LOCAL
                },
                true, custom,
            )
        }
        fromOptions += option(t(Strings.from_choose), null, false, "src-pick:$key", { pickSource(u) })
        edit("from", t(Strings.from), sourceLine ?: t(Strings.no_copy), fromOptions)
        if (present.isNotEmpty() && remote == null) {
            edit(
                "what", t(Strings.what), if (u.onlyNamed) present.joinToString(", ") else t(Strings.what_all),
                listOf(
                    option(t(Strings.what_all), null, !u.onlyNamed, "what-all:$key", set { u.onlyNamed = false }),
                    option(t(Strings.what_named), present.joinToString(", "), u.onlyNamed, "what-named:$key", set { u.onlyNamed = true }),
                ),
            )
        }
        if (remote == null && source != null) {
            val how = arrayListOf(option(t(Strings.how_copy), t(Strings.how_copy_detail), !moveFiles, "how-copy:$key", set { u.move = false }))
            if (!preserveZip) {
                val detail = if (sourceStore != null) t(Strings.how_move_store, storeLabel(sourceStore)) else t(Strings.how_move_folder)
                how += option(t(Strings.how_move), detail, moveFiles, "how-move:$key", set { u.move = true })
            }
            edit("how", t(Strings.how), t(if (moveFiles) Strings.how_move else Strings.how_copy), how)
        }
        val privateNote = if (portTarget != null && kind == Kind.APP_PRIVATE && sdk >= 30) t(Strings.private_folder, portFolder ?: "", stagingPath) else null
        val toOptions = ArrayList<Option>()
        if (portTarget != null) {
            val hint = if (need?.pathSource == PathSource.INSTRUCTIONS || need?.pathSource == PathSource.DECOMP_BUDDY) t(Strings.suggested) else null
            toOptions += option(
                t(portLabel), listOfNotNull(portTarget, hint).joinToString(" · "), dest == Dest.PORT, "dest-port:$key", set { u.dest = Dest.PORT },
                portWritable, portTarget,
            )
            when {
                privateNote != null -> toOptions += note(privateNote)
                kind == Kind.APP_PRIVATE && !ownerInstalled -> toOptions += note(t(Strings.private_install_first, p.name))
                kind == Kind.APP_PRIVATE -> toOptions += note(t(Strings.private_removed))
                dest == Dest.PORT -> toOptions += note(t(Strings.public_folder))
            }
        }
        toOptions += option(t(Strings.to_new_folder), stagingPath, dest == Dest.NEW, "dest-new:$key", set { u.dest = Dest.NEW }, true, stagingPath)
        if (zipFits && remote == null) {
            toOptions += option(t(if (zipImport) Strings.to_zip_in_folder else Strings.to_zip), zipPath, dest == Dest.ZIP, "dest-zip:$key", set { u.dest = Dest.ZIP }, true, zipPath)
        }
        toOptions += option(t(Strings.to_choose), u.customDest, dest == Dest.CUSTOM, "dest-pick:$key", {
            launch {
                val d = app.folders.pick(title = t(Strings.to_choose)).await()
                if (d != null) {
                    u.customDest = d
                    u.dest = Dest.CUSTOM
                    redraw()
                }
            }
        }, true, u.customDest)
        edit("to", t(Strings.to), listOfNotNull(destLabel, destPath).filter { it != "" }.joinToString(" · ") + (if (privateNote != null) "\n" + privateNote else ""), toOptions)

        return FilesResult(
            steps = steps,
            done = out != null && (!zipImport || (zipInput != null && zipInput.isZip)),
            zipToImport = zipInput != null && zipInput.isZip,
            group = jso {
                title = if (several && need != null) need.label else t(Strings.section_files)
                aboutTitle = need?.label ?: t(Strings.section_files)
                this.about = about.joinToString("\n")
                this.rows = rowsOut.toTypedArray()
            },
        )
    }

    private fun pickSource(u: Choices) {
        launch {
            val d = app.folders.pick(title = t(Strings.from_choose)).await() ?: return@launch
            u.customSource = d
            u.source = d
            u.sourcePicked = true
            u.remote = Remote.LOCAL
            redraw()
        }
    }

    private fun appSteps(r: PortRow, a: Apk?, inst: Installed?, switching: Boolean, upd: Apk?): List<Step> {
        val p = r.port
        val j = State.active(JobKind.APK, p.id)
        val filesError = State.failed(JobKind.DATA, p.id) ?: State.failed(JobKind.STORE, p.id)
        val err = State.failed(JobKind.APK, p.id) ?: State.errors[p.id]?.takeIf { it != filesError }
        val conflict = a?.pkg != null && a.pkg in (State.conflicts[p.id] ?: emptyList())
        // An update asks for the permission when it is pressed; listed here it would hold a playable port below "ready".
        val wantsInstall = inst == null || switching
        val out = ArrayList<Step>()
        if (wantsInstall && !app.packages.canInstall() && j == null) {
            out += step(
                "warn", t(Strings.check_installs), t(Strings.check_installs_detail), "port-check-installs",
                button(t(Strings.allow), "allow-installs:${p.id}", { app.packages.allowInstalls() }),
            )
        }
        val size = if (a != null && a.size > 0) formatBytes(a.size) else null
        val tag = "port-check-app"
        when {
            j != null -> out += step("busy", t(Strings.check_app_busy), jobText(j, JobKind.APK), tag, downloadsLink(p.id))
            inst == null -> {
                val detail = err ?: if (conflict) t(Strings.package_conflict) else listOfNotNull(size, t(Strings.check_app_detail)).joinToString(" · ")
                out += step("warn", t(Strings.check_app), detail, tag)
            }
            inst.trust == Trust.UNVERIFIED && a != null && !switching -> {
                out += step("warn", t(Strings.check_app_ok), err ?: t(Strings.unverified), tag, button(t(Strings.reinstall), "reinstall:${p.id}", { launch { State.installApk(p, a) } }))
            }
            inst.trust == Trust.OLD_KEY -> out += step("warn", t(Strings.check_app_ok), t(Strings.old_key), tag)
            inst.trust == Trust.UNKNOWN_SIGNER -> out += step("warn", t(Strings.check_app_ok), t(Strings.unknown_signer), tag)
            err != null -> out += step("warn", t(Strings.check_app_ok), err, tag)
            else -> {
                val detail = listOfNotNull(inst.tag ?: inst.version, upd?.let { t(Strings.update, it.tag) }).filter { it != "" }.joinToString(" · ")
                out += step("ok", t(Strings.check_app_ok), detail, tag)
            }
        }
        return out
    }

    private class Shown(val open: Boolean, val ready: Boolean, val warning: String?)

    private val readinessOpen = HashMap<String, Shown>()

    /** The port page: header, readiness card, a group per need, builds and about. */
    fun detail(portId: String): PortPage? {
        actions.clear()
        val r = rows().find { it.port.id == portId } ?: return null
        val p = r.port
        val choice = picked[p.id]
        // The catalog is rebuilt on refresh, so a picked build is found again by its repo and package.
        val a = (if (choice != null) p.apks.find { it.repo == choice.repo && it.pkg == choice.pkg } else null) ?: State.preferredApk(p)
        val all = State.installedOf(p.id)
        fun installedOf(b: Apk) = all.find { (b.pkg ?: it.pkg) == it.pkg && (it.repo == null || it.repo == b.repo) }
        // What the page acts on: the chosen build when it is installed; nothing when it has a package of its own that isn't;
        // otherwise the installed build it would replace.
        val inst = if (a != null) installedOf(a) ?: (if (a.pkg != null) all.find { it.pkg == a.pkg } else r.installed) else r.installed
        val isPicked = choice != null
        // Another build than the one installed: a different package, or another fork publishing the same package. An
        // installed copy of unknown origin counts as another build once the player picks one.
        val switching = inst != null && a != null && ((a.pkg != null && a.pkg != inst.pkg) || (if (inst.repo != null) a.repo != inst.repo else isPicked))
        val upd = if (inst != null) Apks.updateFor(p, inst) else null
        val needs: List<DataNeed?> = p.needs.ifEmpty { listOf(null) }
        val fs = needs.map { files(r, it, a, inst, p.needs.size > 1) }
        val steps = appSteps(r, a, inst, switching, upd) + fs.flatMap { it.steps }
        steps.forEachIndexed { i, s -> s.last = i == steps.size - 1 }
        val ready = inst != null && fs.all { it.done } && steps.none { it.state == "warn" && it.tag == "port-check-access" }
        val passing = steps.count { it.state == "ok" }
        val zipToImport = fs.any { it.zipToImport }
        // A failed update leaves the port playable; its error opens the card rather than hide behind Details.
        val warning = steps.find { it.state == "warn" }?.tag
        val ro = readinessOpen[p.id]
        if (ro == null || ro.ready != ready || (warning != null && ro.warning != warning)) {
            val shown = Shown(!ready || zipToImport || warning != null, ready, warning)
            readinessOpen[p.id] = shown
            app.state.set("detailsOpen", shown.open)
        }
        val pending = steps.find { it.state != "ok" }?.title
        val line = if (ready) pending ?: (if (upd != null) t(Strings.update, upd.tag) else "") else pending ?: ""

        val best = r.found.firstOrNull()
        val ownership = when {
            best == null -> t(Strings.data_none)
            best.installed && best.how == How.EXACT -> t(Strings.data_installed, storeLabel(best.copy.store))
            best.installed -> t(Strings.data_installed_by_name, storeLabel(best.copy.store))
            else -> t(Strings.data_owned, storeLabel(best.copy.store))
        }
        val ownershipOk = best != null && best.installed
        val j = State.active(JobKind.APK, p.id)
        val size = if (a != null && a.size > 0) " · " + formatBytes(a.size) else ""
        fun launcher(pkg: String): () -> Unit = { if (!app.packages.launch(pkg)) app.ui.toast(t(Strings.cannot_open)) }
        val bad = State.incompatible()
        val repos = Catalog.repos(p)
        val via = p.sources.mapNotNull { id -> Catalog.FEEDS.find { it.id == id } }.joinToString(" · ") { t(Strings.via, it.name) }
        val buttons = jso<PageActions> {
            cancel = if (j != null) button(t(Strings.cancel), "cancel-apk", { State.cancel(JobKind.APK, p.id) }, j.stoppable) else noButton
            install = if (j == null && (inst == null || switching)) {
                button(t(if (switching) Strings.install_this else Strings.install) + size, "install", { if (a != null) launch { State.installApk(p, a) } }, a != null)
            } else noButton
            play = if (j == null && inst != null && !switching) button(t(Strings.play), "play", launcher(inst.pkg)) else noButton
            openInstalled = if (switching && j == null) button(t(Strings.play), "open-installed", launcher(inst.pkg)) else noButton
            update = if (inst != null && upd != null && j == null && !switching) {
                button(t(Strings.update, upd.tag) + (if (upd.size > 0) " · " + formatBytes(upd.size) else ""), "update", { launch { State.installApk(p, upd) } })
            } else noButton
        }
        val builds = if (p.apks.size > 1) {
            p.apks.mapIndexed { i, b ->
                val status = listOfNotNull(
                    b.tag.trim().ifEmpty { null },
                    if (b.beta) t(Strings.beta) else null,
                    if (b.dualScreen) t(Strings.dual_screen) else null,
                    if (b.pkg != null && b.pkg in bad) t(Strings.not_for_device) else null,
                    installedOf(b)?.let { t(Strings.installed_version, it.tag ?: it.version ?: "") },
                ).joinToString(" · ")
                option(b.label ?: b.repo, status, a != null && a.repo == b.repo && a.pkg == b.pkg, "build:$i", {
                    picked[p.id] = Pick(b.repo, b.pkg)
                    redraw()
                })
            }
        } else emptyList()
        val title = p.game.trim().ifEmpty { p.name }
        return jso {
            id = p.id
            name = p.name
            cover = p.cover ?: ""
            kind = t(Strings.kind, title, originLabel(p.origin))
            chips = jso<Chips> {
                version = if (inst != null) t(Strings.app_version, inst.tag ?: inst.version ?: "") else ""
                this.ownership = ownership
                owned = ownershipOk
                vulkan = if (p.vulkan) t(Strings.needs_vulkan) else ""
                dual = if (a != null && a.dualScreen) t(Strings.dual_screen) else ""
            }
            actions = buttons
            readiness = jso<Readiness> {
                this.passing = passing
                total = steps.size
                this.line = line
                this.ready = ready
                this.title = if (ready && zipToImport) t(Strings.zip_ready) else ""
            }
            this.steps = steps.toTypedArray()
            files = fs.map { it.group }.toTypedArray()
            this.builds = builds.toTypedArray()
            about = jso<About> {
                this.title = title
                description = p.description
                this.repos = repos.joinToString(", ")
                this.via = via
                project = button(t(Strings.project), "project", { app.ui.browse(p.homepage) })
                uninstall = if (inst != null) button(t(Strings.uninstall), "uninstall", { app.packages.uninstall(inst.pkg) }, j == null) else noButton
            }
        }
    }

    /** The Library's way in: a single port's button says what it needs next. */
    fun gameActions(store: String, id: String, title: String, steamAppId: Int?): Array<GameAction> {
        val ports = State.portsFor(store, id, title, steamAppId)
        if (ports.isEmpty()) return emptyArray()
        if (ports.size > 1) {
            return arrayOf(gameAction(t(Strings.library_button_many, ports.size), Screens.main, "only" to ports.map { it.id }, "title" to title))
        }
        val r = rows().find { it.port.id == ports[0].id }
        val s = if (r != null) status(r) else null
        val label = if (s != null) t(Strings.library_button_state, t(s.text)) else t(Strings.library_button)
        return arrayOf(gameAction(label, Screens.port, "id" to ports[0].id))
    }
}
