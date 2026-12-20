import com.droiddeck.addon.ProcessPaths
import com.droiddeck.addon.app
import com.droiddeck.addon.await
import com.droiddeck.addon.obj
import com.droiddeck.addon.randomToken
import kotlin.js.Date

/** Where Syncthing keeps what: its config and keys in the add-on's files, its database outside the files quota. */
class Paths(p: ProcessPaths) {
    val config = "${p.files}/syncthing"
    val data = "${p.home}/syncthing"
    val socket = "${p.home}/gui.sock"
    val cache = p.cache

    /** Syncthing's home, where new folders go. */
    val folderRoot = "${p.external}/Sync"
    val storage = p.storage.toList()
    val addons = p.addons
}

class Failure(message: String) : Exception(message)

private class PolicyFailure(cause: Throwable) : Exception(message(cause))

/**
 * The Syncthing program: it runs while it is on and the launcher is in front, or always with the background service,
 * pauses its devices for the user, without Wi-Fi or during games, and stops at once when a folder outside the
 * launcher's storage cannot be paused.
 */
object Sync {
    enum class Phase { OFF, STARTING, RUNNING, STOPPING, FAILED }

    const val PROGRAM = "syncthing"
    const val CONFIG = "syncthing/config.xml"
    const val LOG = "logs/syncthing.log"

    /** The failure when the package was built without the program. */
    const val MISSING = "missing"
    private const val GRACE_MS = 60_000
    private const val ATTEMPTS = 3
    private const val LOG_LIMIT = 4 shl 20
    private const val SYNC_PORT = 22100
    private const val DISCOVERY_PORT = 21127
    private const val SPAN = 50

    /** The ports another Syncthing app on the device uses by default. */
    private val RESERVED = listOf(8384, 8385, 22000, 22001, 21027, 21028)
    private const val FOLDER_ID_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789"

    var phase = Phase.OFF
        private set
    var snapshot: Snapshot? = null
        private set
    var failure: String? = null
        private set
    var ports: Ports? = null
        private set
    var apiKeyTail: String? = null
        private set

    /** "wifi" or "game" while that pauses the devices. */
    var autoPause: String? = null
        private set
    var devicesPaused = false
        private set
    val userPaused get() = Prefs.paused()
    val pauseRequested get() = userPaused || autoPause != null
    val needsAttention get() = phase == Phase.FAILED || snapshot?.needsAttention == true

    /** Whether the package lacks the program for this device. */
    var missing = false
        private set

    var onChange: () -> Unit = {}

    lateinit var paths: Paths
        private set
    private val serial = Serial()
    private var generation = 0
    private var handle: String? = null
    private var control: Api? = null
    private var api: Api? = null
    private val exits = HashMap<String, Pair<Int, String>>()
    private var foreground = true
    private var leave: Int? = null
    private var wifi = true
    private var session = false
    private var pauseFailures = 0
    private var applying = false
    private var applyAgain = false

    fun attach() {
        paths = Paths(app.process.paths())
        missing = !app.process.has(PROGRAM)
        foreground = app.launcher.foreground()
        session = app.launcher.session()
        wifi = app.launcher.wifi()
        app.events.on("app.foreground") { on -> foreground(on == true) }
        app.events.on("app.session") { on ->
            session = on == true
            repause()
        }
        app.events.on("launcher.network") { e -> networkChanged(flag(e, "wifi")) }
        app.events.on("process.exit") { e -> exited(text(e, "handle"), num(e, "code").toInt(), text(e, "last")) }
        app.events.on("settings.changed") { settingsChanged() }
        app.events.on("service.action") { e ->
            when (text(e, "id")) {
                "pause" -> setPaused(!userPaused)
                "off" -> setEnabled(false)
            }
        }
        evaluate()
    }

    /** Asks Syncthing to end before the add-on stops, which ends it in any case. */
    suspend fun detach() {
        generation++
        leave?.let { app.tasks.cancel(it) }
        val h = handle ?: return
        try {
            control?.shutdown()
        } catch (e: Throwable) {
            app.log.debug("shutdown request failed: ${message(e)}")
        }
        app.process.wait(h, 6_000).await()
    }

    /** The launcher came to the front or left it; leaving counts after a grace period. */
    private fun foreground(on: Boolean) {
        if (on) {
            leave?.let { app.tasks.cancel(it) }
            leave = null
            foreground = true
            evaluate()
        } else if (leave == null) {
            leave = app.tasks.after(GRACE_MS) {
                leave = null
                foreground = false
                evaluate()
            }
        }
    }

