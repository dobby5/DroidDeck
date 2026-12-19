package com.droiddeck.launcher.plugins

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.droiddeck.launcher.R
import com.droiddeck.plugin.DownloadProvider
import com.droiddeck.plugin.DroidDeckPlugin
import com.droiddeck.plugin.PluginDescriptor
import com.droiddeck.plugin.PluginGate
import com.droiddeck.plugin.PluginPhase
import com.droiddeck.plugin.PluginStatus
import com.droiddeck.plugin.PluginTab
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What the active plugins have registered, replaced as a whole so a plugin's items appear and leave together. */
internal data class Live(
    val pages: Map<String, PageReg> = emptyMap(),
    val details: List<DetailReg> = emptyList(),
    val intercepts: Map<String, Owned<(String) -> Boolean>> = emptyMap(),
    val providers: Map<String, Owned<DownloadProvider>> = emptyMap(),
    val rows: Map<String, List<SettingRow>> = emptyMap(),
    val content: Map<String, List<@Composable () -> Unit>> = emptyMap(),
) {
    fun with(id: String, r: Registrations) = copy(
        pages = pages + r.pages.associateBy { it.route },
        details = details + r.details,
        intercepts = intercepts + r.intercepts.associate { (route, handler) -> route to Owned(id, handler) },
        providers = providers + r.providers.associate { (prefix, provider) -> prefix to Owned(id, provider) },
        rows = if (r.rows.isEmpty()) rows else rows + (id to r.rows.toList()),
        content = if (r.content.isEmpty()) content else content + (id to r.content.toList()),
    )

    fun without(id: String) = copy(
        pages = pages.filterValues { it.plugin != id },
        details = details.filter { it.plugin != id },
        intercepts = intercepts.filterValues { it.plugin != id },
        providers = providers.filterValues { it.plugin != id },
        rows = rows - id,
        content = content - id,
    )
}

internal class Owned<T>(val plugin: String, val item: T)

/** One bundled plugin as the registry tracks it. [rejected] is set when its descriptor can never start. */
internal class Slot(val descriptor: PluginDescriptor, val rejected: String?) {
    private val flow = MutableStateFlow(PluginStatus(PluginPhase.OFF))
    var status by mutableStateOf(flow.value)
        private set
    val updates: StateFlow<PluginStatus> = flow.asStateFlow()
    val lock = Mutex()
    var host: PluginHostImpl? = null
    var plugin: DroidDeckPlugin? = null
    var created = 0
    var retry = false
    var dismiss = false

    /** The saved on/off choice, observable in composition. */
    var choice by mutableStateOf(descriptor.enabledByDefault)

    fun set(next: PluginStatus) {
        flow.value = next
        status = next
    }
}

internal object PluginRegistry {
    private const val TAG = "PluginRegistry"
    private const val STARTING = "starting."
    private const val WAIT_POLL_MS = 250L

    private lateinit var app: Context
    private var dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
    private var scope = CoroutineScope(SupervisorJob() + dispatcher)

    var slots by mutableStateOf<List<Slot>>(emptyList())
        private set
    private var byId by mutableStateOf<Map<String, Slot>>(emptyMap())

    var live by mutableStateOf(Live())
        private set

    /** A route the launcher should open, set by [com.droiddeck.plugin.PluginNavigation.open]. */
    var openRequest by mutableStateOf<String?>(null)

    val installed: Boolean get() = slots.isNotEmpty()

    /** Validates [descriptors] and starts each enabled one. Call once, in the main process, before tabs or downloads load. */
    fun install(context: Context, descriptors: List<PluginDescriptor>, on: CoroutineDispatcher = Dispatchers.Main.immediate) {
        app = context.applicationContext
        dispatcher = on
        scope = CoroutineScope(SupervisorJob() + on)
        (app as? Application)?.let(HostEvents::watch)
        val seen = mutableSetOf<String>()
        val accepted = mutableListOf<PluginDescriptor>()
        slots = descriptors.map { d ->
            val problem = when {
                !seen.add(d.id) -> app.getString(R.string.plugins_error_duplicate, d.id)
                else -> PluginRoutes.conflict(d, accepted)?.let { app.getString(R.string.plugins_error_route, it) }
            }
            if (problem == null) accepted += d
            Slot(d, problem)
        }
        byId = slots.filter { it.rejected == null }.associateBy { it.descriptor.id }
        live = Live()
        for (slot in slots) {
            slot.choice = PluginGate.enabled(app, slot.descriptor.id, slot.descriptor.enabledByDefault)
            if (slot.rejected != null) { slot.set(PluginStatus(PluginPhase.ERROR, slot.rejected)); continue }
            if (prefs().getBoolean(STARTING + slot.descriptor.id, false)) {
                slot.set(PluginStatus(PluginPhase.ERROR, app.getString(R.string.plugins_error_crashed)))
                continue
            }
            request(slot)
        }
    }

