package com.droiddeck.launcher.emulators

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.droiddeck.launcher.R
import com.droiddeck.launcher.core.Downloader
import com.droiddeck.launcher.ports.PortApk
import com.droiddeck.launcher.stores.Store
import com.droiddeck.launcher.stores.StoresState
import com.droiddeck.launcher.stores.download.DownloadEntry
import com.droiddeck.launcher.stores.download.DownloadQueue
import com.droiddeck.launcher.stores.download.DownloadStage
import com.droiddeck.launcher.update.SelfInstaller
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Installs an Android emulator from its project's own download, through the Downloads queue, so the download page
 * shows it with progress and a cancel button. The APK must be one of the catalog's packages, signed with a key the
 * catalog lists.
 */
object AndroidEmulatorInstaller {
    const val ACTION_STATUS = "com.droiddeck.launcher.emulators.INSTALL_STATUS"
    const val ORIGIN = "emulators"

    private class Pending(val appId: String, val pkg: String, val release: EmulatorReleases.Release, val pin: Boolean)
    class Result(val status: Int, val message: String?)

    private val sessions = ConcurrentHashMap<Int, Pending>()
    private val results = ConcurrentHashMap<Int, Result>()
    private val waiting = ConcurrentHashMap<Int, CountDownLatch>()
    private val main = Handler(Looper.getMainLooper())

    @Volatile var onChanged: (() -> Unit)? = null

    fun jobId(appId: String) = "emulator-apk-$appId"

    fun origin(appId: String) = "$ORIGIN:$appId"

    fun entry(appId: String): DownloadEntry? = StoresState.download("${Store.STEAM.id}:${jobId(appId)}")

    fun active(appId: String): DownloadEntry? = entry(appId)?.takeIf { it.isActive }

    fun cancel(context: Context, appId: String) {
        entry(appId)?.let { DownloadQueue.cancel(context.applicationContext, it.key) }
    }

