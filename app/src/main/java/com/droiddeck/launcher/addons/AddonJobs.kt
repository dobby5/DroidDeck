package com.droiddeck.launcher.addons

import android.content.Context
import com.droiddeck.addons.runtime.AddonContext
import com.droiddeck.addons.runtime.text
import com.droiddeck.addons.script.ScriptError
import com.droiddeck.launcher.stores.Store
import com.droiddeck.launcher.stores.download.DownloadEntry
import com.droiddeck.launcher.stores.download.DownloadQueue
import com.droiddeck.launcher.stores.download.DownloadStage
import com.droiddeck.launcher.stores.download.DownloadState
import com.droiddeck.launcher.stores.download.DownloadVerb
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Work an add-on puts in the shared Downloads queue: rows `addon.<id>.<key>` with the origin `<id>:<key>`. */
internal object AddonJobs {
    private val KEY = Regex("[A-Za-z0-9_.-]{1,64}")

    /** What a job leaves: the path the Downloads row shows, and the value its Promise resolves with. */
    class Done(val path: String, val value: Any?)

    class Row(val key: String, val label: String, val cover: String?, val size: Long)

    /** A running job: [stopped] once the row is cancelled or paused; [onCancel] passes the cancel to a store job. */
    class Run(val handle: DownloadQueue.JobHandle, val stop: AtomicBoolean) {
        @Volatile var onCancel: ((deleteFiles: Boolean) -> Unit)? = null
        val stopped get() = stop.get() || handle.isCancelled
    }

    fun key(raw: String) = raw.takeIf(KEY::matches) ?: throw ScriptError("a job key is 1–64 letters, digits, '.', '_' or '-'")

    fun row(raw: Map<String, Any?>, call: String): Row {
        val key = key(raw.text("key") ?: throw ScriptError("$call needs a 'key'"))
        val size = (raw["size"] as? Number)?.toLong()?.coerceAtLeast(0) ?: 0L
        val cover = raw.text("cover")?.takeIf { it.startsWith("https://") }
        return Row(key, (raw.text("label") ?: key).take(120), cover, size)
    }

    fun entry(addon: AddonContext, key: String): DownloadEntry? = DownloadQueue.entry("${Store.STEAM.id}:addon.${addon.id}.$key")

    /**
     * Queues [work] as a row of [addon]. The Promise settles when the row ends: installed, failed or cancelled. A paused
     * row keeps it open, and [work] runs again from the start when the row resumes.
     */
    fun enqueue(
        context: Context, addon: AddonContext, row: Row, verb: DownloadVerb, result: (Result<Any?>) -> Unit,
        work: (Run) -> Done?,
    ) {
        val entry = DownloadEntry(
            store = Store.STEAM, id = "addon.${addon.id}.${row.key}", name = row.label, cover = row.cover,
            bytesTotal = row.size, origin = "${addon.id}:${row.key}", verb = verb,
        )
        if (DownloadQueue.isActive(entry.key)) throw ScriptError("a job with the key '${row.key}' is already queued")
        val once = AtomicBoolean()
        val value = AtomicReference<Any?>()
        val since = System.currentTimeMillis()
        lateinit var watcher: (List<DownloadEntry>) -> Unit
        fun answer(r: Result<Any?>) {
            DownloadQueue.unwatch(watcher)
            if (once.compareAndSet(false, true)) result(r)
        }
        watcher = { list ->
            list.firstOrNull { it.key == entry.key && it.startedAt >= since }?.let { e ->
                when (e.state) {
                    DownloadState.INSTALLED -> answer(Result.success(value.get()))
                    DownloadState.FAILED -> answer(Result.failure(ScriptError(e.error ?: "the job failed")))
                    DownloadState.CANCELLED -> answer(Result.failure(ScriptError("cancelled")))
                    else -> {}
                }
            }
        }
        DownloadQueue.watch(watcher)
        addon.onStop { DownloadQueue.unwatch(watcher) }
        DownloadQueue.enqueue(context, entry) {
            object : DownloadQueue.DownloadJob {
                private val stop = AtomicBoolean(false)
                @Volatile private var current: Run? = null

                override fun run(handle: DownloadQueue.JobHandle): String? {
                    handle.interruptible(true)
                    handle.stage(DownloadStage.DOWNLOAD)
                    val done = work(Run(handle, stop).also { current = it }) ?: return null
                    value.set(done.value)
                    return done.path
                }

                override fun cancel(deleteFiles: Boolean) {
                    stop.set(true)
                    current?.onCancel?.invoke(deleteFiles)
                }
            }
        }
        if (!DownloadQueue.isActive(entry.key) && !once.get()) answer(Result.failure(ScriptError("the Downloads queue did not take the job")))
    }

    private val busy = mutableListOf<String>()

    private fun folderKey(f: File) = FolderGrants.canonical(f).trimEnd(File.separatorChar) + File.separator

    /**
     * Runs [block] while it holds [folders]. A job whose folder is one another job holds, or inside or around one, fails
     * with [message] rather than write the same files at once; a copy holds what it reads as well as what it writes.
     */
    fun <T> holding(folders: List<File>, message: String, block: () -> T): T {
        val keys = folders.map(::folderKey).distinct()
        synchronized(busy) {
            if (keys.any { k -> busy.any { it.startsWith(k) || k.startsWith(it) } }) throw IOException(message)
            busy += keys
        }
        try {
            return block()
        } finally {
            synchronized(busy) { keys.forEach { busy.remove(it) } }
        }
    }

    fun status(e: DownloadEntry): Map<String, Any?> = mapOf(
        "state" to e.state.name.lowercase(),
        "stage" to e.stage.name.lowercase(),
        "done" to e.bytesDone,
        "total" to e.bytesTotal,
        "position" to e.queuePosition,
        "speed" to e.speedBps,
        "eta" to e.etaSeconds,
        "stoppable" to e.interruptible,
        "error" to e.error,
    )
}