    /**
     * Adds a plugin that appeared while the app runs, such as a newly installed add-on, and starts it if it is enabled.
     * Returns why it was refused, or null.
     */
    fun add(d: PluginDescriptor): String? {
        if (d.id in byId || slots.any { it.descriptor.id == d.id }) return app.getString(R.string.plugins_error_duplicate, d.id)
        PluginRoutes.conflict(d, descriptors)?.let { return app.getString(R.string.plugins_error_route, it) }
        val slot = Slot(d, null)
        slot.choice = PluginGate.enabled(app, d.id, d.enabledByDefault)
        slots = slots + slot
        byId = byId + (d.id to slot)
        request(slot)
        return null
    }

    /** Turns [id] off, waiting for its work as a turn-off does, and forgets it. */
    suspend fun remove(id: String) {
        val slot = slots.firstOrNull { it.descriptor.id == id } ?: return
        withContext(dispatcher) {
            slot.lock.withLock {
                if (slot.status.phase == PluginPhase.ACTIVE) stop(slot)
                slots = slots - slot
                byId = byId - id
            }
        }
    }

    /** Stops an active plugin that failed at run time and shows [reason]; the user can retry it. */
    fun fail(id: String, reason: String) {
        val slot = byId[id] ?: return
        scope.launch {
            slot.lock.withLock {
                if (slot.status.phase != PluginPhase.ACTIVE) return@withLock
                stop(slot)
                slot.set(PluginStatus(PluginPhase.ERROR, reason))
            }
        }
    }

    /** Stops every plugin and forgets the catalog; for tests that install their own descriptors. */
    internal fun uninstall() {
        scope.cancel()
        for (slot in slots) {
            slot.host?.let { it.close(); it.finish() }
            slot.host = null
            slot.plugin = null
        }
        slots = emptyList()
        byId = emptyMap()
        live = Live()
        openRequest = null
    }

    private fun prefs() = app.getSharedPreferences(PluginGate.PREFS, Context.MODE_PRIVATE)

    val descriptors: List<PluginDescriptor> get() = byId.values.map { it.descriptor }

    val tabs: List<PluginTab> get() = descriptors.flatMap { it.tabs }

    fun descriptor(id: String): PluginDescriptor? = byId[id]?.descriptor

    fun slot(id: String): Slot? = byId[id]

    /** The plugin that owns [route], whether it runs or not. */
    fun owner(route: String): PluginDescriptor? = byId.values.firstOrNull { it.descriptor.owns(route) }?.descriptor

    fun status(id: String): PluginStatus = byId[id]?.status ?: PluginStatus(PluginPhase.OFF)

    fun updates(id: String): StateFlow<PluginStatus>? = byId[id]?.updates

    fun isActive(id: String): Boolean = byId[id]?.status?.phase == PluginPhase.ACTIVE

    /** Whether [route] is drawn now: core routes always are, a plugin's only while that plugin is active. */
    fun routeLive(route: String): Boolean = owner(route)?.let { isActive(it.id) } ?: true

    fun enabled(id: String): Boolean {
        val d = byId[id]?.descriptor ?: return false
        return PluginGate.enabled(app, id, d.enabledByDefault)
    }

    fun setEnabled(id: String, on: Boolean) {
        val slot = byId[id] ?: return
        PluginGate.save(app, id, on)
        slot.choice = on
        if (on) slot.retry = true else slot.dismiss = true
        request(slot)
    }

    fun retry(id: String) {
        val slot = byId[id] ?: return
        prefs().edit().remove(STARTING + id).commit()
        slot.retry = true
        if (!enabled(id)) PluginGate.save(app, id, true)
        slot.choice = true
        request(slot)
    }

    fun page(route: String): PageReg? = live.pages[route]

    fun detail(route: String): DetailReg? = live.details.firstOrNull { route.startsWith(it.prefix) }

    fun intercept(route: String): Boolean = live.intercepts[route]?.item?.invoke(route) ?: false

    fun provider(origin: String): DownloadProvider? = live.providers[origin.substringBefore(':')]?.item

