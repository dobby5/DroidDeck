// What the add-on knows: the emulators (DroidDeck's own, the AppImages it installs, the Android apps), the ROMs in the
// ROM folders, and what the player chose for each platform. Pages and entries are drawn from this through View.
import com.droiddeck.addon.DesktopPackage
import com.droiddeck.addon.Emulator
import com.droiddeck.addon.PackageInfo
import com.droiddeck.addon.Slices
import com.droiddeck.addon.app
import com.droiddeck.addon.await
import com.droiddeck.addon.keys
import com.droiddeck.addon.obj
import com.droiddeck.addon.toJs
import kotlin.js.JSON

class Rom(
    val id: String,
    /** The file or PS3 game folder; empty for a game an app ships itself. */
    val path: String,
    val folder: String,
    val name: String,
    val platform: String,
    val directory: Boolean,
    val size: Double,
    val modified: Double,
    val titleId: String? = null,
    val addons: List<SwitchAddon> = emptyList(),
    /** The emulator a game it ships itself belongs to. */
    val owner: String? = null,
    val artUrl: String? = null,
)

/** One emulator, however it runs: DroidDeck's own in the Linux session, an AppImage the add-on installs, an Android app. */
class Emu(
    val id: String,
    val name: String,
    val core: Emulator?,
    val linux: LinuxApp?,
    val android: AndroidApp?,
    val installed: Installed?,
    /** The version of the add-on's AppImage that is installed. */
    val linuxVersion: String?,
) {
    /** The platforms it plays in the Linux session. */
    val linuxPlatforms: Set<String> = core?.folders?.mapNotNull { Platforms.forFolder(it)?.id }?.toSet() ?: linux?.platforms.orEmpty()

    val platforms: Set<String> get() = linuxPlatforms + android?.platforms.orEmpty()

    val hasLinux: Boolean get() = core != null || linux != null
    val inLinux: Boolean get() = core?.installed == true || linuxVersion != null
    val anyInstalled: Boolean get() = inLinux || installed != null

    fun linuxRuns(rom: Rom): Boolean = hasLinux && rom.owner == null && rom.path.isNotEmpty() && rom.platform in linuxPlatforms

    fun androidRuns(rom: Rom): Boolean {
        val app = android ?: return false
        if (rom.owner != null) return rom.owner == id
        if (app.bundled != null) return false
        return app.accepts(rom.platform, if (rom.directory) "" else extension(rom.path)) || (rom.directory && app.supports(rom.platform))
    }

    fun runs(rom: Rom): Boolean = linuxRuns(rom) || androidRuns(rom)
}

object Ways {
    const val LINUX = "linux"
    const val ANDROID = "android"

    /** Where a game starts: the saved choice when it still works, else the Android app when installed, else DroidDeck. */
    fun resolve(saved: String?, linux: Boolean, android: Boolean): String? = when {
        saved == ANDROID && android -> ANDROID
        saved == LINUX && linux -> LINUX
        android -> ANDROID
        linux -> LINUX
        else -> null
    }
}

/** An update to ask about before [rom] starts in [emu]'s Android app. */
class Prompt(val emu: String, val release: Release, val rom: String)

/** The versions offered for [emu]'s Android app when [android], else for its AppImage. */
class Versions(val emu: String, val android: Boolean, var loading: Boolean = true, var list: List<Release> = emptyList())

object State {
    private const val ROMS = "roms.json"
    private const val TITLES = "titles.json"
    private val SWITCH = setOf("switch", "switch2")
    private val HEX_NAME = Regex("^[0-9a-fA-F]{16}$")

    var roms: List<Rom> = emptyList()
    var emus: List<Emu> = emptyList()
    var folders: List<RomFolder> = emptyList()
    var info: Map<String, PackageInfo> = emptyMap()
    var linuxInstalled: Map<String, DesktopPackage> = emptyMap()
    var scanning = false
    var checking = false
    var prompt: Prompt? = null
    var versions: Versions? = null
    /** The platform whose emulator choice is open on the settings page. */
    var picking: String? = null
    /** How many emulators had an update at the last check the player started. */
    var checkResult: Int? = null
    var playStore = false
    /** The platform the emulator page's games are filtered by. */
    var shownPlatform: String? = null
    /** The sizes of game folders, worked out when their page opens. */
    val folderSizes = HashMap<String, Double>()
    /** Install progress of the add-on's AppImages, by ID. */
    val progress = HashMap<String, Int>()
    /** Counts changes to what the Library entries and Desktop cards show. */
    var generation = 0

    private var changed: () -> Unit = {}

    fun onChange(fn: () -> Unit) { changed = fn }

    fun changed() = changed.invoke()

