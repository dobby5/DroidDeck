package com.droiddeck.launcher.addons

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import com.droiddeck.addons.events.EventBus
import com.droiddeck.addons.format.Archive
import com.droiddeck.addons.format.Json
import com.droiddeck.addons.format.Origin
import com.droiddeck.addons.format.TrustStore
import com.droiddeck.addons.format.VerifiedPackage
import com.droiddeck.addons.format.Version
import com.droiddeck.addons.install.InstallException
import com.droiddeck.addons.install.InstalledAddon
import com.droiddeck.addons.install.Installation
import com.droiddeck.addons.locale.Locales
import com.droiddeck.addons.locale.Translator
import com.droiddeck.addons.runtime.AddonHost
import com.droiddeck.addons.runtime.AddonInstance
import com.droiddeck.addons.runtime.AddonLog
import com.droiddeck.addons.runtime.Capability
import com.droiddeck.addons.runtime.NetCapability
import com.droiddeck.launcher.BuildConfig
import com.droiddeck.launcher.R
import com.droiddeck.launcher.plugins.HostEvents
import com.droiddeck.launcher.plugins.PluginRegistry
import com.droiddeck.launcher.ui.NavTabs
import com.droiddeck.plugin.Placement
import com.droiddeck.plugin.PluginDescriptor
import com.droiddeck.plugin.PluginGate
import com.droiddeck.plugin.PluginPhase
import com.droiddeck.plugin.PluginSearchEntry
import com.droiddeck.plugin.PluginSettingsSection
import com.droiddeck.plugin.PluginTab
import com.droiddeck.plugin.PluginText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The add-ons installed in `files/addons`: what the plugin manager lists, installs, updates and removes. Each installed
 * add-on becomes a [PluginDescriptor] whose plugin is a [ScriptAddon], so it runs under [PluginRegistry] like any plugin.
 */
internal object AddonManager {
    private const val TAG = "Addons"
    private const val PREFS = "addons"
    private const val BUNDLED = "addons"
    private const val MAX_IMPORT_BYTES = 256L shl 20

    private lateinit var app: Context

    val context: Context get() = app
    lateinit var installation: Installation
        private set
    val bus = EventBus()
    val running = ConcurrentHashMap<String, AddonInstance>()
    private val logs = ConcurrentHashMap<String, AddonLog>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching = false

    var developerMode by mutableStateOf(false)
        private set

    /** Installed add-ons, observable in composition. */
    var installed by mutableStateOf<List<InstalledAddon>>(emptyList())
        private set

    /** Installed add-ons that cannot run, with the reason: a package that fails its checks, or a refused descriptor. */
    var problems by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    /** Problems of bundled packages this build could not install. */
    var bundledProblems by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    val ready: Boolean get() = ::installation.isInitialized

    val capabilities: List<Capability> by lazy { listOf(
        NetCapability(), NotifyCapability(app), PackagesCapability(app), DownloadsCapability(app), FoldersCapability(app), LibraryCapability(app),
        LauncherCapability(app), ProcessCapability(app), ServiceCapability(app), WebCapability(app), EntriesCapability(),
        session, EmulatorsCapability(app, session), DesktopCapability(app),
    ) }
    private val session by lazy { SessionCapability(app) }

    fun log(id: String): AddonLog = logs.getOrPut(id) { AddonLog() }

    /** Prepares the installation and returns a descriptor for each installed add-on; call before the registry installs. */
    fun init(context: Context): List<PluginDescriptor> {
        app = context.applicationContext
        developerMode = prefs().getBoolean("developer", false)
        installation = Installation(File(app.filesDir, "addons"), ::trust, Version.parse(BuildConfig.VERSION_NAME) ?: Version.of("0.0.0"), { developerMode })
        AddonStore.init(app, File(app.filesDir, "addons"))
        runCatching { syncBundled() }.onFailure { Log.w(TAG, "bundled add-ons could not be synced", it) }
        PluginData.migrate(app, installation)
        refresh()
        watchHostEvents()
        return installed.mapNotNull(::descriptorOrNull)
    }

    private fun prefs() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun trust(): TrustStore = runCatching { app.assets.open("$BUNDLED/trusted-keys.json").use { TrustStore.parse(it.reader().readText()) } }.getOrDefault(TrustStore.EMPTY)

