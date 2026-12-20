package com.droiddeck.launcher.addons

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.droiddeck.launcher.FrontEndActivity
import com.droiddeck.launcher.R
import com.droiddeck.launcher.stores.download.StoreDownloadService
import java.util.concurrent.ConcurrentHashMap

/**
 * The foreground service of add-ons that keep working while the launcher is in the background. Each such add-on has
 * one notification it describes through `app.service`; the service runs while at least one add-on asks for it.
 */
class AddonService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION) {
            val addon = intent.getStringExtra(EXTRA_ADDON)
            val action = intent.getStringExtra(EXTRA_ACTION)
            if (addon != null && action != null) entries[addon]?.onAction?.invoke(action)
        }
        promote()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        foreground = null
        super.onDestroy()
    }

    /** Puts the first entry's notification in the foreground and posts the others; stops when none is left. */
    private fun promote() {
        val first = entries.values.firstOrNull()
        if (first == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        val manager = getSystemService(NotificationManager::class.java)
        val previous = foreground
        val n = first.notification(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(first.number, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(first.number, n)
        foreground = first.number
        if (previous != null && previous != first.number && entries.values.none { it.number == previous }) manager?.cancel(previous)
        entries.values.drop(1).forEach { manager?.notify(it.number, it.notification(this)) }
    }

    internal class Entry(
        val addon: String,
        val number: Int,
        val notification: (Context) -> Notification,
        val onAction: (String) -> Unit,
    )

    companion object {
        private const val ACTION = "droiddeck.addon.SERVICE_ACTION"
        private const val EXTRA_ADDON = "addon"
        private const val EXTRA_ACTION = "action"
        private val entries = ConcurrentHashMap<String, Entry>()
        private val main = Handler(Looper.getMainLooper())
        @Volatile private var instance: AddonService? = null
        @Volatile private var foreground: Int? = null

        /** Shows or updates [entry]; false when Android refused to start the service from the background. */
        internal fun show(context: Context, entry: Entry): Boolean {
            val fresh = entries.put(entry.addon, entry) == null
            val running = instance
            if (running != null) {
                main.post { if (instance === running) running.promote() }
                return true
            }
            if (!fresh) return true
            return runCatching { context.startForegroundService(Intent(context, AddonService::class.java)) }
                .onFailure { entries.remove(entry.addon) }.isSuccess
        }

        internal fun hide(context: Context, addon: String) {
            val removed = entries.remove(addon) ?: return
            val running = instance
            if (running == null) return
            main.post {
                if (instance !== running) return@post
                if (entries.isEmpty()) stop(running) else {
                    running.promote()
                    context.getSystemService(NotificationManager::class.java)?.cancel(removed.number)
                }
            }
        }

        internal fun active(addon: String) = entries.containsKey(addon)

        private fun stop(service: AddonService) {
            service.stopForeground(STOP_FOREGROUND_REMOVE)
            service.stopSelf()
        }

        internal fun action(context: Context, addon: String, action: String, code: Int): PendingIntent = PendingIntent.getService(
            context, code, Intent(context, AddonService::class.java).setAction(ACTION).putExtra(EXTRA_ADDON, addon).putExtra(EXTRA_ACTION, action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        internal fun channel(context: Context, addon: String, name: String): String {
            val id = "addon.$addon.service"
            val manager = context.getSystemService(NotificationManager::class.java) ?: return id
            if (manager.getNotificationChannel(id) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(id, context.getString(R.string.addons_service_channel, name).take(40), NotificationManager.IMPORTANCE_LOW)
                        .apply { setShowBadge(false) },
                )
            }
            return id
        }

        internal fun open(context: Context, route: String?, code: Int): PendingIntent = PendingIntent.getActivity(
            context, code,
            Intent(context, FrontEndActivity::class.java).apply { route?.let { putExtra(StoreDownloadService.EXTRA_NAV, it) } }
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        internal fun builder(context: Context, channel: String): NotificationCompat.Builder =
            NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.ic_stat_session).setOngoing(true).setOnlyAlertOnce(true)
    }
}
