package com.droiddeck.launcher.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import com.droiddeck.launcher.R
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Android's answers to the install sessions DroidDeck starts for other apps (Recomps ports, Android emulators).
 * Each catalog keeps its own record of what a session installs and checks package and signer before it submits one;
 * this only carries the answer from its receiver to the job waiting for it.
 */
object ApkSessions {
    class Result(val status: Int, val message: String?)

    private val results = ConcurrentHashMap<Int, Result>()
    private val waiting = ConcurrentHashMap<Int, CountDownLatch>()

    fun session(intent: Intent) = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)

    fun status(intent: Intent) = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)

    fun message(intent: Intent): String? = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)

    /** Shows Android's install prompt for a session that is waiting for the user. */
    fun confirm(context: Context, intent: Intent) {
        val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
        confirm?.let { SelfInstaller.safeConfirmIntent(context, it) }?.let { runCatching { context.startActivity(it) } }
    }

    /** Records Android's final answer for [session] and wakes the job waiting for it. */
    fun finish(context: Context, session: Int, status: Int, message: String?) {
        results[session] = Result(status, if (status == PackageInstaller.STATUS_SUCCESS) null else failure(context, status, message))
        waiting[session]?.countDown()
    }

    /**
     * Waits for Android's answer to [session] (the install prompt may be up meanwhile). Null when [stop] says to give
     * up or Android hasn't answered within [timeoutMs].
     */
    fun await(session: Int, timeoutMs: Long, stop: () -> Boolean): Result? {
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

    // A late answer for an abandoned session is ignored. False when Android may still hold it open (it refused to
    // abandon a session that still exists).
    fun abandon(context: Context, session: Int): Boolean {
        if (session < 0) return true
        results.remove(session)
        val installer = context.packageManager.packageInstaller
        return runCatching { installer.abandonSession(session) }.isSuccess ||
            runCatching { installer.getSessionInfo(session) == null }.getOrDefault(false)
    }

    fun failure(context: Context, status: Int, message: String?): String = when {
        message?.contains("NO_MATCHING_ABIS") == true || status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
            context.getString(R.string.ports_apk_fail_cpu, Build.SUPPORTED_ABIS.joinToString(", "))
        message?.contains("UPDATE_INCOMPATIBLE") == true || status == PackageInstaller.STATUS_FAILURE_CONFLICT ->
            context.getString(R.string.ports_apk_fail_conflict)
        message?.contains("VERSION_DOWNGRADE") == true -> context.getString(R.string.ports_apk_fail_downgrade)
        status == PackageInstaller.STATUS_FAILURE_STORAGE -> context.getString(R.string.ports_apk_fail_storage)
        status == PackageInstaller.STATUS_FAILURE_ABORTED -> context.getString(R.string.ports_apk_fail_cancelled)
        status == PackageInstaller.STATUS_FAILURE_BLOCKED -> context.getString(R.string.ports_apk_fail_blocked)
        status == PackageInstaller.STATUS_FAILURE_INVALID -> context.getString(R.string.ports_apk_fail_invalid)
        else -> context.getString(R.string.ports_apk_fail_other, message ?: status.toString())
    }

    fun launch(context: Context, pkg: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        return runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }

    fun uninstall(context: Context, pkg: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}