    private fun networkChanged(on: Boolean) {
        if (on == wifi) return
        wifi = on
        repause()
    }

    private fun repause() = launch { api?.let { applyPause(it) } }

    fun evaluate() {
        val enabled = Prefs.enabled()
        val background = Prefs.background()
        if (enabled && background) Service.show() else Service.hide()
        if (enabled && (background || foreground)) start() else stop()
    }

    fun setEnabled(on: Boolean, forget: Boolean = false) {
        if (on && !app.launcher.runtime()) return
        Prefs.setEnabled(on)
        if (on && phase == Phase.FAILED) phase = Phase.OFF
        evaluate()
        if (!on && forget) serial.run { if (handle == null) forget() }
        changed()
    }

    fun setPaused(paused: Boolean) {
        Prefs.setPaused(paused)
        changed()
        repause()
    }

    fun settingsChanged() {
        evaluate()
        repause()
        changed()
    }

    fun restart() {
        stop()
        evaluate()
    }

    /** A new device ID: the config, keys and database go, and Syncthing starts fresh if it is on. */
    fun reset() {
        stop()
        serial.run {
            if (handle != null) return@run
            forget()
            evaluate()
        }
    }

    private suspend fun forget() {
        app.files.delete("syncthing")
        app.process.remove(paths.data).await()
        Prefs.clearIdentity()
        Prefs.setPauseApplied(false)
    }

    fun regenerateApiKey() = launch {
        val current = api ?: return@launch
        val key = randomToken()
        try {
            current.setApiKey(key)
            api = Api(current.socket, key)
            control = api
            apiKeyTail = key.takeLast(4)
            changed()
        } catch (e: Throwable) {
            app.log.warn("API key change failed: ${message(e)}")
        }
    }

    suspend fun addFolder(path: String, label: String, devices: List<String>, id: String = newFolderId()): Boolean = try {
        val client = api ?: throw Failure("Syncthing is not running")
        if (!guard().allows(path)) throw Failure("$path is outside the launcher's storage")
        val folder = client.defaultFolder()
        folder.id = id
        folder.label = label
        folder.path = path
        folder.devices = devices.map { obj("deviceID" to it) }.toTypedArray()
        client.addFolder(folder)
        true
    } catch (e: Throwable) {
        app.log.warn("add folder failed: ${message(e)}")
        false
    }

    private fun newFolderId() = randomToken(5, FOLDER_ID_CHARS) + "-" + randomToken(5, FOLDER_ID_CHARS)

    fun removeFolder(id: String) = launch {
        try {
            api?.removeFolder(id)
        } catch (e: Throwable) {
            app.log.warn("remove $id failed: ${message(e)}")
        }
    }

    /** The web UI's password as a Basic credential, which only the launcher's web view sends. */
    fun credential(): String = "Basic " + base64("${Config.GUI_USER}:${Prefs.guiPassword()}")

    fun guard() = Guard(paths.folderRoot, paths.storage, listOf(paths.addons)) { p ->
        try {
            app.process.canonical(p)
        } catch (e: Throwable) {
            null
        }
    }

    private fun start() {
        if (phase == Phase.STARTING || phase == Phase.RUNNING) return
        if (phase == Phase.FAILED && failure == MISSING) return
        val gen = ++generation
        phase = Phase.STARTING
        failure = null
        changed()
        serial.run { boot(gen) }
    }

    private fun stop() {
        if (phase == Phase.OFF) return
        val gen = ++generation
        phase = if (handle != null || phase == Phase.STARTING) Phase.STOPPING else Phase.OFF
        changed()
        serial.run {
            shutdown()
            if (gen != generation) return@run
            if (handle == null) {
                phase = Phase.OFF
                snapshot = null
                ports = null
            } else {
                phase = Phase.FAILED
                failure = t(Strings.failure_still_running)
            }
            changed()
        }
    }