    /** What the Library entries or Desktop cards show changed. */
    fun entriesChanged() {
        generation++
        changed()
    }

    fun emu(id: String?): Emu? = emus.firstOrNull { it.id == id }

    fun rom(id: String?): Rom? = roms.firstOrNull { it.id == id }

    // Choices.

    fun platformChoice(platform: String): String? = app.storage.get("platform.$platform")

    fun setPlatformChoice(platform: String, emu: String?) {
        if (emu == null) app.storage.remove("platform.$platform") else app.storage.set("platform.$platform", emu)
        entriesChanged()
    }

    fun wayChoice(emu: String): String? = app.storage.get("launch.$emu")

    fun setWayChoice(emu: String, way: String) {
        app.storage.set("launch.$emu", way)
        entriesChanged()
    }

    fun able(rom: Rom): List<Emu> = emus.filter { it.runs(rom) }

    fun preferred(rom: Rom): Emu? {
        val able = able(rom)
        rom.owner?.let { owner -> return able.firstOrNull { it.id == owner } }
        val chosen = platformChoice(rom.platform)
        return able.firstOrNull { it.id == chosen }
            ?: able.firstOrNull { it.anyInstalled && it.android?.frontend != true }
            ?: able.firstOrNull { it.android?.frontend != true } ?: able.firstOrNull()
    }

    fun way(emu: Emu, rom: Rom?): String? = Ways.resolve(
        wayChoice(emu.id),
        emu.inLinux && (rom == null || emu.linuxRuns(rom)),
        emu.installed != null && (rom == null || emu.androidRuns(rom)),
    )

    // What is installed.

    /** Reads which emulators are installed: DroidDeck's, the add-on's AppImages and the Android apps. */
    suspend fun refreshInstalled() {
        val packages = Catalog.android().flatMap { it.packages } + Updates.PLAY_STORE
        info = try { app.packages.info(packages.distinct()).await().associateBy { it.name } } catch (e: Throwable) { emptyMap() }
        val installers = info.values.mapNotNull { it.installer }.filter { it != "launcher" && it !in info }.distinct()
        if (installers.isNotEmpty()) info = info + try { app.packages.info(installers).await().associateBy { it.name } } catch (e: Throwable) { emptyMap() }
        playStore = Updates.PLAY_STORE in info
        linuxInstalled = try { app.desktop.installed().associateBy { it.id } } catch (e: Throwable) { emptyMap() }
        buildEmus()
    }

    fun buildEmus() {
        val core = try { app.emulators.list().toList() } catch (e: Throwable) { emptyList() }
        val linux = Catalog.linux().filter { l -> core.none { it.id == l.id } }
        val android = Catalog.android()
        val ids = (core.map { it.id } + linux.map { it.id } + android.map { it.id }).distinct()
        emus = ids.map { id ->
            val c = core.firstOrNull { it.id == id }
            val l = linux.firstOrNull { it.id == id }
            val a = android.firstOrNull { it.id == id }
            Emu(id, c?.name ?: l?.name ?: a!!.name, c, l, a, a?.let { Updates.installed(it, info) }, l?.let { linuxInstalled[it.id]?.version })
        }
        entriesChanged()
    }

    // ROMs.

    fun loadCache() {
        if (!app.files.exists(ROMS)) return
        roms = try {
            JSON.parse<Array<dynamic>>(app.files.read(ROMS)).map { o ->
                Rom(
                    o.id as String, o.path as String, o.folder as String, o.name as String, o.platform as String, o.directory == true,
                    o.size as Double, o.modified as Double, o.titleId as String?,
                    o.addons.unsafeCast<Array<dynamic>?>().orEmpty().map { a ->
                        SwitchAddon(a.path as String, a.titleId as String, TitleKind.valueOf(a.kind as String), a.version as Double?, a.name as String)
                    },
                    o.owner as String?, o.artUrl as String?,
                )
            }
        } catch (e: Throwable) {
            emptyList()
        }
    }

    private fun saveCache() {
        app.files.write(ROMS, JSON.stringify(toJs(roms.map { r ->
            obj(
                "id" to r.id, "path" to r.path, "folder" to r.folder, "name" to r.name, "platform" to r.platform, "directory" to r.directory,
                "size" to r.size, "modified" to r.modified, "titleId" to r.titleId, "owner" to r.owner, "artUrl" to r.artUrl,
                "addons" to r.addons.map { a -> obj("path" to a.path, "titleId" to a.titleId, "kind" to a.kind.name, "version" to a.version, "name" to a.name) },
            )
        })))
    }

    fun romId(path: String): String = "r" + hash(path, 0x811c9dc5.toInt()) + hash(path, 0x01000193)