    /** The plugin whose download queue rows have [origin], whether it runs or not. */
    fun downloadOwner(origin: String): PluginDescriptor? = byId.values.firstOrNull { it.descriptor.ownsDownload(origin) }?.descriptor

    /** Whether the queue may start or resume a row with [origin]: no while the plugin that owns it is not active. */
    fun downloadAllowed(origin: String?): Boolean = origin == null || downloadOwner(origin)?.let { isActive(it.id) } ?: true

    /** The shared download queue as the registry sees it; tests replace it. */
    internal var queue: PluginQueue = AppQueue

    fun rows(id: String): List<SettingRow> = live.rows[id].orEmpty()

    fun content(id: String): List<@Composable () -> Unit> = live.content[id].orEmpty()

    /** Instances [id] has created since install; tests check that a disabled plugin never gets one. */
    internal fun created(id: String): Int = byId[id]?.created ?: 0

    private fun request(slot: Slot) {
        scope.launch { slot.lock.withLock { reconcile(slot) } }
    }

    private suspend fun reconcile(slot: Slot) {
        while (true) {
            val wanted = PluginGate.enabled(app, slot.descriptor.id, slot.descriptor.enabledByDefault)
            when (slot.status.phase) {
                PluginPhase.OFF -> if (wanted) start(slot) else return
                PluginPhase.ERROR -> when {
                    !wanted -> { if (slot.dismiss) slot.set(PluginStatus(PluginPhase.OFF)); slot.dismiss = false; return }
                    slot.retry -> { slot.retry = false; start(slot) }
                    else -> return
                }
                PluginPhase.ACTIVE -> if (!wanted) { slot.dismiss = false; stop(slot) } else return
                PluginPhase.STARTING, PluginPhase.STOPPING -> return
            }
            if (slot.status.phase == PluginPhase.ERROR) return
        }
    }

    private suspend fun start(slot: Slot) {
        val d = slot.descriptor
        slot.set(PluginStatus(PluginPhase.STARTING))
        prefs().edit().putBoolean(STARTING + d.id, true).commit()
        val host = PluginHostImpl(d, app, dispatcher, HostEvents) { route -> openRequest = route }
        val failure: String? = try {
            val plugin = d.create()
            slot.created++
            try {
                plugin.load(host)
                plugin.register(host)
                PluginRoutes.invalid(d, host.pending, live)?.also { runCatching { plugin.stop() } }
                    ?: run {
                        host.committed()
                        slot.host = host
                        slot.plugin = plugin
                        live = live.with(d.id, host.pending)
                        null
                    }
            } catch (e: Throwable) {
                if (e is VirtualMachineError) throw e
                Log.w(TAG, "${d.id} failed to register", e)
                runCatching { plugin.stop() }
                e.message ?: e.javaClass.simpleName
            }
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            Log.w(TAG, "${d.id} could not be created", e)
            e.message ?: e.javaClass.simpleName
        }
        prefs().edit().remove(STARTING + d.id).commit()
        if (failure != null) {
            host.close()
            host.finish()
            slot.set(PluginStatus(PluginPhase.ERROR, failure))
        } else {
            slot.set(PluginStatus(PluginPhase.ACTIVE))
            if (d.downloads.isNotEmpty()) queue.activated(app, d.downloads)
        }
    }

    private suspend fun stop(slot: Slot) {
        val host = slot.host ?: run { slot.set(PluginStatus(PluginPhase.OFF)); return }
        val plugin = slot.plugin
        val origins = slot.descriptor.downloads
        host.close()
        if (origins.isNotEmpty()) queue.pause(origins)
        while (true) {
            val downloading = origins.isNotEmpty() && queue.busy(origins)
            val waiting = host.work.running.value + listOfNotNull(R.string.plugins_waiting_download.takeIf { downloading })
            slot.set(PluginStatus(PluginPhase.STOPPING, waiting = waiting))
            if (waiting.isEmpty()) break
            if (downloading) delay(WAIT_POLL_MS) else withTimeoutOrNull(WAIT_POLL_MS) { host.work.awaitIdle() }
        }
        val failure = try {
            plugin?.stop()
            null
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            Log.w(TAG, "${slot.descriptor.id} failed to stop", e)
            e
        }
        val cleanup = host.finish()
        live = live.without(slot.descriptor.id)
        slot.host = null
        slot.plugin = null
        val error = failure ?: cleanup
        slot.set(if (error == null) PluginStatus(PluginPhase.OFF) else PluginStatus(PluginPhase.ERROR, error.message ?: error.javaClass.simpleName))
    }
}