    private suspend fun boot(gen: Int) {
        if (gen != generation) return
        try {
            if (missing) throw Failure(MISSING)
            if (handle != null) throw Failure(t(Strings.failure_still_running))
            if (!app.files.exists(CONFIG)) generate()
            val picked = pickPorts()
            val guard = guard()
            val paused = Prefs.paused() || autoPauseReason() != null
            val xml = Config.apply(app.files.read(CONFIG), picked, paths.socket, paths.folderRoot, paused, guard::allows)
            app.files.write(CONFIG, xml)
            if (paused) Prefs.setPauseApplied(true)
            val key = Config.apiKey(xml) ?: throw Failure(t(Strings.failure_no_key))
            if (gen != generation) return
            exits.clear()
            val started = app.process.start(
                PROGRAM, listOf("serve", "--no-browser", "--no-restart") + locations(), env(), log = LOG, logLimit = LOG_LIMIT, rotate = true,
            ).await()
            handle = started
            pauseFailures = 0
            val client = Api(paths.socket, key)
            control = client
            val deadline = Date.now() + 60_000
            while (!client.ping()) {
                if (gen != generation) return
                exits.remove(started)?.let { (code, _) ->
                    handle = null
                    throw Failure(t(Strings.failure_exited_start, code.toString()))
                }
                if (Date.now() > deadline) throw Failure(t(Strings.failure_no_answer))
                sleep(250)
            }
            if (gen != generation) return
            api = client
            ports = picked
            apiKeyTail = key.takeLast(4)
            devicesPaused = paused
            phase = Phase.RUNNING
            changed()
            launch { poll(gen, guard) }
            launch { enforce(gen, guard) }
        } catch (e: Throwable) {
            app.log.warn("start failed: ${message(e)}")
            shutdown()
            if (gen == generation) {
                phase = Phase.FAILED
                failure = (e as? Failure)?.message ?: message(e)
                changed()
            }
        }
    }

    private suspend fun generate() {
        val r = app.process.run(
            PROGRAM, listOf("generate", "--gui-user", Config.GUI_USER, "--gui-password", "-") + locations(), env(),
            stdin = Prefs.guiPassword() + "\n", timeout = 60_000,
        ).await()
        if (r.code != 0 || !app.files.exists(CONFIG)) {
            throw Failure(t(Strings.failure_generate, r.output.lines().lastOrNull { it.isNotBlank() }.orEmpty()))
        }
    }

    private fun locations() = listOf("--config", paths.config, "--data", paths.data)

    private fun env() = mapOf(
        "HOME" to paths.folderRoot,
        "STNOUPGRADE" to "1",
        "STNODEFAULTFOLDER" to "1",
        "STMONITORED" to "1",
        "SQLITE_TMPDIR" to paths.cache,
        "STVERSIONEXTRA" to "DroidDeck",
    )

    private suspend fun pickPorts(): Ports {
        val sync = app.process.freePort(SYNC_PORT, SPAN, tcp = true, udp = true, skip = RESERVED).await()
            ?: throw Failure(t(Strings.failure_ports, SYNC_PORT.toString(), (SYNC_PORT + SPAN - 1).toString()))
        val discovery = app.process.freePort(DISCOVERY_PORT, SPAN, tcp = false, udp = true, skip = RESERVED).await()
            ?: throw Failure(t(Strings.failure_ports, DISCOVERY_PORT.toString(), (DISCOVERY_PORT + SPAN - 1).toString()))
        return Ports(sync, discovery)
    }

    private fun exited(h: String, code: Int, last: String) {
        exits[h] = code to last
        if (h != handle) return
        handle = null
        control = null
        if (phase == Phase.RUNNING) {
            api = null
            phase = Phase.FAILED
            failure = t(Strings.failure_exited, code.toString(), last)
            snapshot = null
            changed()
        }
    }

    private suspend fun shutdown() {
        val h = handle ?: return
        control?.let { c ->
            try {
                c.shutdown()
            } catch (e: Throwable) {
                app.log.debug("shutdown request failed: ${message(e)}")
            }
        }
        api = null
        control = null
        if (app.process.wait(h, 10_000).await() == null && app.process.stop(h, 3_000).await() == null && h in app.process.running()) {
            app.log.warn("Syncthing did not exit")
            return
        }
        handle = null
        exits.remove(h)
    }

    private suspend fun poll(gen: Int, guard: Guard) {
        var previous: Triple<Double, Double, Double>? = null
        var myId: String? = null
        while (gen == generation) {
            val client = api ?: return
            applyPause(client)
            try {
                val id = myId ?: client.myId().also { myId = it }
                val connections = client.connections()
                val total = at(connections, "total")
                val now = Date.now()
                val received = num(total, "inBytesTotal")
                val sent = num(total, "outBytesTotal")
                val last = previous
                val rates = if (last == null) 0.0 to 0.0 else {
                    val seconds = ((now - last.first) / 1000).coerceAtLeast(0.5)
                    (received - last.second).coerceAtLeast(0.0) / seconds to (sent - last.third).coerceAtLeast(0.0) / seconds
                }
                previous = Triple(now, received, sent)
                val snap = collect(client, guard, id, connections, rates)
                if (gen == generation) {
                    snapshot = snap
                    changed()
                }
            } catch (e: PolicyFailure) {
                failClosed(gen, t(Strings.failure_policy))
                return
            } catch (e: Throwable) {
                app.log.debug("status poll failed: ${message(e)}")
            }
            sleep(if (app.ui.showing() && app.launcher.foreground()) 2_000 else 10_000)
        }
    }

