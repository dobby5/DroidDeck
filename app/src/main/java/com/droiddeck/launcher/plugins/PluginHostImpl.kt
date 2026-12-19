package com.droiddeck.launcher.plugins

import com.droiddeck.plugin.PluginText
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import com.droiddeck.plugin.DownloadProvider
import com.droiddeck.plugin.PluginDescriptor
import com.droiddeck.plugin.PluginDownloads
import com.droiddeck.plugin.PluginEvents
import com.droiddeck.plugin.PluginHost
import com.droiddeck.plugin.PluginNavigation
import com.droiddeck.plugin.PluginSettings
import com.droiddeck.plugin.PluginValue
import com.droiddeck.plugin.PluginWork
import com.droiddeck.plugin.WorkTicket
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

internal class PageReg(
    val plugin: String, val route: String, val badge: () -> Boolean, val count: () -> Int, val padded: Boolean,
    val content: @Composable (Modifier) -> Unit,
)

internal class DetailReg(
    val plugin: String, val prefix: String, val parent: String, val back: (String) -> String, val padded: Boolean,
    val content: @Composable (String, Modifier) -> Unit,
)

internal sealed class SettingRow(val key: String, val title: PluginText, val summary: PluginText?) {
    class Text(key: String, title: PluginText, summary: PluginText?, val value: PluginValue<String>) : SettingRow(key, title, summary)
    class Toggle(key: String, title: PluginText, summary: PluginText?, val value: PluginValue<Boolean>) : SettingRow(key, title, summary)
    class Number(key: String, title: PluginText, summary: PluginText?, val value: PluginValue<Double>, val min: Double?, val max: Double?) : SettingRow(key, title, summary)
    class Choice(key: String, title: PluginText, summary: PluginText?, val value: PluginValue<Any?>, val options: List<Pair<Any, PluginText>>) : SettingRow(key, title, summary)
}

/** What one plugin instance registered; the registry shows all of it at once or none of it. */
internal class Registrations {
    val pages = mutableListOf<PageReg>()
    val details = mutableListOf<DetailReg>()
    val intercepts = mutableListOf<Pair<String, (String) -> Boolean>>()
    val providers = mutableListOf<Pair<String, DownloadProvider>>()
    val rows = mutableListOf<SettingRow>()
    val content = mutableListOf<@Composable () -> Unit>()
}

internal class WorkTracker : PluginWork {
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val open = LinkedHashMap<Int, Int>()
    private val labels = MutableStateFlow<List<Int>>(emptyList())
    private var next = 0
    private var closed = false

    val running: StateFlow<List<Int>> get() = labels

    @Synchronized override fun begin(@StringRes label: Int): WorkTicket? {
        if (closed) return null
        val id = next++
        open[id] = label
        labels.value = open.values.toList()
        return object : WorkTicket {
            private val done = AtomicBoolean()
            override fun end() { if (done.compareAndSet(false, true)) release(id) }
        }
    }

    // Publishing from the main looper keeps a turn-off that waits on [labels] from resuming inside the caller's end().
    private fun release(id: Int) {
        synchronized(this) { open.remove(id) }
        main.post { labels.value = synchronized(this) { open.values.toList() } }
    }

    @Synchronized fun close() { closed = true }

    suspend fun awaitIdle() { labels.first { it.isEmpty() } }
}

