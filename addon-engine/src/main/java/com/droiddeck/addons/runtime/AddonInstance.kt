package com.droiddeck.addons.runtime

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.droiddeck.addons.events.EventBus
import com.droiddeck.addons.format.Archive
import com.droiddeck.addons.format.Json
import com.droiddeck.addons.format.PackagePaths
import com.droiddeck.addons.format.VerifiedPackage
import com.droiddeck.addons.locale.Locales
import com.droiddeck.addons.locale.Translator
import com.droiddeck.addons.script.AddonScriptException
import com.droiddeck.addons.script.Budget
import com.droiddeck.addons.script.ScriptError
import com.droiddeck.addons.script.ScriptSandbox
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Function
import org.mozilla.javascript.Scriptable
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * One running add-on: its scripts on a thread of its own, its screens, state, settings and storage, and every
 * subscription, timer and callback it holds. [unload] ends all of them, whatever the add-on's own hooks do.
 *
 * The host calls the exports of the entry module: the lifecycle hooks, the actions screens name, and the functions
 * listed under `exports`. A hook may return a Promise; its phase ends when the Promise settles.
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
    private val capabilityEvents = capabilities.flatMap { c -> c.events.map { "${c.name}.$it" } }.toSet()
    private val localEvents = LOCAL_EVENTS + capabilityEvents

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
    private lateinit var sandbox: ScriptSandbox
    @Volatile private var started = false
    @Volatile private var closing = false
    @Volatile private var unloading = false
    private var failures = 0

    private val subscriptions = HashMap<Int, () -> Unit>()
    private val local = HashMap<String, MutableMap<Int, Function>>()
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
                open()
            }
            when (start) {
                Start.INSTALL -> hook("onInstall")
                Start.UPDATE -> hook("onUpdate", previous)
                Start.LOAD -> {}
            }
            hook("onLoad")
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    /** Runs `onEnable` once the host shows the add-on's entries. */
    fun enabled() = post { callExport("onEnable", emptyList(), Budget.LIFECYCLE, optional = true) }

    /** Runs `onDisable` and `onUnload`, then removes every subscription, timer and callback and closes storage. */
    suspend fun unload() {
        if (!started) return shutdown()
        unloading = true
        for (name in listOf("onDisable", "onUnload")) {
            runCatching { hook(name) }.onFailure { log(AddonLog.Level.ERROR, it.message ?: name) }
        }
        close()
    }

    /** Loads the scripts of an add-on that is about to be removed and runs its `onUninstall`. */
    suspend fun uninstall() {
        try {
            onThread {
                started = true
                open()
            }
            unloading = true
            runCatching { hook("onUninstall") }.onFailure { log(AddonLog.Level.ERROR, it.message ?: "onUninstall") }
        } finally {
            close()
        }
    }

    private fun open() {
        sandbox = ScriptSandbox({ path -> text(path) }, { level, line -> log(level, line) })
        manifest.storage?.let { path ->
            val schema = StorageSchema.parse(text(path) ?: throw AddonScriptException("$path is missing"))
            db = SchemaDatabase(File(dataDir, "data.sqlite"), schema)
        }
        sandbox.run(Budget.LIFECYCLE) {
            sandbox.define("app", api())
            globals()
        }
        sandbox.loadMain(manifest.entryPoint)
    }

    /** Runs export [name] if there is one and waits, off the add-on's thread, until the Promise it returns settles. */
    private suspend fun hook(name: String, vararg args: Any?) {
        val done = CompletableDeferred<Unit>()
        try {
            onThread {
                sandbox.run(Budget.LIFECYCLE) {
                    val fn = sandbox.export(name)
                    if (fn == null) done.complete(Unit)
                    else sandbox.whenSettled(sandbox.invoke(fn, args.toList()), convert = false) { r ->
                        r.fold({ done.complete(Unit) }, { done.completeExceptionally(AddonScriptException("$name: ${it.message}", cause = it)) })
                    }
                }
            }
        } catch (e: AddonScriptException) {
            throw AddonScriptException("$name: ${e.message}", e.budget, e)
        }
        withTimeoutOrNull(Budget.LIFECYCLE.millis) { done.await() }
            ?: throw AddonScriptException("$name: the Promise it returned did not settle within ${Budget.LIFECYCLE.millis / 1000} s", budget = true)
    }

    private suspend fun close() {
        closing = true
        try {
            onThread { teardown() }
        } catch (e: Exception) {
            teardown()
        } finally {
            shutdown()
        }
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
        dialog?.answer?.invoke(false)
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

    // Calls into script

    override fun post(block: () -> Unit) {
        if (!active) return
        try {
            executor.execute { if (active) block() }
        } catch (_: RejectedExecutionException) {
        }
    }

    /** Calls the entry module's export [function] with [event], from any thread. */
    fun call(function: String, event: Map<String, Any?> = emptyMap()) = post { callExport(function, listOf(event)) }

    private fun callExport(name: String, args: List<Any?>, budget: Budget = Budget.CALLBACK, optional: Boolean = false) = guarded(name, budget) {
        val fn = sandbox.export(name)
        if (fn == null) {
            if (!optional) log(AddonLog.Level.ERROR, "the entry module exports no function '$name'")
        } else {
            sandbox.whenSettled(sandbox.invoke(fn, args), convert = false) { r -> r.onFailure { failed(name, it) } }
        }
    }

    private fun callFunction(what: String, fn: Function, args: List<Any?>) = guarded(what) {
        sandbox.whenSettled(sandbox.invoke(fn, args), convert = false) { r -> r.onFailure { failed(what, it) } }
    }

    private fun guarded(what: String, budget: Budget = Budget.CALLBACK, block: () -> Unit) {
        val before = failures
        try {
            sandbox.run(budget, block)
            if (failures == before) failures = 0
        } catch (e: AddonScriptException) {
            failed(what, e)
        }
    }

    private fun failed(what: String, e: Throwable) {
        failures++
        log(AddonLog.Level.ERROR, "$what: ${e.message}")
        if (failures >= MAX_FAILURES && !closing && !unloading) host.failed(id, e.message ?: what)
    }

    /**
     * Calls the export [name] for the add-on [caller]. [done] gets the plain result once the function's Promise, if it
     * returns one, settles; it runs on this add-on's thread, or on the caller's when this add-on is not running.
     */
    fun export(name: String, args: List<Any?>, caller: String, done: (Result<Any?>) -> Unit) {
        val once = AtomicBoolean()
        val finish = { r: Result<Any?> -> if (once.compareAndSet(false, true)) done(r) }
        if (name !in manifest.exports) return finish(Result.failure(ScriptError("$id does not export '$name'")))
        if (!active) return finish(Result.failure(ScriptError("$id is not running")))
        try {
            executor.execute {
                if (!active) return@execute finish(Result.failure(ScriptError("$id is not running")))
                try {
                    sandbox.run(Budget.CALLBACK) {
                        val fn = sandbox.export(name) ?: throw ScriptError("$id has no function '$name'")
                        sandbox.whenSettled(sandbox.invoke(fn, args)) { r -> finish(r.fold({ Result.success(it) }, { Result.failure(ScriptError("$id.$name: ${it.message}")) })) }
                    }
                } catch (e: Exception) {
                    finish(Result.failure(ScriptError("$id.$name: ${e.message}")))
                }
            }
        } catch (e: RejectedExecutionException) {
            finish(Result.failure(ScriptError("$id is not running")))
        }
    }

    private fun settle(deferred: ScriptSandbox.Deferred, result: Result<Any?>, what: String) = post { guarded(what) { deferred.settle(result) } }

    // Context for capabilities

    override fun granted(permission: String) = permission in manifest.permissions && permission in grants()

    override fun require(permission: String) {
        if (permission !in manifest.permissions) throw ScriptError("the permission '$permission' is not declared in manifest.json")
        if (permission !in grants()) throw ScriptError("the permission '$permission' was not granted")
    }

    override fun log(level: AddonLog.Level, message: String) {
        log.add(level, message)
        host.log(id, level, message)
    }

    override fun emit(name: String, payload: Any?) {
        if (name !in manifest.events) throw ScriptError("event '$name' is not declared under events in manifest.json")
        bus.publish("$id:$name", Json.normalize(payload), id)
    }

    override fun deliver(event: String, payload: Any?) {
        require(event in capabilityEvents) { "'$event' is not an event of a capability" }
        notifyLocal(event, Json.normalize(payload))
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

    /** Puts [text] on the clipboard for a screen's copy button. */
    fun copyText(text: String) = host.copy(id, text.take(4096))

    override fun packageFile(path: String): File? = asset(path)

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

    override val showing: Boolean get() = current != null

    fun entry(route: String): Entry? = synchronized(entries) { entries[route.removePrefix("$id$ROUTE")] }

    fun route(key: String) = "$id$ROUTE$key"

    /** The roots screen expressions read; [screen] describes the page a screen is drawn in. */
    fun scope(params: Map<String, Any?> = emptyMap(), item: Any? = null, index: Int? = null, screen: Map<String, Any?>? = null): Scope = object : Scope {
        override fun root(name: String): Any? = when (name) {
            "state" -> state.root
            "settings" -> settings.values
            "params" -> params
            "item" -> item
            "index" -> index?.toLong()
            "addon" -> mapOf("id" to id, "version" to manifest.version.toString())
            "screen" -> screen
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
        local[name]?.values?.toList()?.forEach { fn -> callFunction(name, fn, listOf(payload, name)) }
    }

    // The `app` object

    private fun api(): Scriptable {
        val s = sandbox
        fun f(name: String, body: (List<Any?>) -> Any?) = s.function(name) { a -> s.toJs(body(a.map(s::fromJs))) }
        val app = s.obj(
            "addon" to s.obj("id" to id, "version" to manifest.version.toString(), "apiVersion" to manifest.apiVersion),
            "log" to s.obj(*AddonLog.Level.values().map { level ->
                level.name.lowercase() to s.function("log.${level.name.lowercase()}") { a -> log(level, a.joinToString(" ") { s.describe(it) }) }
            }.toTypedArray()),
            "locale" to s.obj(
                "get" to f("locale.get") { a -> translator().text(a.stringArg(0, "locale.get"), a.drop(1)) },
                "language" to f("locale.language") { host.languages().firstOrNull() ?: manifest.defaultLocale },
                "number" to f("locale.number") { a ->
                    val v = (a.getOrNull(0) as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: throw ScriptError("locale.number needs a finite number")
                    val digits = ((a.getOrNull(1) as? Number)?.toInt() ?: 0).coerceIn(0, 6)
                    String.format(java.util.Locale.forLanguageTag(host.languages().firstOrNull() ?: manifest.defaultLocale), "%.${digits}f", v)
                },
            ),
            "state" to s.obj(
                "get" to f("state.get") { a -> if (a.isEmpty() || a[0] == null) state.root else state.get(path(a.stringArg(0, "state.get"))) },
                "set" to f("state.set") { a -> state.set(path(a.stringArg(0, "state.set")), a.getOrNull(1)) },
                "update" to f("state.update") { a -> state.update(a.objectArg(0, "state.update")) },
            ),
            "settings" to s.obj(
                "get" to f("settings.get") { a -> settings.get(a.stringArg(0, "settings.get")) },
                "set" to f("settings.set") { a -> setSetting(a.stringArg(0, "settings.set"), a.getOrNull(1)) },
                "all" to f("settings.all") { settings.values },
            ),
            "storage" to s.obj(
                "get" to f("storage.get") { a -> store.get(a.stringArg(0, "storage.get")) },
                "set" to f("storage.set") { a -> store.set(a.stringArg(0, "storage.set"), a.getOrNull(1)); changed("storage") },
                "remove" to f("storage.remove") { a -> store.remove(a.stringArg(0, "storage.remove")); changed("storage") },
                "keys" to f("storage.keys") { store.keys() },
            ),
            "db" to s.obj(
                "insert" to f("db.insert") { a -> db().insert(a.stringArg(0, "db.insert"), a.objectArg(1, "db.insert")).also { changed(a[0] as String) } },
                "query" to f("db.query") { a -> db().query(a.stringArg(0, "db.query"), if (a.getOrNull(1) == null) emptyMap() else a.objectArg(1, "db.query")) },
                "update" to f("db.update") { a -> db().update(a.stringArg(0, "db.update"), a.getOrNull(1), a.objectArg(2, "db.update")).also { changed(a[0] as String) } },
                "delete" to f("db.delete") { a -> db().delete(a.stringArg(0, "db.delete"), a.getOrNull(1)).also { changed(a[0] as String) } },
                "count" to f("db.count") { a -> db().count(a.stringArg(0, "db.count"), a.getOrNull(1)) },
            ),
            "files" to s.obj(
                "read" to f("files.read") { a -> files.read(a.stringArg(0, "files.read")) },
                "write" to f("files.write") { a -> files.write(a.stringArg(0, "files.write"), a.stringArg(1, "files.write")) },
                "append" to f("files.append") { a -> files.append(a.stringArg(0, "files.append"), a.stringArg(1, "files.append")) },
                "list" to f("files.list") { a -> files.list(a.getOrNull(0) as? String ?: "") },
                "exists" to f("files.exists") { a -> files.exists(a.stringArg(0, "files.exists")) },
                "delete" to f("files.delete") { a -> files.delete(a.stringArg(0, "files.delete")) },
                "size" to f("files.size") { a -> files.size(a.stringArg(0, "files.size")) },
                "asset" to f("files.asset") { a -> text(a.stringArg(0, "files.asset")) },
            ),
            "events" to s.obj(
                "on" to s.function("events.on") { a -> subscribe(string(a, 0, "events.on"), fn(a, 1, "events.on")) },
                "off" to f("events.off") { a -> (a.getOrNull(0) as? Number)?.let { subscriptions.remove(it.toInt())?.invoke() } },
                "emit" to f("events.emit") { a -> emit(a.stringArg(0, "events.emit"), a.getOrNull(1)) },
            ),
            "tasks" to s.obj(
                "after" to s.function("tasks.after") { a -> timer(delay(a, 0, "tasks.after"), fn(a, 1, "tasks.after"), repeat = false) },
                "every" to s.function("tasks.every") { a ->
                    val ms = delay(a, 0, "tasks.every")
                    if (ms < MIN_INTERVAL_MS) throw ScriptError("an interval must be at least $MIN_INTERVAL_MS ms")
                    timer(ms, fn(a, 1, "tasks.every"), repeat = true)
                },
                "cancel" to f("tasks.cancel") { a -> (a.getOrNull(0) as? Number)?.let { cancel(it.toInt()) } },
            ),
            "ui" to s.obj(
                "open" to f("ui.open") { a -> host.open(id, push(a.stringArg(0, "ui.open"), if (a.getOrNull(1) == null) emptyMap() else a.objectArg(1, "ui.open"))) },
                "back" to f("ui.back") { host.back(id) },
                "toast" to f("ui.toast") { a -> host.toast(id, a.stringArg(0, "ui.toast").take(200)) },
                "copy" to f("ui.copy") { a -> host.copy(id, a.stringArg(0, "ui.copy").take(4096)) },
                "showing" to f("ui.showing") { current != null },
                "share" to f("ui.share") { a ->
                    val spec = a.objectArg(0, "ui.share")
                    val text = spec.text("text")?.take(MAX_SHARED_TEXT)
                    val file = spec.text("file")?.let { p ->
                        val f = runCatching { files.resolve(p) }.getOrElse { throw ScriptError("ui.share: ${it.message}") }
                        f.takeIf { it.isFile } ?: throw ScriptError("ui.share: '$p' is not a file")
                    }
                    if ((text == null) == (file == null)) throw ScriptError("ui.share takes either text or a file")
                    val type = spec.text("type")?.takeIf { MIME.matches(it) } ?: if (file != null) "application/octet-stream" else "text/plain"
                    if (current == null) throw ScriptError("ui.share works only while one of the add-on's screens is open")
                    host.share(id, text, file, type, spec.text("title")?.let(::resolve)?.take(80))
                },
                "browse" to f("ui.browse") { a ->
                    val url = a.stringArg(0, "ui.browse")
                    if (!url.startsWith("https://") || url.length > 2048) throw ScriptError("ui.browse takes an https URL")
                    // Only a page the user is looking at may send them out of the launcher.
                    if (current == null) throw ScriptError("ui.browse works only while one of the add-on's screens is open")
                    host.browse(id, url)
                },
                "dialog" to s.function("ui.dialog") { a ->
                    promise("ui.dialog") { finish ->
                        val spec = listOf(s.fromJs(a.getOrNull(0))).objectArg(0, "ui.dialog")
                        val text = { key: String -> spec.text(key)?.let(::resolve) }
                        dialog?.answer?.invoke(false)
                        dialog = Dialog(text("title") ?: "", text("text") ?: "", text("confirm") ?: "OK", text("dismiss")) { confirmed ->
                            finish(Result.success(if (confirmed) "confirm" else "dismiss"))
                        }
                    }
                },
            ),
            "navigation" to s.obj(
                "open" to f("navigation.open") { a -> host.open(id, a.stringArg(0, "navigation.open")) },
                "badge" to f("navigation.badge") { a ->
                    val nav = a.stringArg(0, "navigation.badge")
                    if (manifest.navigation.none { it.id == nav }) throw ScriptError("no navigation entry '$nav' in manifest.json")
                    val v = a.getOrNull(1)
                    if (v == null || v == false || v == 0L) badges.remove(nav) else badges[nav] = v
                },
            ),
            "permissions" to s.obj(
                "has" to f("permissions.has") { a -> granted(a.stringArg(0, "permissions.has")) },
                "list" to f("permissions.list") { manifest.permissions.filter(::granted) },
            ),
            "addons" to s.obj(
                "installed" to f("addons.installed") { a -> host.installedVersion(a.stringArg(0, "addons.installed")) },
                "call" to s.function("addons.call") { a -> promise("addons.call") { finish -> callPeer(a, finish) } },
            ),
        )
        for (c in capabilities) {
            val calls = c.functions(this).map { (name, call) -> name to hostFunction("${c.name}.$name", call) }
            app.put(c.name, app, s.obj(*calls.toTypedArray()))
        }
        return app
    }

    /** `setTimeout` and the rest of the timer globals, on `app.tasks`. */
    private fun globals() {
        val s = sandbox
        s.define("setTimeout", s.function("setTimeout") { a -> timer(delay(a, 1, "setTimeout", lenient = true), fn(a, 0, "setTimeout"), false, a.drop(2)) })
        s.define("setInterval", s.function("setInterval") { a ->
            timer(delay(a, 1, "setInterval", lenient = true).coerceAtLeast(MIN_INTERVAL_MS), fn(a, 0, "setInterval"), true, a.drop(2))
        })
        for (name in listOf("clearTimeout", "clearInterval")) {
            s.define(name, s.function(name) { a -> (a.getOrNull(0) as? Number)?.let { cancel(it.toInt()) } })
        }
    }

    private fun hostFunction(name: String, call: HostCall): BaseFunction = when (call) {
        is HostCall.Now -> sandbox.function(name) { a -> sandbox.toJs(call.call(a.map(sandbox::fromJs))) }
        is HostCall.Later -> sandbox.function(name) { a -> promise(name) { finish -> call.call(a.map(sandbox::fromJs), finish) } }
    }

    /**
     * A Promise that [start] settles, once, through the function it gets, from any thread. What [start] throws rejects
     * the Promise, so a bad call reaches the script the same way a failed one does.
     */
    private fun promise(name: String, start: (finish: (Result<Any?>) -> Unit) -> Unit): Scriptable {
        val d = sandbox.deferred()
        val once = AtomicBoolean()
        try {
            start { r -> if (once.compareAndSet(false, true)) settle(d, r, name) }
        } catch (e: Exception) {
            val error = e as? ScriptError ?: ScriptError("$name: ${e.message ?: e.javaClass.simpleName}")
            if (once.compareAndSet(false, true)) d.settle(Result.failure(error))
        }
        return d.promise
    }

    private fun callPeer(a: Array<Any?>, finish: (Result<Any?>) -> Unit) {
        val other = string(a, 0, "addons.call")
        val function = string(a, 1, "addons.call")
        val args = a.drop(2).map(sandbox::fromJs)
        if (manifest.dependencies.none { it.id == other }) throw ScriptError("'$other' is not listed under dependencies")
        val peer = host.peer(other) ?: throw ScriptError("$other is not running")
        val timeout = executor.schedule({ finish(Result.failure(ScriptError("$other did not answer in time"))) }, PEER_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        peer.export(function, args, id) { r ->
            timeout.cancel(false)
            finish(r)
        }
    }

    private fun db() = db ?: throw ScriptError("the add-on has no storage schema (manifest.json \"storage\")")

    private fun changed(what: String) = notifyLocal(STORAGE_CHANGED, mapOf("table" to what))

    private fun subscribe(name: String, fn: Function): Int {
        if (subscriptions.size >= MAX_SUBSCRIPTIONS) throw ScriptError("more than $MAX_SUBSCRIPTIONS subscriptions")
        val handle = ++handles
        if (name in localEvents) {
            local.getOrPut(name) { LinkedHashMap() }[handle] = fn
            subscriptions[handle] = { local[name]?.remove(handle) }
        } else {
            if (name.length > 129 || name.isBlank()) throw ScriptError("invalid event name '$name'")
            subscriptions[handle] = bus.subscribe(owner, name) { e -> post { callFunction(e.name, fn, listOf(e.payload, e.name, e.sender)) } }
        }
        return handle
    }

    private fun timer(millis: Long, fn: Function, repeat: Boolean, args: List<Any?> = emptyList()): Int {
        val handle = ++handles
        synchronized(timers) {
            if (timers.size >= MAX_TIMERS) throw ScriptError("more than $MAX_TIMERS timers")
            val task = Runnable {
                if (!active) return@Runnable
                if (!repeat) synchronized(timers) { timers.remove(handle) }
                callFunction("timer", fn, args)
            }
            timers[handle] = if (repeat) executor.scheduleWithFixedDelay(task, millis, millis, TimeUnit.MILLISECONDS)
                else executor.schedule(task, millis, TimeUnit.MILLISECONDS)
        }
        return handle
    }

    private fun cancel(handle: Int) {
        synchronized(timers) { timers.remove(handle) }?.cancel(false)
    }

    private fun delay(a: Array<Any?>, i: Int, call: String, lenient: Boolean = false): Long {
        val n = a.getOrNull(i) as? Number
        if (n == null && !lenient) throw ScriptError("$call takes a delay in milliseconds as argument ${i + 1}")
        val ms = n?.toDouble()?.takeIf { !it.isNaN() } ?: 0.0
        if (ms < 0 || ms > MAX_DELAY_MS) {
            if (lenient) return ms.coerceIn(0.0, MAX_DELAY_MS.toDouble()).toLong()
            throw ScriptError("a delay must be 0 to $MAX_DELAY_MS ms")
        }
        return ms.toLong()
    }

    private fun string(a: Array<Any?>, i: Int, call: String): String =
        (a.getOrNull(i) as? CharSequence)?.toString() ?: throw ScriptError("$call takes a string as argument ${i + 1}")

    private fun fn(a: Array<Any?>, i: Int, call: String): Function =
        a.getOrNull(i) as? Function ?: throw ScriptError("$call takes a function as argument ${i + 1}")

    private fun path(text: String): List<String> {
        val parts = text.split('.')
        if (parts.any { it.isEmpty() || it.length > 64 } || parts.size > 16) throw ScriptError("invalid state path '$text'")
        return parts
    }

    companion object {
        const val MAX_FAILURES = 5
        const val MAX_TIMERS = 64
        const val MAX_SUBSCRIPTIONS = 200
        const val MAX_ENTRIES = 64
        const val MIN_INTERVAL_MS = 100L
        const val MAX_DELAY_MS = 86_400_000L
        const val PEER_TIMEOUT_MS = 30_000L
        const val MAX_SHARED_TEXT = 64 shl 10
        private val MIME = Regex("[a-z]+/[a-z0-9.+-]{1,64}")
        const val ROUTE = ":"
        const val SETTINGS_CHANGED = EventBus.SETTINGS
        const val STORAGE_CHANGED = EventBus.STORAGE
        private val LOCAL_EVENTS = setOf(SETTINGS_CHANGED, STORAGE_CHANGED)
        private const val STACK_BYTES = 8L shl 20
        private val SERIAL = AtomicInteger()
    }
}