    private fun hash(text: String, seed: Int): String {
        var h = seed
        for (c in text) {
            h = h xor c.code
            h *= 16777619
        }
        return (h.toLong() and 0xffffffffL).toString(16).padStart(8, '0')
    }

    private var titleCache: dynamic = null

    private fun titles(): dynamic {
        if (titleCache == null) titleCache = try { if (app.files.exists(TITLES)) JSON.parse(app.files.read(TITLES)) else js("({})") } catch (e: Throwable) { js("({})") }
        return titleCache
    }

    /** The title ID of a Switch file, kept by path, size and time, since an NSP is read to find it. */
    private suspend fun titleIdOf(path: String, size: Double, modified: Double): String? {
        val key = "$path|$size|$modified"
        val known = titles()[key]
        if (known != null) return (known as String).ifEmpty { null }
        val id = Switch.titleId(path, size)
        titles()[key] = id ?: ""
        return id
    }

    /** Finds the games in every ROM folder and the games the installed apps ship, then looks for missing covers. */
    suspend fun scan() {
        if (scanning) return
        scanning = true
        changed()
        try {
            folders = Folders.list()
            val slices = Slices()
            val found = ArrayList<Rom>()
            for (folder in folders.filter { it.reachable }) {
                val list = try { Scan.scan(folder.path) } catch (e: Throwable) { app.log.warn("${folder.path}: ${message(e)}"); emptyList() }
                for (f in list) {
                    found += rom(folder.path, f)
                    slices.next()
                }
            }
            val (switch, rest) = found.partition { it.platform in SWITCH }
            val split = Switch.split(switch, { it.path }, { it.titleId }, { it.name })
            val games = rest + split.games.map { g ->
                val extra = split.addons[g] ?: return@map g
                Rom(g.id, g.path, g.folder, g.name, g.platform, g.directory, g.size, g.modified, g.titleId, g.addons + extra)
            }
            roms = (games + ports()).sortedWith(compareBy<Rom>({ order(it.platform) }, { it.name.lowercase() }))
            pruneTitles()
            saveCache()
        } finally {
            scanning = false
            entriesChanged()
        }
        if (Covers.fetchMissing(roms)) entriesChanged()
    }

    private val platformOrder = Platforms.all.withIndex().associate { (i, p) -> p.id to i }

    fun order(platform: String): Int = platformOrder[platform] ?: Int.MAX_VALUE

    private suspend fun rom(folder: String, f: Found): Rom {
        val path = joinPath(folder, f.rel)
        val stem = if (f.directory) fileName(path) else withoutExtension(path).removeSuffix(".dec")
        val title = Scan.displayTitle(stem)
        if (f.platform.id !in SWITCH || f.directory) {
            return Rom(romId(path), path, folder, title, f.platform.id, f.directory, f.size, f.modified)
        }
        val nup = if (extension(path) == "nup") Nup.packages(path, f.size) else emptyList()
        val packed = Nup.base(nup)
        val titleId = packed?.titleId ?: titleIdOf(path, f.size, f.modified) ?: Switch.idForName(stem)
        val listed = titleId?.let { Switch.title(it)?.name } ?: packed?.name
        val base = titleId?.let(Switch::kind) == TitleKind.BASE
        val name = listed?.takeIf { base || title.isBlank() || HEX_NAME.matches(title) } ?: title
        val included = nup.filter { it !== packed && it.kind != TitleKind.BASE }.map { SwitchAddon(path, it.titleId, it.kind, it.version, it.name.orEmpty()) }
        return Rom(romId(path), path, folder, name, Switch.platformOf(titleId, f.platform.id), false, f.size, f.modified, titleId, included)
    }

    /** The Switch ports apps such as DroidPlay ship as native libraries, one game each. */
    private suspend fun ports(): List<Rom> {
        val out = ArrayList<Rom>()
        for (e in emus) {
            val a = e.android ?: continue
            val prefix = a.bundled ?: continue
            val pkg = e.installed?.pkg ?: continue
            val ids = try { Switch.portIds(app.packages.libraries(pkg).await().toList(), prefix) } catch (x: Throwable) { emptyList() }
            for (id in ids) {
                val title = Switch.title(id)
                out += Rom("port-${a.id}-$id", "", "", title?.name ?: id, Switch.platformOf(id, "switch"), false, 0.0, 0.0, id, owner = a.id, artUrl = title?.iconUrl)
            }
        }
        return out
    }

    private fun pruneTitles() {
        val paths = roms.flatMap { r -> listOf(r.path) + r.addons.map { it.path } }.toSet()
        val cache = titles()
        val kept = js("({})")
        for (k in keys(cache)) if (k.substringBefore('|') in paths) kept[k] = cache[k]
        titleCache = kept
        app.files.write(TITLES, JSON.stringify(kept))
    }
}
