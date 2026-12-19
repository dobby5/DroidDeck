package com.droiddeck.addons.runtime

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.droiddeck.addons.events.EventBus
import com.droiddeck.addons.format.Archive
import com.droiddeck.addons.format.Json
import com.droiddeck.addons.format.PackagePaths
import com.droiddeck.addons.format.VerifiedPackage
import com.droiddeck.addons.locale.Locales
import com.droiddeck.addons.locale.Translator
import com.droiddeck.addons.lua.AddonScriptException
import com.droiddeck.addons.lua.Budget
import com.droiddeck.addons.lua.LuaSandbox
import com.droiddeck.addons.lua.LuaValues
import com.droiddeck.addons.state.StateStore
import com.droiddeck.addons.storage.FileSandbox
import com.droiddeck.addons.storage.KeyValueStore
import com.droiddeck.addons.storage.SchemaDatabase
import com.droiddeck.addons.storage.StorageSchema
import com.droiddeck.addons.ui.Action
import com.droiddeck.addons.ui.Prop
import com.droiddeck.addons.ui.Scope
import com.droiddeck.addons.ui.Screen
import com.droiddeck.addons.ui.ScreenParser
import com.droiddeck.addons.ui.Values
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.luaj.vm2.LuaError
import org.luaj.vm2.LuaTable
import org.luaj.vm2.LuaValue
import org.luaj.vm2.Varargs
import org.luaj.vm2.lib.VarArgFunction
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * One running add-on: its Lua state on a thread of its own, its screens, state, settings and storage, and every
 * subscription, timer and callback it holds. [unload] ends all of them, whatever the add-on's own hooks do.
 */
