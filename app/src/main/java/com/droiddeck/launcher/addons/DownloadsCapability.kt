package com.droiddeck.launcher.addons

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import com.droiddeck.addons.runtime.AddonContext
import com.droiddeck.addons.runtime.Capability
import com.droiddeck.addons.runtime.HostCall
import com.droiddeck.addons.runtime.objectArg
import com.droiddeck.addons.runtime.stringArg
import com.droiddeck.addons.runtime.text
import com.droiddeck.addons.script.ScriptError
import com.droiddeck.launcher.core.Downloader
import com.droiddeck.launcher.stores.Store
import com.droiddeck.launcher.stores.download.DownloadEntry
import com.droiddeck.launcher.stores.download.DownloadQueue
import com.droiddeck.launcher.stores.download.DownloadStage
import com.droiddeck.launcher.stores.download.DownloadState
import com.droiddeck.launcher.stores.download.DownloadVerb
import com.droiddeck.launcher.update.ApkSessions
import com.droiddeck.launcher.update.SelfInstaller
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipFile

/**
 * `app.downloads`, permission `downloads`: APK installs and file downloads as rows of the Downloads tab, with its
 * progress, notification and cancel button. URLs must be https on a host the manifest lists under `network.hosts`.
 * Rows of an add-on carry the origin `<id>:<key>` and open the add-on's first page.
 */