    private class Bundled(val version: Version?, val signature: String?)

    /** `assets/addons/index.json`, written by the build: each bundled add-on's version and the digest of its `signature.json`. */
    private fun bundledIndex(): Map<String, Bundled> = runCatching {
        val json = app.assets.open("$BUNDLED/index.json").use { Json.parseObject(it.reader().readText()) }
        (json["addons"] as? Map<*, *>).orEmpty().mapNotNull { (k, v) ->
            val m = v as? Map<*, *> ?: return@mapNotNull null
            ((k as? String) ?: return@mapNotNull null) to Bundled((m["version"] as? String)?.let(Version::parse), m["signature"] as? String)
        }.toMap()
    }.getOrDefault(emptyMap())

    private fun syncBundled() {
        val removed = installation.removedBundled()
        val due = bundledIndex().filter { (id, b) ->
            if (id in removed) return@filter false
            val e = installation.get(id) ?: return@filter true
            val installed = Version.parse(e.version)
            e.source == "bundled" && (installed == null || b.version == null || b.version > installed ||
                (b.version == installed && b.signature != installation.signatureDigest(id)))
        }
        if (due.isEmpty()) return
        val dir = File(app.cacheDir, "addons-bundled").apply { deleteRecursively(); mkdirs() }
        try {
            val files = due.keys.associateWith { id -> File(dir, "$id.dlc").also { f -> app.assets.open("$BUNDLED/$id.dlc").use { input -> f.outputStream().use(input::copyTo) } } }
            val (_, failed) = installation.syncBundled(files)
            bundledProblems = failed
            failed.forEach { (id, why) -> Log.w(TAG, "bundled add-on $id: $why") }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun refresh() {
        installed = installation.list()
    }

    private fun watchHostEvents() {
        if (watching) return
        watching = true
        scope.launch { HostEvents.foreground.collect { bus.publish(EventBus.FOREGROUND, it) } }
        scope.launch { HostEvents.session.collect { bus.publish(EventBus.SESSION, it) } }
    }

    fun languages(): List<String> {
        val locales = app.resources.configuration.locales
        return (0 until locales.size()).map { locales[it].toLanguageTag() }
    }

    /** [pkg]'s translations in the user's languages. */
    fun translator(pkg: VerifiedPackage): Translator =
        Locales.load(pkg.contents.digests.keys, { verifiedText(pkg, it) }, pkg.manifest.defaultLocale).translator(languages())

    /** A package's text file after checking its digest. */
    fun verifiedText(pkg: VerifiedPackage, path: String): String? {
        val f = pkg.contents.file(path) ?: return null
        val bytes = f.readBytes()
        return if (Archive.sha256(bytes) == pkg.contents.digests[path]) bytes.toString(Charsets.UTF_8) else null
    }

    private fun descriptorOrNull(e: InstalledAddon): PluginDescriptor? = try {
        descriptor(installation.open(e.id)).also { problems = problems - e.id }
    } catch (ex: Exception) {
        Log.w(TAG, "add-on ${e.id} cannot run", ex)
        problems = problems + (e.id to (ex.message ?: ex.javaClass.simpleName))
        null
    }

    private fun descriptor(pkg: VerifiedPackage): PluginDescriptor {
        val m = pkg.manifest
        val locales = Locales.load(pkg.contents.digests.keys, { verifiedText(pkg, it) }, m.defaultLocale)
        fun text(raw: String) = PluginText.Provided { ctx ->
            runCatching {
                val l = ctx.resources.configuration.locales
                locales.translator((0 until l.size()).map { l[it].toLanguageTag() }).resolve(raw)
            }.getOrDefault(raw)
        }
        val tabs = m.navigation.map { nav ->
            PluginTab(
                nav.id, text(nav.title), AddonIcons.resolve(nav.icon) { verifiedText(pkg, it) },
                when (nav.placement) { "bar" -> Placement.BAR; "hidden" -> Placement.HIDDEN; else -> Placement.MORE }, nav.after,
            )
        }
        val section = if (m.settingsScreen != null) PluginSettingsSection(m.id, text(m.name)) else null
        return PluginDescriptor(
            id = m.id,
            title = text(m.name),
            description = text(m.description),
            enabledByDefault = m.enabledByDefault,
            tabs = tabs,
            routes = listOf(m.id + AddonInstance.ROUTE),
            settings = section,
            search = m.settings.map { PluginSearchEntry(text(it.title), listOf(m.id, m.name)) },
            downloads = if ("downloads" in m.permissions) listOf(m.id) else emptyList(),
        ) { ScriptAddon(m.id) }
    }

    /** A fresh instance of [id], verified again; the registry starts it through [ScriptAddon]. */
    fun newInstance(id: String): AddonInstance {
        val pkg = installation.open(id)
        return AddonInstance(pkg, installation.dataDir(id), AppAddonHost, capabilities, { installation.get(id)?.granted ?: emptySet() }, bus, log(id))
    }

    /** The instance of [id] started: its update, if any, is final. */
    fun started(id: String, instance: AddonInstance) {
        running[id] = instance
        installation.confirm(id)
        main.post { refresh() }
        bus.publish(EventBus.ENABLED, mapOf("id" to id), null)
    }

    fun stopped(id: String) {
        running.remove(id)
        bus.publish(EventBus.DISABLED, mapOf("id" to id), null)
    }

    private val main = Handler(Looper.getMainLooper())

    // Operations the manager UI starts; each returns an error to show, or null.

    suspend fun prepareImport(uri: Uri): Installation.Prepared = withContext(Dispatchers.IO) {
        val file = File(app.cacheDir, "addon-import-${System.nanoTime()}.dlc")
        try {
            val input = app.contentResolver.openInputStream(uri) ?: throw InstallException(app.getString(R.string.addons_unreadable))
            input.use { src ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 shl 10)
                    var total = 0L
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_IMPORT_BYTES) throw InstallException(app.getString(R.string.addons_too_large))
                        out.write(buf, 0, n)
                    }
                }
            }
            installation.prepare(file, Origin.IMPORTED, "file")
        } finally {
            file.delete()
        }
    }

    suspend fun prepareFolder(path: String): Installation.Prepared = withContext(Dispatchers.IO) { installation.prepareFolder(File(path)) }

    suspend fun prepareFile(file: File, source: String): Installation.Prepared = withContext(Dispatchers.IO) { installation.prepare(file, Origin.IMPORTED, source) }

    /** Installs a package the user confirmed with [granted] permissions; an update that fails to start is rolled back. */
    suspend fun install(p: Installation.Prepared, granted: Set<String>): String? {
        val id = p.manifest.id
        if (p.existing != null) PluginRegistry.remove(id)
        val entry = try {
            withContext(Dispatchers.IO) { p.commit(granted) }
        } catch (e: InstallException) {
            p.discard()
            p.existing?.let { start(it.id) }
            return e.message
        }
        if (p.existing == null) PluginGate.save(app, id, true)
        refresh()
        val error = start(id) ?: return null
        val previous = entry.previous ?: return error
        PluginRegistry.remove(id)
        if (!withContext(Dispatchers.IO) { installation.rollback(id) }) return error
        refresh()
        start(id)
        return app.getString(R.string.addons_rolled_back, previous, error)
    }

    /** Registers [id] and waits until it is on, off or failed; returns its error. */
    private suspend fun start(id: String): String? {
        val entry = installation.get(id) ?: return null
        val d = withContext(Dispatchers.IO) { descriptorOrNull(entry) } ?: return problems[id]
        PluginRegistry.add(d)?.let { problems = problems + (id to it); return it }
        NavTabs.tabsChanged(app)
        val status = PluginRegistry.updates(id)?.first {
            it.phase == PluginPhase.ACTIVE || it.phase == PluginPhase.ERROR || (it.phase == PluginPhase.OFF && !PluginRegistry.enabled(id))
        }
        return status?.error?.takeIf { status.phase == PluginPhase.ERROR }
    }

    /** Runs [id]'s `onUninstall`, removes it and, unless [keepData], everything it stored. */
    suspend fun uninstall(id: String, keepData: Boolean) {
        PluginRegistry.remove(id)
        withContext(Dispatchers.IO) {
            runCatching { newInstance(id).uninstall() }.onFailure { Log.w(TAG, "onUninstall of $id did not run", it) }
            installation.uninstall(id, keepData)
        }
        PluginGate.forget(app, id)
        problems = problems - id
        if (!keepData) logs.remove(id)
        refresh()
        NavTabs.tabsChanged(app)
    }

    /** Loads [id] again from its package; in developer mode, after its folder changed. */
    suspend fun reload(id: String): String? {
        PluginRegistry.remove(id)
        return start(id)
    }

    fun setGranted(id: String, permission: String, on: Boolean) {
        val e = installation.get(id) ?: return
        installation.setGranted(id, if (on) e.granted + permission else e.granted - permission)
        refresh()
    }

    suspend fun setDeveloperMode(on: Boolean) {
        developerMode = on
        prefs().edit().putBoolean("developer", on).apply()
        for (e in installation.list()) {
            if (e.origin != Origin.DEVELOPER && e.folder == null) continue
            PluginRegistry.remove(e.id)
            start(e.id)
        }
    }

    /** Brings back the bundled add-ons the user uninstalled. */
    suspend fun restoreBundled() {
        val ids = installation.removedBundled()
        installation.restoreBundled(ids)
        withContext(Dispatchers.IO) { syncBundled() }
        refresh()
        for (id in ids) if (PluginRegistry.slot(id) == null) start(id)
    }

    val removedBundled: Set<String> get() = if (ready) installation.removedBundled().intersect(bundledIndex().keys) else emptySet()

    /** Leaves [id]'s current screen for the one it was opened from. */
    fun back(id: String) {
        val instance = running[id] ?: return
        val parent = instance.current?.let(instance::entry)?.parent ?: PluginRegistry.descriptor(id)?.tabs?.firstOrNull()?.route ?: return
        PluginRegistry.openRequest = parent
    }

    fun launch(block: suspend CoroutineScope.() -> Unit) = scope.launch(block = block)
}