class AddonInstance(
    val pkg: VerifiedPackage,
    override val dataDir: File,
    private val host: AddonHost,
    private val capabilities: List<Capability>,
    private val grants: () -> Set<String>,
    private val bus: EventBus,
    val log: AddonLog = AddonLog(),
) : AddonContext {
    override val manifest = pkg.manifest
    override val id: String = manifest.id
    private val owner = "$id#${SERIAL.incrementAndGet()}"

    val state = StateStore()
    val settings = SettingsStore(File(dataDir, "settings.json"), manifest.settings)
    override val files = FileSandbox(File(dataDir, "files"))
    private val store = KeyValueStore(File(dataDir, "kv.json"))
    private var db: SchemaDatabase? = null

    /** Badge values of the add-on's navigation entries: true, or a count. */
    val badges = mutableStateMapOf<String, Any?>()

    /** A dialog `app.ui.dialog` asked for, until the user answers it. */
    var dialog by mutableStateOf<Dialog?>(null)
        private set

    private val executor = ScheduledThreadPoolExecutor(1) { r -> Thread(null, r, "addon-$id", STACK_BYTES).apply { isDaemon = true } }
        .apply { removeOnCancelPolicy = true }
    private val dispatcher = executor.asCoroutineDispatcher()
    private lateinit var sandbox: LuaSandbox
    @Volatile private var started = false
    @Volatile private var closing = false
    private var failures = 0

    private val subscriptions = HashMap<Int, () -> Unit>()
    private val local = HashMap<String, MutableMap<Int, LuaValue>>()
    private val timers = HashMap<Int, ScheduledFuture<*>>()
    private val cleanups = ArrayDeque<() -> Unit>()
    private var handles = 0

    private val screens = ConcurrentHashMap<String, Result<Screen>>()
    private val entries = object : LinkedHashMap<String, Entry>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > MAX_ENTRIES
    }
    private var entrySerial = 0
    private val checked = ConcurrentHashMap.newKeySet<String>()

    val locales: Locales = Locales.load(pkg.contents.digests.keys, { text(it) }, manifest.defaultLocale)
    @Volatile private var translation: Pair<List<String>, Translator>? = null

    override val active: Boolean get() = started && !closing

    class Entry(val key: String, val screen: String, val params: Map<String, Any?>, val parent: String?)

    class Dialog(val title: String, val text: String, val confirm: String, val dismiss: String?, internal val answer: (Boolean) -> Unit)

    enum class Start { LOAD, INSTALL, UPDATE }

    // Lifecycle

    /** Loads the scripts and runs `onInstall` or `onUpdate(previous)`, then `onLoad`. A failure leaves nothing running. */
    suspend fun load(start: Start = Start.LOAD, previous: String? = null) {
        try {
            onThread {
                started = true
                try {
                    open()
                    when (start) {
                        Start.INSTALL -> hook("onInstall")
                        Start.UPDATE -> hook("onUpdate", previous)
                        Start.LOAD -> {}
                    }
                    hook("onLoad")
                } catch (e: Throwable) {
                    teardown()
                    throw e
                }
            }
        } catch (e: Throwable) {
            shutdown()
            throw e
        }
    }

    /** Runs `onEnable` once the host shows the add-on's entries. */
    fun enabled() = post { lifecycleCallback("onEnable") }

    /** Runs `onDisable` and `onUnload`, then removes every subscription, timer and callback and closes storage. */
    suspend fun unload() {
        if (!started) return shutdown()
        closing = true
        try {
            onThread {
                for (name in listOf("onDisable", "onUnload")) {
                    runCatching { hook(name) }.onFailure { log(AddonLog.Level.ERROR, "$name: ${it.message}") }
                }
                teardown()
            }
        } catch (e: RejectedExecutionException) {
            teardown()
        } finally {
            shutdown()
        }
    }

    /** Loads the scripts of an add-on that is about to be removed and runs its `onUninstall`. */
    suspend fun uninstall() {
        try {
            onThread {
                started = true
                open()
                runCatching { hook("onUninstall") }.onFailure { log(AddonLog.Level.ERROR, "onUninstall: ${it.message}") }
                closing = true
                teardown()
            }
        } finally {
            shutdown()
        }
    }

    private fun open() {
        sandbox = LuaSandbox({ path -> text(path) }, { line -> log(AddonLog.Level.INFO, line) })
        manifest.storage?.let { path ->
            val schema = StorageSchema.parse(text(path) ?: throw AddonScriptException("$path is missing"))
            db = SchemaDatabase(File(dataDir, "data.sqlite"), schema)
        }
        sandbox.globals.set("app", api())
        sandbox.runFile(manifest.entryPoint)
    }

    private fun teardown() {
        closing = true
        synchronized(timers) { timers.values.forEach { it.cancel(false) }; timers.clear() }
        subscriptions.values.forEach { it() }
        subscriptions.clear()
        local.clear()
        bus.removeOwner(owner)
        while (true) {
            val cleanup = synchronized(cleanups) { cleanups.removeLastOrNull() } ?: break
            runCatching(cleanup).onFailure { log(AddonLog.Level.WARN, "cleanup failed: ${it.message}") }
        }
        runCatching { db?.close() }
        db = null
        dialog = null
        badges.clear()
        state.clear()
    }

    private fun shutdown() {
        executor.shutdownNow()
    }

    private suspend fun <T> onThread(block: () -> T): T = withContext(dispatcher) { block() }

    /** Waits until the add-on's thread has run what was queued before this call; for tests. */
    internal fun settle() {
        runCatching { executor.submit {}.get(5, TimeUnit.SECONDS) }
    }

    private fun hook(name: String, vararg args: Any?) {
        val fn = sandbox.function(name) ?: return
        sandbox.call(fn, args.toList(), Budget.LIFECYCLE)
    }

    private fun lifecycleCallback(name: String) {
        val fn = sandbox.function(name) ?: return
        invoke(name, fn, emptyList(), Budget.LIFECYCLE)
    }

    // Calls into Lua

    override fun post(block: () -> Unit) {
        if (!active) return
        try {
            executor.execute { if (active) block() }
        } catch (_: RejectedExecutionException) {
        }
    }

    /** Calls the add-on's global function [function] with [event], from any thread. */
    fun call(function: String, event: Map<String, Any?> = emptyMap()) = post {
        val fn = sandbox.function(function)
        if (fn == null) log(AddonLog.Level.ERROR, "no function '$function'") else invoke(function, fn, listOf(event))
    }

    /** Calls an exported function for another add-on and waits for its result. */
    fun export(name: String, args: List<Any?>, caller: String): Any? {
        if (name !in manifest.exports) throw IllegalArgumentException("$id does not export '$name'")
        if (!active) throw IllegalStateException("$id is not running")
        val future = try {
            executor.submit<Any?> {
                val fn = sandbox.function(name) ?: throw IllegalStateException("$id has no function '$name'")
                Json.normalize(sandbox.call(fn, args, Budget.CALLBACK))
            }
        } catch (e: RejectedExecutionException) {
            throw IllegalStateException("$id is not running")
        }
        return try {
            future.get(PEER_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            future.cancel(true)
            throw IllegalStateException("$id did not answer $caller in time")
        } catch (e: java.util.concurrent.ExecutionException) {
            throw IllegalStateException(e.cause?.message ?: "$id failed")
        }
    }

    private fun invoke(what: String, fn: LuaValue, args: List<Any?>, budget: Budget = Budget.CALLBACK): Any? = try {
        sandbox.call(fn, args, budget).also { failures = 0 }
    } catch (e: AddonScriptException) {
        failures++
        log(AddonLog.Level.ERROR, "$what: ${e.message}")
        if (failures >= MAX_FAILURES && !closing) host.failed(id, e.message ?: what)
        null
    }

    override fun callback(fn: LuaValue): Callback {
        if (!fn.isfunction()) throw LuaError("a callback must be a function")
        return Callback { args -> post { invoke("callback", fn, args.toList()) } }
    }

    // Context for capabilities

    override fun granted(permission: String) = permission in manifest.permissions && permission in grants()

    override fun require(permission: String) {
        if (permission !in manifest.permissions) throw LuaError("the permission '$permission' is not declared in manifest.json")
        if (permission !in grants()) throw LuaError("the permission '$permission' was not granted")
    }

    override fun log(level: AddonLog.Level, message: String) {
        log.add(level, message)
        host.log(id, level, message)
    }

    override fun emit(name: String, payload: Any?) {
        if (name !in manifest.events) throw LuaError("event '$name' is not declared under events in manifest.json")
        bus.publish("$id:$name", Json.normalize(payload), id)
    }

    override fun onStop(cleanup: () -> Unit) {
        if (closing) runCatching(cleanup) else synchronized(cleanups) { cleanups.addLast(cleanup) }
    }

    // Package files

    /** The text of a package file, refused if it no longer matches the digest it was installed with. */
    fun text(path: String): String? = bytes(path)?.toString(Charsets.UTF_8)

    fun bytes(path: String): ByteArray? {
        val f = pkg.contents.file(path) ?: return null
        val b = f.readBytes()
        if (Archive.sha256(b) != pkg.contents.digests[path]) throw SecurityException("$path was changed after the add-on was installed")
        return b
    }

    /** An asset of the package after its digest was checked once, for images the host draws. */
    fun asset(path: String): File? {
        val f = pkg.contents.file(path) ?: return null
        if (path !in checked) {
            if (f.inputStream().use(Archive::sha256) != pkg.contents.digests[path]) return null
            checked += path
        }
        return f
    }

    fun translator(): Translator {
        val languages = host.languages()
        translation?.takeIf { it.first == languages }?.let { return it.second }
        return locales.translator(languages).also { translation = languages to it }
    }

    /** Resolves `@locale:key` text of the manifest. */
    fun resolve(text: String): String = translator().resolve(text)

    fun screen(path: String): Result<Screen> = screens.getOrPut(path) {
        runCatching {
            val text = text(path) ?: throw IllegalArgumentException("$path is not in the package")
            ScreenParser(pkg.contents.digests.keys, locales.keys).parse(path, text)
        }.onFailure { log(AddonLog.Level.ERROR, "screen $path: ${it.message}") }
    }

    // Navigation and screen actions

    /** Remembers a screen with its parameters and returns the launcher route that shows it. */
    fun push(screen: String, params: Map<String, Any?>, parent: String? = current): String {
        if (!PackagePaths.valid(screen) || screen !in pkg.contents.digests) throw IllegalArgumentException("screen '$screen' is not in the package")
        @Suppress("UNCHECKED_CAST")
        val values = Json.normalize(params) as Map<String, Any?>
        val key = synchronized(entries) { "s${++entrySerial}".also { entries[it] = Entry(it, screen, values, parent) } }
        return route(key)
    }

    /** The launcher route the add-on's screen on show has; the host sets it as pages appear. */
    @Volatile var current: String? = null

    fun entry(route: String): Entry? = synchronized(entries) { entries[route.removePrefix("$id$ROUTE")] }

    fun route(key: String) = "$id$ROUTE$key"

    fun scope(params: Map<String, Any?> = emptyMap(), item: Any? = null, index: Int? = null): Scope = object : Scope {
        override fun root(name: String): Any? = when (name) {
            "state" -> state.root
            "settings" -> settings.values
            "params" -> params
            "item" -> item
            "index" -> index?.toLong()
            "addon" -> mapOf("id" to id, "version" to manifest.version.toString())
            else -> null
        }

        override fun call(name: String, args: List<Any?>): Result<Any?>? = when (name) {
            "t" -> Result.success(translator().text(Values.text(args.firstOrNull()), args.drop(1)))
            else -> null
        }
    }

    fun text(prop: Prop.Text?, scope: Scope): String = when {
        prop == null -> ""
        prop.locale != null -> translator().text(prop.locale)
        else -> prop.template?.text(scope).orEmpty()
    }

    fun read(binding: Prop.Binding): Any? =
        if (binding.root == "settings") settings.values[binding.path.first()] else state.get(binding.path)

    fun write(binding: Prop.Binding, value: Any?) {
        try {
            if (binding.root == "settings") setSetting(binding.path.first(), value) else state.set(binding.path, value)
        } catch (e: IllegalArgumentException) {
            log(AddonLog.Level.WARN, "${binding}: ${e.message}")
        }
    }

    /** Runs a screen action. [extra] carries what the input reports, such as `value` of an `onChange`. */
    fun perform(action: Action, scope: Scope, extra: Map<String, Any?> = emptyMap(), from: String? = current) {
        if (!active) return
        when (action) {
            is Action.Call -> call(action.function, action.args.mapValues { it.value.eval(scope) } + extra)
            is Action.Navigate -> host.open(id, push(action.screen, action.params.mapValues { it.value.eval(scope) }, from))
            Action.Back -> host.back(id)
            is Action.Set -> write(action.target, action.value.eval(scope))
            is Action.Toggle -> write(action.target, !Values.truthy(read(action.target)))
            is Action.Open -> host.open(id, action.route)
            is Action.Sequence -> action.actions.forEach { perform(it, scope, extra, from) }
        }
    }

    fun answer(confirmed: Boolean) {
        val d = dialog ?: return
        dialog = null
        d.answer(confirmed)
    }

    fun setSetting(key: String, value: Any?) {
        if (settings.set(key, value)) notifyLocal(SETTINGS_CHANGED, mapOf("key" to key, "value" to settings.values[key]))
    }

    private fun notifyLocal(name: String, payload: Any?) = post {
        local[name]?.values?.toList()?.forEach { fn -> invoke(name, fn, listOf(payload, name)) }
    }

    // The `app` table

    private fun api(): LuaTable {
        val app = LuaTable()
        app["addon"] = table("id" to id, "version" to manifest.version.toString(), "apiVersion" to manifest.apiVersion)
        app["now"] = fn("now") { System.currentTimeMillis() }
        app["log"] = LuaTable().also { t ->
            for (level in AddonLog.Level.values()) {
                t[level.name.lowercase()] = fn("log") { a -> log(level, (1..a.narg()).joinToString(" ") { a.arg(it).tojstring() }); null }
            }
        }
        app["locale"] = LuaTable().also { t ->
            t["get"] = fn("locale.get") { a -> translator().text(a.checkjstring(1), LuaValues.args(a, 2)) }
            t["language"] = fn("locale.language") { host.languages().firstOrNull() ?: manifest.defaultLocale }
        }
        app["state"] = LuaTable().also { t ->
            t["get"] = fn("state.get") { a -> if (a.isnil(1)) state.root else state.get(path(a.checkjstring(1))) }
            t["set"] = fn("state.set") { a -> state.set(path(a.checkjstring(1)), LuaValues.fromLua(a.arg(2))); null }
            t["update"] = fn("state.update") { a ->
                @Suppress("UNCHECKED_CAST")
                val values = LuaValues.fromLua(a.checktable(1)) as? Map<String, Any?> ?: throw LuaError("state.update takes a table with names")
                state.update(values)
                null
            }
        }
        app["settings"] = LuaTable().also { t ->
            t["get"] = fn("settings.get") { a -> settings.get(a.checkjstring(1)) }
            t["set"] = fn("settings.set") { a -> setSetting(a.checkjstring(1), LuaValues.fromLua(a.arg(2))); null }
            t["all"] = fn("settings.all") { settings.values }
        }
        app["storage"] = LuaTable().also { t ->
            t["get"] = fn("storage.get") { a -> store.get(a.checkjstring(1)) }
            t["set"] = fn("storage.set") { a -> store.set(a.checkjstring(1), LuaValues.fromLua(a.arg(2))); changed("storage"); null }
            t["remove"] = fn("storage.remove") { a -> store.remove(a.checkjstring(1)); changed("storage"); null }
            t["keys"] = fn("storage.keys") { store.keys() }
        }
        app["db"] = LuaTable().also { t ->
            fun db() = db ?: throw LuaError("the add-on has no storage schema (manifest.json \"storage\")")
            t["insert"] = fn("db.insert") { a -> db().insert(a.checkjstring(1), map(a, 2)).also { changed(a.checkjstring(1)) } }
            t["query"] = fn("db.query") { a -> db().query(a.checkjstring(1), if (a.isnil(2)) emptyMap() else map(a, 2)) }
            t["update"] = fn("db.update") { a -> db().update(a.checkjstring(1), LuaValues.fromLua(a.arg(2)), map(a, 3)).also { changed(a.checkjstring(1)) } }
            t["delete"] = fn("db.delete") { a -> db().delete(a.checkjstring(1), LuaValues.fromLua(a.arg(2))).also { changed(a.checkjstring(1)) } }
            t["count"] = fn("db.count") { a -> db().count(a.checkjstring(1), LuaValues.fromLua(a.arg(2))) }
        }
        app["files"] = LuaTable().also { t ->
            t["read"] = fn("files.read") { a -> files.read(a.checkjstring(1)) }
            t["write"] = fn("files.write") { a -> files.write(a.checkjstring(1), a.checkjstring(2)); null }
            t["append"] = fn("files.append") { a -> files.append(a.checkjstring(1), a.checkjstring(2)); null }
            t["list"] = fn("files.list") { a -> files.list(a.optjstring(1, "")) }
            t["exists"] = fn("files.exists") { a -> files.exists(a.checkjstring(1)) }
            t["delete"] = fn("files.delete") { a -> files.delete(a.checkjstring(1)) }
            t["size"] = fn("files.size") { a -> files.size(a.checkjstring(1)) }
        }
        app["events"] = LuaTable().also { t ->
            t["on"] = fn("events.on") { a -> subscribe(a.checkjstring(1), a.checkfunction(2)) }
            t["off"] = fn("events.off") { a -> unsubscribe(a.checkint(1)); null }
            t["emit"] = fn("events.emit") { a -> emit(a.checkjstring(1), LuaValues.fromLua(a.arg(2))); null }
        }
        app["tasks"] = LuaTable().also { t ->
            t["after"] = fn("tasks.after") { a -> timer(a.checklong(1), a.checkfunction(2), repeat = false) }
            t["every"] = fn("tasks.every") { a -> timer(a.checklong(1), a.checkfunction(2), repeat = true) }
            t["cancel"] = fn("tasks.cancel") { a -> synchronized(timers) { timers.remove(a.checkint(1)) }?.cancel(false); null }
        }
        app["ui"] = LuaTable().also { t ->
            t["open"] = fn("ui.open") { a -> host.open(id, push(a.checkjstring(1), if (a.isnil(2)) emptyMap() else map(a, 2))); null }
            t["back"] = fn("ui.back") { host.back(id); null }
            t["toast"] = fn("ui.toast") { a -> host.toast(id, a.checkjstring(1).take(200)); null }
            t["dialog"] = fn("ui.dialog") { a ->
                val spec = a.checktable(1)
                val done = if (a.isfunction(2)) callback(a.arg(2)) else null
                val text: (String) -> String? = { key -> spec.get(key).takeIf { it.isstring() }?.tojstring()?.let(::resolve) }
                dialog = Dialog(
                    text("title") ?: "", text("text") ?: "", text("confirm") ?: "OK", text("dismiss"),
                ) { confirmed -> done?.invoke(confirmed) }
                null
            }
        }
        app["navigation"] = LuaTable().also { t ->
            t["open"] = fn("navigation.open") { a -> host.open(id, a.checkjstring(1)); null }
            t["badge"] = fn("navigation.badge") { a ->
                val nav = a.checkjstring(1)
                if (manifest.navigation.none { it.id == nav }) throw LuaError("no navigation entry '$nav' in manifest.json")
                val v = LuaValues.fromLua(a.arg(2))
                if (v == null || v == false || v == 0L) badges.remove(nav) else badges[nav] = v
                null
            }
        }
        app["permissions"] = LuaTable().also { t ->
            t["has"] = fn("permissions.has") { a -> granted(a.checkjstring(1)) }
            t["list"] = fn("permissions.list") { manifest.permissions.filter(::granted) }
        }
        app["addons"] = LuaTable().also { t ->
            t["installed"] = fn("addons.installed") { a -> host.installedVersion(a.checkjstring(1)) }
            t["call"] = fn("addons.call") { a ->
                val other = a.checkjstring(1)
                if (manifest.dependencies.none { it.id == other }) throw LuaError("'$other' is not listed under dependencies")
                val peer = host.peer(other) ?: throw LuaError("$other is not running")
                LuaValues.toLua(peer.export(a.checkjstring(2), LuaValues.args(a, 3), id))
            }
        }
        app["json"] = LuaTable().also { t ->
            t["encode"] = fn("json.encode") { a -> Json.encode(LuaValues.fromLua(a.arg(1))) }
            t["decode"] = fn("json.decode") { a ->
                val text = a.checkjstring(1)
                if (text.length > MAX_JSON) throw LuaError("JSON text longer than $MAX_JSON characters")
                Json.parse(text)
            }
        }
        for (c in capabilities) app[c.name] = LuaTable().also { c.install(it, this) }
        return app
    }

    private fun changed(what: String) = notifyLocal(STORAGE_CHANGED, mapOf("table" to what))

    private fun subscribe(name: String, fn: LuaValue): Int {
        if (subscriptions.size + local.values.sumOf { it.size } >= MAX_SUBSCRIPTIONS) throw LuaError("more than $MAX_SUBSCRIPTIONS subscriptions")
        val handle = ++handles
        if (name in LOCAL_EVENTS) {
            local.getOrPut(name) { LinkedHashMap() }[handle] = fn
            subscriptions[handle] = { local[name]?.remove(handle) }
        } else {
            if (name.length > 129 || name.isBlank()) throw LuaError("invalid event name '$name'")
            subscriptions[handle] = bus.subscribe(owner, name) { e -> post { invoke(e.name, fn, listOf(e.payload, e.name, e.sender)) } }
        }
        return handle
    }

    private fun unsubscribe(handle: Int) {
        subscriptions.remove(handle)?.invoke()
    }

    private fun timer(millis: Long, fn: LuaValue, repeat: Boolean): Int {
        if (millis < 0 || millis > MAX_DELAY_MS) throw LuaError("a delay must be 0 to $MAX_DELAY_MS ms")
        if (repeat && millis < MIN_INTERVAL_MS) throw LuaError("an interval must be at least $MIN_INTERVAL_MS ms")
        val handle = ++handles
        synchronized(timers) {
            if (timers.size >= MAX_TIMERS) throw LuaError("more than $MAX_TIMERS timers")
            val task = Runnable {
                if (!active) return@Runnable
                if (!repeat) synchronized(timers) { timers.remove(handle) }
                invoke("timer", fn, emptyList())
            }
            timers[handle] = if (repeat) executor.scheduleWithFixedDelay(task, millis, millis, TimeUnit.MILLISECONDS)
                else executor.schedule(task, millis, TimeUnit.MILLISECONDS)
        }
        return handle
    }

    private fun path(text: String): List<String> {
        val parts = text.split('.')
        if (parts.any { it.isEmpty() || it.length > 64 } || parts.size > 16) throw LuaError("invalid state path '$text'")
        return parts
    }

    @Suppress("UNCHECKED_CAST")
    private fun map(a: Varargs, i: Int): Map<String, Any?> =
        LuaValues.fromLua(a.checktable(i)) as? Map<String, Any?> ?: (if (a.checktable(i).length() == 0) emptyMap() else throw LuaError("argument $i must be a table with names"))

    private fun table(vararg values: Pair<String, Any?>) = LuaTable().also { t -> values.forEach { (k, v) -> t[k] = LuaValues.toLua(v) } }

    companion object {
        const val MAX_FAILURES = 5
        const val MAX_TIMERS = 64
        const val MAX_SUBSCRIPTIONS = 200
        const val MAX_ENTRIES = 64
        const val MIN_INTERVAL_MS = 100L
        const val MAX_DELAY_MS = 86_400_000L
        const val MAX_JSON = 4 shl 20
        const val PEER_TIMEOUT_MS = 2_500L
        const val ROUTE = ":"
        const val SETTINGS_CHANGED = EventBus.SETTINGS
        const val STORAGE_CHANGED = EventBus.STORAGE
        private val LOCAL_EVENTS = setOf(SETTINGS_CHANGED, STORAGE_CHANGED)
        private const val STACK_BYTES = 8L shl 20
        private val SERIAL = AtomicInteger()

        /** A host function: exceptions become Lua errors that name [name], so scripts can catch them with `pcall`. */
        fun fn(name: String, body: (Varargs) -> Any?): LuaValue = object : VarArgFunction() {
            override fun invoke(args: Varargs): Varargs = try {
                LuaValues.toLua(body(args))
            } catch (e: LuaError) {
                throw e
            } catch (e: Exception) {
                throw LuaError("$name: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }
}