    fun playIntent(pkg: String): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun openPlay(context: Context, pkg: String) {
        runCatching { context.startActivity(playIntent(pkg).setPackage(AndroidEmulators.PLAY_STORE)) }.recoverCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun playAvailable(context: Context): Boolean =
        runCatching { context.packageManager.getPackageInfo(AndroidEmulators.PLAY_STORE, 0) }.isSuccess

    /** Why [apk] may not be installed as [app], or null when it may. */
    internal fun refusal(context: Context, app: AndroidEmulators.App, apk: File): String? {
        @Suppress("DEPRECATION")
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val info = context.packageManager.getPackageArchiveInfo(apk.path, flags) ?: return context.getString(R.string.ports_apk_unreadable)
        if (info.packageName !in app.packages) return context.getString(R.string.ports_apk_mismatch, info.packageName)
        if (SelfInstaller.archiveSignerDigests(info).none { it.lowercase() in app.signers }) return context.getString(R.string.ports_apk_signer)
        return null
    }

    fun install(context: Context, app: AndroidEmulators.App, release: EmulatorReleases.Release, pin: Boolean = false) {
        val appContext = context.applicationContext
        if (!SelfInstaller.canInstall(appContext)) {
            runCatching { appContext.startActivity(SelfInstaller.permissionIntent(appContext).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            return
        }
        DownloadQueue.enqueue(appContext, DownloadEntry(
            store = Store.STEAM, id = jobId(app.id), name = appContext.getString(R.string.emu_job_apk, app.name, release.version),
            cover = app.icon, bytesTotal = release.size, origin = origin(app.id),
        )) { job(appContext, app, release, pin) }
    }

    private fun job(app: Context, emulator: AndroidEmulators.App, release: EmulatorReleases.Release, pin: Boolean) =
        object : DownloadQueue.DownloadJob {
            private val stop = AtomicBoolean(false)

            override fun run(handle: DownloadQueue.JobHandle): String? {
                handle.interruptible(true)
                handle.stage(DownloadStage.DOWNLOAD)
                val root = File(app.cacheDir, "emulator-apks").apply { mkdirs() }
                root.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L }?.forEach { it.deleteRecursively() }
                val dir = File(root, "${emulator.id}-${System.nanoTime()}").apply { mkdirs() }
                try {
                    val apk = File(dir, "${emulator.id}.apk")
                    val cancelled = java.util.function.BooleanSupplier { stop.get() || handle.isCancelled }
                    val ok = Downloader.downloadFile(release.url, apk, false, release.sha256, cancelled) { f ->
                        if (f >= 0) {
                            if (release.size > 0) handle.progress((f * release.size).toLong(), release.size)
                            else handle.stageProgress((f * 1000).toLong(), 1000)
                        }
                    }
                    if (cancelled.asBoolean) return null
                    if (!ok) throw IllegalStateException(app.getString(R.string.ports_download_failed))
                    handle.stage(DownloadStage.VERIFY)
                    refusal(app, emulator, apk)?.let { throw IllegalStateException(it) }
                    @Suppress("DEPRECATION")
                    val pkg = app.packageManager.getPackageArchiveInfo(apk.path, 0)?.packageName
                        ?: throw IllegalStateException(app.getString(R.string.ports_apk_unreadable))
                    if (cancelled.asBoolean) return null
                    if (!SelfInstaller.canInstall(app)) throw IllegalStateException(app.getString(R.string.ports_allow_installs))
                    handle.stage(DownloadStage.INSTALL)
                    handle.interruptible(false)
                    var session = -1
                    SelfInstaller.install(app, apk, pkg, ACTION_STATUS) { id -> sessions[id] = Pending(emulator.id, pkg, release, pin); session = id }
                    handle.stage(DownloadStage.INSTALL, app.getString(R.string.ports_waiting_android))
                    val result = awaitResult(session, 15 * 60_000L) { stop.get() || handle.isCancelled }
                    if (result == null) {
                        PortApk.abandon(app, session)
                        sessions.remove(session)
                        if (stop.get() || handle.isCancelled) return null
                        throw IllegalStateException(app.getString(R.string.ports_no_answer))
                    }
                    if (result.status != PackageInstaller.STATUS_SUCCESS) {
                        throw IllegalStateException(result.message ?: app.getString(R.string.ports_download_failed))
                    }
                    return apk.path
                } finally {
                    dir.deleteRecursively()
                    main.post { onChanged?.invoke() }
                }
            }

            override fun cancel(deleteFiles: Boolean) { stop.set(true) }
        }

    private fun awaitResult(session: Int, timeoutMs: Long, stop: () -> Boolean): Result? {
        val latch = waiting.getOrPut(session) { CountDownLatch(1) }
        val until = System.currentTimeMillis() + timeoutMs
        try {
            while (System.currentTimeMillis() < until) {
                results.remove(session)?.let { return it }
                if (stop()) return null
                latch.await(500, TimeUnit.MILLISECONDS)
            }
            return results.remove(session)
        } finally {
            waiting.remove(session)
        }
    }

    internal fun onStatus(context: Context, intent: Intent) {
        val app = context.applicationContext
        val session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val pending = (if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) sessions[session] else sessions.remove(session)) ?: return
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
            confirm?.let { SelfInstaller.safeConfirmIntent(app, it) }?.let { runCatching { app.startActivity(it) } }
            return
        }
        if (status == PackageInstaller.STATUS_SUCCESS) runCatching {
            val updated = app.packageManager.getPackageInfo(pending.pkg, 0).lastUpdateTime
            AndroidEmulatorUpdates.setRecord(app, pending.pkg, pending.release, updated)
            AndroidEmulatorUpdates.setPinned(app, pending.appId, if (pending.pin) pending.release.version else null)
        }
        results[session] = Result(status, if (status == PackageInstaller.STATUS_SUCCESS) null
            else PortApk.failure(app, status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)))
        waiting[session]?.countDown()
        main.post { onChanged?.invoke() }
    }
}