internal class DownloadsCapability(
    private val context: Context,
    private val download: (url: String, target: File, resume: Boolean, sha256: String?, cancelled: () -> Boolean, progress: (Float) -> Unit) -> Boolean =
        { url, target, resume, sha, cancelled, progress -> Downloader.downloadFile(url, target, resume, sha, { cancelled() }) { progress(it) } },
) : Capability {
    override val name = "downloads"
    override val events = setOf("changed")

    override fun functions(addon: AddonContext): Map<String, HostCall> {
        val prefix = "addon.${addon.id}."
        val last = ConcurrentHashMap<String, Map<String, Any?>>()
        val watcher: (List<DownloadEntry>) -> Unit = { list ->
            val mine = list.filter { it.store == Store.STEAM && it.id.startsWith(prefix) }.associate { it.id.removePrefix(prefix) to status(it) }
            for ((k, v) in mine) if (last.put(k, v) != v) addon.deliver("downloads.changed", v + ("key" to k))
            last.keys.retainAll(mine.keys)
        }
        DownloadQueue.watch(watcher)
        addon.onStop { DownloadQueue.unwatch(watcher) }

        fun row(key: String) = DownloadQueue.entry("${Store.STEAM.id}:$prefix$key")

        return mapOf(
            "installApk" to HostCall.Later { args, result ->
                addon.require("downloads")
                addon.require("packages.install")
                val spec = Spec.of(addon, args.objectArg(0, "downloads.installApk"), "downloads.installApk")
                val zip = (spec.raw["zip"] as? Map<*, *>)?.let { z ->
                    ZipPick((z["entry"] as? String)?.let(::Regex), z["path"] as? String, (z["sha256"] as? String)?.lowercase())
                }
                val expect = spec.raw["expect"] as? Map<*, *>
                val pkg = (expect?.get("package") as? String)?.let(PackagesCapability::packageName)
                val signers = (expect?.get("signers") as? List<*>).orEmpty().map { (it as? String)?.lowercase() ?: throw ScriptError("expect.signers holds SHA-256 digests") }.toSet()
                if (!SelfInstaller.canInstall(context)) throw ScriptError("downloads.installApk: DroidDeck may not install apps yet; call app.packages.allowInstalls()")
                enqueue(addon, spec, DownloadVerb.INSTALL, result) { handle, stop -> installApk(spec, zip, pkg, signers, handle, stop) }
            },
            "fetch" to HostCall.Later { args, result ->
                addon.require("downloads")
                val spec = Spec.of(addon, args.objectArg(0, "downloads.fetch"), "downloads.fetch")
                val target = addon.files.resolve(spec.raw.text("to") ?: throw ScriptError("downloads.fetch needs 'to', a path in the add-on's files"))
                enqueue(addon, spec, DownloadVerb.FETCH, result) { handle, stop ->
                    target.parentFile?.mkdirs()
                    val part = File(target.path + ".part")
                    val ok = download(spec.url, part, true, spec.sha256, { stop.get() || handle.isCancelled }) { f -> progress(handle, spec, f) }
                    if (stop.get() || handle.isCancelled) return@enqueue null
                    if (!ok) throw IOException("the download failed")
                    if (addon.files.usage() > MAX_FETCH_BYTES) { part.delete(); throw IOException("the add-on's files would exceed ${MAX_FETCH_BYTES shr 20} MiB") }
                    if (!part.renameTo(target)) { target.delete(); if (!part.renameTo(target)) throw IOException("the file could not be saved") }
                    Done(target.path, mapOf("path" to target.relativeTo(addon.files.root).invariantSeparatorsPath, "size" to target.length()))
                }
            },
            "status" to HostCall.Now { args -> row(key(args.stringArg(0, "downloads.status")))?.let(::status) },
            "list" to HostCall.Now {
                DownloadQueue.entries().filter { it.store == Store.STEAM && it.id.startsWith(prefix) }.map { status(it) + ("key" to it.id.removePrefix(prefix)) }
            },
            "cancel" to HostCall.Now { args ->
                val e = row(key(args.stringArg(0, "downloads.cancel"))) ?: return@Now false
                DownloadQueue.cancel(context, e.key)
                true
            },
        )
    }

    private class ZipPick(val entry: Regex?, val path: String?, val sha256: String?)

    private class Spec(val key: String, val label: String, val url: String, val sha256: String?, val size: Long, val cover: String?, val raw: Map<String, Any?>) {
        companion object {
            fun of(addon: AddonContext, raw: Map<String, Any?>, call: String): Spec {
                val key = key(raw.text("key") ?: throw ScriptError("$call needs a 'key'"))
                val url = raw.text("url") ?: throw ScriptError("$call needs a 'url'")
                val host = runCatching { URI(url) }.getOrNull()?.takeIf { it.scheme == "https" }?.host ?: throw ScriptError("$call: only https URLs are allowed")
                addon.require("network")
                if (!addon.manifest.allowsHost(host)) throw ScriptError("$call: the host $host is not listed under network.hosts")
                val sha = raw.text("sha256")?.lowercase()?.also { if (!SHA256.matches(it)) throw ScriptError("$call: sha256 must be 64 hex digits") }
                val size = (raw["size"] as? Number)?.toLong()?.coerceAtLeast(0) ?: 0L
                val cover = raw.text("cover")?.takeIf { it.startsWith("https://") }
                return Spec(key, (raw.text("label") ?: key).take(120), url, sha, size, cover, raw)
            }
        }
    }

    /** What a job leaves: the path the Downloads row shows, and the value its Promise resolves with. */
    private class Done(val path: String, val value: Any?)

    /**
     * Queues [work] as a row of [addon]. The Promise settles when the row ends: installed, failed or cancelled. A paused
     * row keeps it open, and [work] runs again from the start when the row resumes.
     */
    private fun enqueue(
        addon: AddonContext, spec: Spec, verb: DownloadVerb, result: (Result<Any?>) -> Unit,
        work: (DownloadQueue.JobHandle, AtomicBoolean) -> Done?,
    ) {
        val entry = DownloadEntry(
            store = Store.STEAM, id = "addon.${addon.id}.${spec.key}", name = spec.label, cover = spec.cover,
            bytesTotal = spec.size, origin = "${addon.id}:${spec.key}", verb = verb,
        )
        if (DownloadQueue.isActive(entry.key)) throw ScriptError("a download with the key '${spec.key}' is already queued")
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
                    DownloadState.FAILED -> answer(Result.failure(ScriptError(e.error ?: "the download failed")))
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

                override fun run(handle: DownloadQueue.JobHandle): String? {
                    handle.interruptible(true)
                    handle.stage(DownloadStage.DOWNLOAD)
                    val done = work(handle, stop) ?: return null
                    value.set(done.value)
                    return done.path
                }

                override fun cancel(deleteFiles: Boolean) { stop.set(true) }
            }
        }
        if (!DownloadQueue.isActive(entry.key) && !once.get()) answer(Result.failure(ScriptError("the Downloads queue did not take the job")))
    }

    private fun progress(handle: DownloadQueue.JobHandle, spec: Spec, f: Float) {
        if (f < 0) return
        if (spec.size > 0) handle.progress((f * spec.size).toLong(), spec.size) else handle.stageProgress((f * 1000).toLong(), 1000)
    }

    @Suppress("DEPRECATION")
    private fun installApk(spec: Spec, zip: ZipPick?, pkg: String?, signers: Set<String>, handle: DownloadQueue.JobHandle, stop: AtomicBoolean): Done? {
        val dir = File(context.cacheDir, "addon-apk-${System.nanoTime()}").apply { mkdirs() }
        try {
            val file = File(dir, if (zip != null) "release.zip" else "app.apk")
            val ok = download(spec.url, file, false, spec.sha256, { stop.get() || handle.isCancelled }) { f -> progress(handle, spec, f) }
            if (stop.get() || handle.isCancelled) return null
            if (!ok) throw IOException("the download failed")
            handle.stage(DownloadStage.INSTALL)
            val apk = if (zip != null) unzip(file, zip, File(dir, "app.apk")) else file
            val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
            val info = context.packageManager.getPackageArchiveInfo(apk.path, flags) ?: throw IOException("the file is not an app Android can read")
            val name = info.packageName
            if (name == context.packageName) throw IOException("an add-on cannot install DroidDeck")
            if (pkg != null && name != pkg) throw IOException("the app is $name, not $pkg")
            if (signers.isNotEmpty() && SelfInstaller.archiveSignerDigests(info).none { it.lowercase() in signers }) throw IOException("the app is not signed by a listed key")
            val abis = runCatching { ZipFile(apk).use { z -> z.entries().asSequence().map { it.name }.filter { it.startsWith("lib/") }.mapNotNull { it.split('/').getOrNull(1) }.toSet() } }.getOrDefault(emptySet())
            if (abis.isNotEmpty() && abis.none { it in Build.SUPPORTED_ABIS }) throw IOException("the app has no code for this device (${abis.sorted().joinToString()})")
            if (stop.get() || handle.isCancelled) return null
            handle.interruptible(false)
            var session = -1
            SelfInstaller.install(context, apk, name, AddonInstallReceiver.ACTION) { id -> session = id; AddonInstallReceiver.sessions[id] = name }
            handle.stage(DownloadStage.INSTALL, context.getString(com.droiddeck.launcher.R.string.ports_waiting_android))
            val answer = ApkSessions.await(session, 15 * 60_000L) { stop.get() || handle.isCancelled }
            if (answer == null) {
                AddonInstallReceiver.sessions.remove(session)
                ApkSessions.abandon(context, session)
                if (stop.get() || handle.isCancelled) return null
                throw IOException("Android did not answer the install")
            }
            if (answer.status != PackageInstaller.STATUS_SUCCESS) throw IOException(answer.message ?: "the install failed")
            val installed = context.packageManager.getPackageInfo(name, 0)
            return Done(name, mapOf("package" to name, "versionName" to installed.versionName, "versionCode" to PackagesCapability.versionCode(installed)))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun unzip(zip: File, pick: ZipPick, out: File): File {
        ZipFile(zip).use { z ->
            val apks = z.entries().asSequence().filter { !it.isDirectory && it.name.endsWith(".apk", ignoreCase = true) }.toList()
            val e = when {
                pick.path != null -> z.getEntry(pick.path)
                pick.entry != null -> apks.firstOrNull { pick.entry.containsMatchIn(it.name.substringAfterLast('/')) }
                else -> apks.firstOrNull()
            } ?: throw IOException("the archive holds no matching app")
            z.getInputStream(e).use { input -> out.outputStream().use { input.copyTo(it) } }
        }
        if (pick.sha256 != null && pick.sha256 != PackagesCapability.sha256(out)) throw IOException("the app in the archive is not the one listed")
        return out
    }

    companion object {
        private val SHA256 = Regex("[0-9a-f]{64}")
        private val KEY = Regex("[A-Za-z0-9_.-]{1,64}")
        private const val MAX_FETCH_BYTES = 1L shl 30

        private fun key(raw: String) = raw.takeIf(KEY::matches) ?: throw ScriptError("a download key is 1–64 letters, digits, '.', '_' or '-'")

        fun status(e: DownloadEntry): Map<String, Any?> = mapOf(
            "state" to e.state.name.lowercase(),
            "stage" to e.stage.name.lowercase(),
            "done" to e.bytesDone,
            "total" to e.bytesTotal,
            "position" to e.queuePosition,
            "error" to e.error,
        )
    }
}

/** Install results of add-on APK sessions; not exported, so only DroidDeck's own PendingIntents reach it. */
class AddonInstallReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val session = ApkSessions.session(intent)
        val status = ApkSessions.status(intent)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            if (sessions.containsKey(session)) ApkSessions.confirm(context.applicationContext, intent)
            return
        }
        if (sessions.remove(session) == null) return
        ApkSessions.finish(context.applicationContext, session, status, ApkSessions.message(intent))
    }

    companion object {
        const val ACTION = "com.droiddeck.launcher.addons.INSTALL_STATUS"
        internal val sessions = ConcurrentHashMap<Int, String>()
    }
}