/** What running add-ons reach of the app. */
internal object AppAddonHost : AddonHost {
    private val main = Handler(Looper.getMainLooper())

    override val appVersion: String get() = BuildConfig.VERSION_NAME

    override fun languages(): List<String> = AddonManager.languages()

    override fun log(addon: String, level: AddonLog.Level, message: String) {
        val priority = when (level) {
            AddonLog.Level.DEBUG -> Log.DEBUG
            AddonLog.Level.INFO -> Log.INFO
            AddonLog.Level.WARN -> Log.WARN
            AddonLog.Level.ERROR -> Log.ERROR
        }
        Log.println(priority, "Addon/$addon", message)
    }

    override fun toast(addon: String, text: String) {
        main.post { Toast.makeText(AddonManager.context, text, Toast.LENGTH_SHORT).show() }
    }

    override fun share(addon: String, text: String?, file: File?, type: String?, title: String?) {
        val context = AddonManager.context
        val send = Intent(Intent.ACTION_SEND).setType(type ?: "text/plain")
        if (file != null) {
            val shared = File(File(context.cacheDir, "share").apply { mkdirs() }, "$addon-${file.name}")
            runCatching { file.copyTo(shared, overwrite = true) }.onFailure { return }
            val uri = FileProvider.getUriForFile(context, context.packageName + ".logs", shared)
            send.putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri(shared.name, uri)
        } else send.putExtra(Intent.EXTRA_TEXT, text)
        main.post {
            runCatching {
                context.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
        }
    }

    override fun copy(addon: String, text: String) {
        main.post {
            runCatching {
                AddonManager.context.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText(text, text))
            }
            // Android 13+ shows its own confirmation when something is copied.
            if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(AddonManager.context, text, Toast.LENGTH_SHORT).show()
        }
    }

    override fun browse(addon: String, url: String) {
        main.post {
            runCatching {
                AddonManager.context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    override fun open(addon: String, route: String) {
        main.post { PluginRegistry.openRequest = route }
    }

    override fun back(addon: String) {
        main.post { AddonManager.back(addon) }
    }

    override fun failed(addon: String, reason: String) {
        main.post { PluginRegistry.fail(addon, reason) }
    }

    override fun peer(id: String): AddonInstance? = AddonManager.running[id]

    override fun installedVersion(id: String): String? = AddonManager.installation.get(id)?.version
}
