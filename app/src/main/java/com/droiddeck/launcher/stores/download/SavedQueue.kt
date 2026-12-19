package com.droiddeck.launcher.stores.download

import android.content.Context
import android.util.Log
import com.droiddeck.launcher.stores.CatalogItem
import com.droiddeck.launcher.stores.Store
import com.droiddeck.launcher.stores.StoresState
import com.droiddeck.launcher.stores.xbox.XboxInstallReceipt
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future

object SavedQueue {
    private const val TAG = "StoreDownloads"
    private const val FILE = "store-queue.json"

    private class Wanted(val item: CatalogItem?, val root: File?, val xboxAttempt: XboxInstallReceipt.Attempt?, val job: JSONObject? = null)
    internal class Restored(
        val key: String, val item: CatalogItem?, val root: File?, val paused: Boolean, val xboxStarted: Boolean, val job: JSONObject?,
        val origin: String? = null,
    )

    private val wanted = HashMap<String, Wanted>()
    private val unrestored = LinkedHashMap<String, JSONObject>()
    // Saved jobs whose plugin was not active when the queue was restored; main thread only.
    private val waiting = LinkedHashMap<String, Restored>()
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "store-queue-save") }
    @Volatile private var app: Context? = null
    private var restored = false

    private fun key(item: CatalogItem) = "${item.store.id}:${item.id}"

    fun remember(context: Context, item: CatalogItem, root: File?) = remember(context, item, root, null)

    @Synchronized
    internal fun remember(context: Context, item: CatalogItem, root: File?, xboxAttempt: XboxInstallReceipt.Attempt?) {
        app = context.applicationContext
        wanted[key(item)] = Wanted(item, root, xboxAttempt)
        unrestored.remove(key(item))
    }

    @Synchronized
    internal fun rememberJob(context: Context, key: String, job: JSONObject) {
        app = context.applicationContext
        wanted[key] = Wanted(null, null, null, job)
        unrestored.remove(key)
    }

    internal fun save(entries: List<DownloadEntry>): Future<Boolean>? {
        val context = app ?: return null
        val (rows, held) = synchronized(this) {
            entries.filter { it.isActive }.mapNotNull { e -> wanted[e.key]?.let { e to it } } to unrestored.values.toList()
        }
        val out = JSONArray()
        for ((e, w) in rows) out.put(JSONObject().apply {
            put("paused", e.state == DownloadState.PAUSED)
            if (w.job != null) {
                put("key", e.key)
                put("job", w.job)
                e.origin?.let { put("origin", it) }
            } else {
                put("root", w.root?.absolutePath ?: "")
                put("item", itemJson(w.item!!))
                if (w.xboxAttempt?.started == true) put("xboxStarted", true)
            }
        })
        held.forEach(out::put)
        return writer.submit(Callable {
            runCatching {
                val f = File(context.filesDir, FILE)
                val tmp = File(context.filesDir, "$FILE.tmp")
                tmp.writeText(out.toString())
                java.nio.file.Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }.onFailure { Log.w(TAG, "could not save the queue", it) }.isSuccess
        })
    }

    fun restore(context: Context) {
        synchronized(this) { if (restored) return; restored = true }
        val app = context.applicationContext
        val rows = runCatching { JSONArray(File(app.filesDir, FILE).readText()) }.getOrNull()
        this.app = app
        rows ?: return
        Thread({
            val back = (0 until rows.length()).mapNotNull { i -> runCatching { rows.getJSONObject(i).let { it to rowOf(it) } }.getOrNull() }
            if (back.isEmpty()) return@Thread
            restoreRows(app, back)
        }, "store-queue-restore").start()
    }

    internal fun restoreRows(app: Context, rows: List<Pair<JSONObject, Restored>>) {
        this.app = app
        hold(rows)
        StoresState.post { for ((_, row) in rows) if (runCatching { restoreRow(app, row) }.getOrDefault(true)) settle(row.key) }
    }

    @Synchronized
    internal fun hold(rows: List<Pair<JSONObject, Restored>>) {
        for ((raw, row) in rows) if (row.key !in wanted) unrestored.putIfAbsent(row.key, raw)
    }

    @Synchronized
    internal fun settle(key: String) { unrestored.remove(key) }

    /**
     * Queues the saved jobs of [origins] that waited for their plugin, each at most once, paused when the user had
     * paused them.
     */
    fun resumeHeld(context: Context, origins: List<String>) {
        val app = context.applicationContext
        StoresState.post {
            val rows = waiting.values.filter { it.origin?.substringBefore(':') in origins }
            for (row in rows) {
                waiting.remove(row.key)
                if (runCatching { restoreRow(app, row) }.getOrDefault(true)) settle(row.key)
            }
        }
    }

    // False while the plugin that owns a saved job is off: the row stays held and is saved again with the queue.
    private fun restoreRow(app: Context, row: Restored): Boolean {
        if (DownloadQueue.entry(row.key) != null) return true
        val job = row.job
        if (job != null) {
            val provider = row.origin?.let(com.droiddeck.launcher.plugins.PluginRegistry::provider)
            if (provider == null) {
                waiting[row.key] = row
                return false
            }
            if (row.paused) DownloadQueue.holdPaused(row.key)
            val resumed = runCatching { provider.resume(job.toString()) }
                .onFailure { Log.w(TAG, "could not restore ${row.key}", it) }.getOrDefault(false)
            if (!resumed) DownloadQueue.dropHeld(row.key)
            return true
        }
        if (row.paused) DownloadQueue.holdPaused(row.key)
        val item = row.item ?: return true
        if (item.store == Store.GOG && item.extra.containsKey(com.droiddeck.launcher.stores.gog.GogMaintenance.OPERATION)) {
            Thread({
                runCatching { com.droiddeck.launcher.stores.gog.GogMaintenance.restore(app, item) }
                    .onFailure { DownloadQueue.recordFailed(app, DownloadEntry(item.store, item.id, item.title), it.message ?: "GOG recovery failed") }
            }, "gog-restore").start()
        } else StoresState.install(app, item, row.root, xboxStarted = row.xboxStarted)
        return true
    }

    internal fun rowOf(o: JSONObject): Restored {
        o.optJSONObject("job")?.let {
            val key = o.getString("key")
            // Jobs saved before rows kept their origin name it as the first part of their id (recomps-store-<port>).
            val origin = o.optString("origin").ifEmpty { key.substringAfter(':').substringBefore('-') + ":" }
            return Restored(key, null, null, o.optBoolean("paused"), false, it, origin)
        }
        val item = itemOf(o.getJSONObject("item"))
        return Restored(key(item), item, o.optString("root").takeIf { it.isNotEmpty() }?.let(::File), o.optBoolean("paused"), o.optBoolean("xboxStarted"), null)
    }

    internal fun itemJson(i: CatalogItem) = JSONObject().apply {
        put("store", i.store.id); put("id", i.id); put("title", i.title)
        put("image", i.imageUrl ?: ""); put("tall", i.tallImageUrl ?: "")
        i.logoUrl?.let { put("logo", it) }
        put("tags", i.tags); put("developer", i.developer); put("description", i.description)
        put("size", i.sizeBytes); put("owned", i.owned); put("subscription", i.subscription); put("free", i.isFree)
        put("extra", JSONObject(i.extra))
    }

    internal fun itemOf(o: JSONObject): CatalogItem {
        val extra = o.optJSONObject("extra")
        return CatalogItem(
            store = Store.byId(o.getString("store")) ?: error("unknown store"),
            id = o.getString("id"), title = o.getString("title"),
            imageUrl = o.optString("image").ifEmpty { null }, tallImageUrl = o.optString("tall").ifEmpty { null },
            tags = o.optString("tags"), developer = o.optString("developer"), description = o.optString("description"),
            owned = o.optBoolean("owned", true), subscription = o.optBoolean("subscription"), isFree = o.optBoolean("free"), sizeBytes = o.optLong("size"),
            extra = extra?.keys()?.asSequence()?.associateWith { extra.getString(it) } ?: emptyMap(),
            logoUrl = o.optString("logo").ifEmpty { null },
        )
    }
}