internal class PluginHostImpl(
    private val descriptor: PluginDescriptor,
    override val context: Context,
    dispatcher: CoroutineDispatcher,
    override val events: PluginEvents,
    private val navigator: (String) -> Unit,
) : PluginHost {
    override val id: String = descriptor.id
    override val scope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineExceptionHandler { _, e -> Log.w(TAG, "plugin $id failed in its scope", e) })
    override val work = WorkTracker()
    val pending = Registrations()
    private val cleanups = ArrayDeque<() -> Unit>()
    private val prefs: SharedPreferences = context.getSharedPreferences("plugin.$id", Context.MODE_PRIVATE)
    @Volatile private var closing = false
    @Volatile private var registering = true
    @Volatile private var finished = false

    override val active: Boolean get() = !closing

    fun committed() { registering = false }

    fun close() {
        closing = true
        work.close()
    }

    /** Runs the [onStop] actions and cancels [scope]; returns the first failure. */
    fun finish(): Throwable? {
        finished = true
        var first: Throwable? = null
        while (true) {
            val cleanup = synchronized(cleanups) { cleanups.removeLastOrNull() } ?: break
            runCatching(cleanup).onFailure { if (first == null) first = it; Log.w(TAG, "cleanup of $id failed", it) }
        }
        scope.cancel()
        return first
    }

    private fun add(what: String, block: Registrations.() -> Unit) {
        if (!registering || closing) {
            Log.w(TAG, "$id registered $what after register() returned; ignored")
            return
        }
        pending.block()
    }

    /** A host-drawn setting row an add-on declared. */
    fun row(row: SettingRow) = add("setting ${row.key}") { rows += row }

    override fun dataDir(): File = File(context.filesDir, "plugins/$id").apply { mkdirs() }

    override fun onStop(cleanup: () -> Unit) {
        if (finished) runCatching(cleanup) else synchronized(cleanups) { cleanups.addLast(cleanup) }
    }

    override fun onCrash(cleanup: () -> Unit) {
        if (finished) return
        onStop(com.droiddeck.launcher.session.CrashHandler.onCrash(cleanup))
    }

    private inner class StoredValue<T>(private val key: String, initial: T, private val write: SharedPreferences.Editor.(String, T) -> Unit) : PluginValue<T> {
        private val state = mutableStateOf(initial)
        override var value: T
            get() = state.value
            set(v) {
                if (closing) return
                state.value = v
                prefs.edit().apply { write(key, v) }.apply()
            }
    }

    override val settings = object : PluginSettings {
        override fun text(key: String, default: String): PluginValue<String> =
            StoredValue(key, prefs.getString(key, default) ?: default) { k, v -> putString(k, v) }

        override fun integer(key: String, default: Int): PluginValue<Int> =
            StoredValue(key, prefs.getInt(key, default)) { k, v -> putInt(k, v) }

        override fun flag(key: String, default: Boolean): PluginValue<Boolean> =
            StoredValue(key, prefs.getBoolean(key, default)) { k, v -> putBoolean(k, v) }

        override fun field(key: String, title: Int, value: PluginValue<String>, summary: Int) =
            add("setting $key") { rows += SettingRow.Text(key, PluginText.Resource(title), summary.takeIf { it != 0 }?.let { PluginText.Resource(it) }, value) }

        override fun toggle(key: String, title: Int, value: PluginValue<Boolean>, summary: Int) =
            add("setting $key") { rows += SettingRow.Toggle(key, PluginText.Resource(title), summary.takeIf { it != 0 }?.let { PluginText.Resource(it) }, value) }

        override fun content(content: @Composable () -> Unit) = add("settings content") { this.content += content }
    }

    override val navigation = object : PluginNavigation {
        override fun page(route: String, badge: () -> Boolean, count: () -> Int, padded: Boolean, content: @Composable (Modifier) -> Unit) =
            add("page $route") { pages += PageReg(id, route, badge, count, padded, content) }

        override fun detail(prefix: String, parent: String, back: (String) -> String, padded: Boolean, content: @Composable (String, Modifier) -> Unit) =
            add("detail $prefix") { details += DetailReg(id, prefix, parent, back, padded, content) }

        override fun intercept(route: String, handler: (String) -> Boolean) =
            add("intercept $route") { intercepts += route to handler }

        override fun open(route: String) { if (!closing) navigator(route) }
    }

    override val downloads = object : PluginDownloads {
        override fun provider(origin: String, provider: DownloadProvider) =
            add("download provider $origin") { providers += origin to provider }
    }

    private companion object {
        const val TAG = "PluginHost"
    }
}
