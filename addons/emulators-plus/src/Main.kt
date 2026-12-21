// Emulators+: more ROM folders, every game in the Library with its cover, Android emulators beside DroidDeck's own,
// AppImage emulators, and updates for the emulators it installs.
import com.droiddeck.addon.ActionEvent
import com.droiddeck.addon.app
import com.droiddeck.addon.await
import kotlin.js.Date

private var emuShown: String? = null
private var romShown: String? = null
private var pending: Int? = null
private var lastScan = 0.0
private const val RESCAN_MS = 5 * 60_000.0

/** Redraws at most every 150 ms: downloads and installs report many times a second. */
private fun draw() {
    if (pending != null) return
    pending = app.tasks.after(150) {
        pending = null
        render()
    }
}

private fun render() {
    app.state.update(
        "emu" to View.emulator(emuShown),
        "versions" to View.versions(),
        "rom" to View.rom(romShown),
        "prompt" to View.prompt(),
        "settings" to View.settings(),
    )
    View.publish()
}

private suspend fun rescan() {
    lastScan = Date.now()
    State.scan()
}

private fun syncFolders() {
    try {
        Folders.sync()
    } catch (e: Throwable) {
        app.log.warn("folders: ${message(e)}")
    }
}

@JsExport
fun onLoad() {
    State.onChange(::draw)
    app.state.update("platform" to "", "romTab" to "info", "interval" to Updates.interval())
    State.loadCache()
    State.buildEmus()
    syncFolders()
    render()
    View.publish(force = true)
    app.events.on("app.foreground") { on ->
        if (on != true) return@on
        launch {
            State.refreshInstalled()
            if (Date.now() - lastScan > RESCAN_MS) rescan()
            if (Updates.due()) Installs.check()
        }
    }
    app.events.on("downloads.changed") { s ->
        val state = if (s != null) s.state as? String else null
        if (state == "installed" || state == "failed" || state == "cancelled") launch { State.refreshInstalled() }
        draw()
    }
    for (name in listOf("desktop.progress", "emulators.progress")) {
        app.events.on(name) { p ->
            val id = p?.id as? String ?: return@on
            State.progress[id] = (p.percent as? Number)?.toInt() ?: -1
            draw()
        }
    }
    launch {
        State.refreshInstalled()
        rescan()
        if (Covers.fetchIcons(Catalog.android())) State.entriesChanged()
        if (Updates.due()) Installs.check()
    }
}

external interface Picked : ActionEvent {
    val id: String
}

// The emulator's page.

@JsExport
fun openEmulator(e: Picked) {
    emuShown = e.id
    State.shownPlatform = null
    app.state.set("platform", "")
    render()
}

@JsExport
fun platformChanged(e: ActionEvent) {
    State.shownPlatform = (e.value as? String)?.ifEmpty { null }
    render()
}

@JsExport
fun openGame(e: Picked) {
    app.ui.open(Screens.rom, "id" to e.id)
}

/** A button of the emulator's page, by its action ID. */
@JsExport
fun act(e: Picked) {
    val emu = State.emu(emuShown) ?: return
    when (e.id) {
        "open" -> Play.open(emu)
        "way.linux" -> Play.open(emu, Ways.LINUX)
        "way.android" -> Play.open(emu, Ways.ANDROID)
        "linux.install", "linux.update" -> launch { Installs.linux(emu, null) }
        "linux.versions" -> showVersions(emu, android = false)
        "linux.resume" -> Installs.resumeUpdates(emu, android = false)
        "linux.remove" -> launch { Installs.removeLinux(emu) }
        "android.play" -> Installs.googlePlay(emu)
        "android.direct" -> launch { Installs.android(emu, null, pin = false) }
        "android.update" -> launch { Installs.android(emu, Installs.androidUpdate(emu), pin = false) }
        "android.versions" -> showVersions(emu, android = true)
        "android.resume" -> Installs.resumeUpdates(emu, android = true)
        "android.project" -> emu.android?.manual?.let { app.ui.browse(it) }
        "android.uninstall" -> Installs.uninstall(emu)
        "android.cancel" -> Installs.cancelAndroid(emu)
    }
    State.entriesChanged()
}

private fun showVersions(emu: Emu, android: Boolean) {
    val v = Versions(emu.id, android)
    State.versions = v
    draw()
    launch {
        v.list = try { Installs.versions(emu, android) } catch (x: Throwable) { emptyList() }
        v.loading = false
        draw()
    }
}

external interface VersionPicked : ActionEvent {
    val i: Int
}

@JsExport
fun pickVersion(e: VersionPicked) {
    val v = State.versions ?: return
    val release = v.list.getOrNull(e.i) ?: return
    val emu = State.emu(v.emu) ?: return
    State.versions = null
    draw()
    launch { if (v.android) Installs.android(emu, release, pin = true) else Installs.linux(emu, release) }
}

@JsExport
fun closeVersions() {
    State.versions = null
    draw()
}

// A game's page.

@JsExport
fun openRom(e: Picked) {
    romShown = e.id
    app.state.set("romTab", "info")
    val rom = State.rom(e.id)
    if (rom != null && rom.directory && rom.path !in State.folderSizes) launch {
        State.folderSizes[rom.path] = try { app.folders.size(rom.path).await() } catch (x: Throwable) { 0.0 }
        draw()
    }
    render()
}

/** A button of a game's page: `play`, `goto`, `emu:<id>` or `way:<linux|android>`. */
@JsExport
fun romAct(e: Picked) {
    val rom = State.rom(romShown) ?: return
    when {
        e.id == "play" -> launch { Play.start(rom.id) }
        e.id == "goto" -> State.preferred(rom)?.let { app.ui.open(Screens.emulator, "id" to it.id) }
        e.id.startsWith("emu:") -> State.setPlatformChoice(rom.platform, e.id.removePrefix("emu:"))
        e.id.startsWith("way:") -> State.preferred(rom)?.let { State.setWayChoice(it.id, e.id.removePrefix("way:")) }
    }
    draw()
}

external interface Answered : ActionEvent {
    val choice: String
}

@JsExport
fun answer(e: Answered) {
    launch { Play.answer(e.choice) }
}

// The settings page.

@JsExport
fun openSettings() {
    launch {
        State.folders = Folders.list()
        draw()
    }
    render()
}

external interface FolderPicked : ActionEvent {
    val id: String
    val path: String
}

@JsExport
fun folderAct(e: FolderPicked) {
    when (e.id) {
        "up" -> Folders.move(e.path, -1)
        "down" -> Folders.move(e.path, 1)
        "remove" -> Folders.remove(e.path)
    }
    syncFolders()
    launch { rescan() }
}

@JsExport
fun addFolder() {
    launch {
        val path = app.folders.pick(t(Strings.emu_roms_add)).await() ?: return@launch
        if (Folders.add(path)) {
            syncFolders()
            rescan()
        }
    }
}

@JsExport
fun intervalChanged(e: ActionEvent) {
    Updates.setInterval(e.value as? String ?: Updates.DAILY)
    draw()
}

@JsExport
fun checkNow() {
    launch {
        State.checkResult = Installs.check()
        draw()
    }
}

@JsExport
fun pickPlatform(e: Picked) {
    State.picking = e.id
    draw()
}

@JsExport
fun pickEmulator(e: Picked) {
    val platform = State.picking ?: return
    State.picking = null
    State.setPlatformChoice(platform, e.id.ifEmpty { null })
}

@JsExport
fun closePick() {
    State.picking = null
    draw()
}