    private suspend fun collect(client: Api, guard: Guard, myId: String, connections: dynamic, rates: Pair<Double, Double>): Snapshot {
        val names = Parse.deviceNames(client.devices(), myId)
        val folders = ArrayList<Folder>()
        for (f in client.folders()) {
            val id = text(f, "id")
            val blocked = !guard.allows(text(f, "path"))
            if (blocked && !flag(f, "paused")) pauseFolder(client, id)
            val status: dynamic = if (blocked || flag(f, "paused")) null else try {
                client.folderStatus(id)
            } catch (e: Throwable) {
                Parse.unreadableStatus()
            }
            folders.add(Parse.folder(f, status, blocked, names))
        }
        val links = at(connections, "connections")
        val stats: dynamic = try {
            client.deviceStats()
        } catch (e: Throwable) {
            null
        }
        val devices = names.map { (id, name) ->
            val c = at(links, id)
            Device(id, name, flag(c, "connected"), str(c, "address")?.ifEmpty { null }, Parse.time(str(at(stats, id), "lastSeen")))
        }
        val pendingFolders = try {
            Parse.pendingFolders(client.pendingFolders(), names)
        } catch (e: Throwable) {
            emptyList()
        }
        val pendingDevices = try {
            Parse.pendingDevices(client.pendingDevices())
        } catch (e: Throwable) {
            emptyList()
        }
        return Snapshot(myId, folders, devices, pendingFolders, pendingDevices, rates.first, rates.second)
    }

    /** Pauses each folder outside the launcher's storage again whenever Syncthing saves its config. */
    private suspend fun enforce(gen: Int, guard: Guard) {
        var since = 0
        var pending = true
        var failures = 0
        while (gen == generation) {
            val client = api ?: return
            try {
                if (!pending) {
                    val (last, saved) = client.configSaved(since, 60)
                    since = last
                    pending = saved
                }
                if (pending && gen == generation) {
                    applyPause(client)
                    for (f in client.folders()) {
                        if (!flag(f, "paused") && !guard.allows(text(f, "path"))) pauseFolder(client, text(f, "id"))
                    }
                    pending = false
                }
                failures = 0
            } catch (e: PolicyFailure) {
                failClosed(gen, t(Strings.failure_policy))
                return
            } catch (e: Throwable) {
                if (pending && ++failures >= ATTEMPTS) {
                    failClosed(gen, t(Strings.failure_policy))
                    return
                }
                sleep(2_000)
            }
        }
    }

    private suspend fun pauseFolder(client: Api, id: String) {
        try {
            client.pauseFolder(id)
        } catch (e: Throwable) {
            throw PolicyFailure(e)
        }
    }

    private fun failClosed(gen: Int, reason: String) {
        app.log.warn(reason)
        serial.run {
            if (gen != generation) return@run
            shutdown()
            if (gen == generation) {
                phase = Phase.FAILED
                failure = reason
                snapshot = null
                changed()
            }
        }
    }

    private suspend fun applyPause(client: Api) {
        if (applying) {
            applyAgain = true
            return
        }
        applying = true
        try {
            do {
                applyAgain = false
                val auto = autoPauseReason()
                val want = Prefs.paused() || auto != null
                var held = Prefs.pauseApplied() && !(want && hasUnpausedPeer(client))
                if (want != held) {
                    try {
                        if (want) client.pauseAll() else client.resumeAll()
                        Prefs.setPauseApplied(want)
                        held = want
                        pauseFailures = 0
                    } catch (e: Throwable) {
                        app.log.warn("pause change failed: ${message(e)}")
                        if (want) pauseFailures++
                    }
                }
                if (auto != autoPause || held != devicesPaused) {
                    autoPause = auto
                    devicesPaused = held
                    changed()
                }
                if (want && !held && pauseFailures >= ATTEMPTS) failClosed(generation, t(Strings.failure_pause))
            } while (applyAgain)
        } finally {
            applying = false
        }
    }

    private suspend fun hasUnpausedPeer(client: Api): Boolean = try {
        val myId = client.myId()
        client.devices().any { text(it, "deviceID") != myId && !flag(it, "paused") }
    } catch (e: Throwable) {
        true
    }

    private fun autoPauseReason(): String? = when {
        Prefs.wifiOnly() && !wifi -> "wifi"
        Prefs.pauseInGames() && session -> "game"
        else -> null
    }

    private fun changed() = onChange()
}
