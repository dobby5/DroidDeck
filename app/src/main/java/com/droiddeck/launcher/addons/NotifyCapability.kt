package com.droiddeck.launcher.addons

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.droiddeck.addons.runtime.AddonContext
import com.droiddeck.addons.runtime.Capability
import com.droiddeck.addons.runtime.HostCall
import com.droiddeck.addons.runtime.objectArg
import com.droiddeck.addons.runtime.text
import com.droiddeck.launcher.FrontEndActivity
import com.droiddeck.launcher.R
import java.util.concurrent.ConcurrentHashMap

/**
 * `app.notify.show({ id, title, text, progress, ongoing })` and `app.notify.cancel(id)`, permission `notifications`.
 * Each add-on posts on a channel of its own, and its notifications go away when it stops.
 */
internal class NotifyCapability(private val context: Context) : Capability {
    override val name = "notify"

    override fun functions(addon: AddonContext): Map<String, HostCall> {
        val shown = ConcurrentHashMap.newKeySet<Int>()
        val manager = NotificationManagerCompat.from(context)
        fun number(key: String) = "${addon.id}:$key".hashCode()
        addon.onStop { shown.forEach(manager::cancel) }
        return mapOf(
            "show" to HostCall.Now { args ->
                addon.require("notifications")
                if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    return@Now false
                }
                val spec = args.objectArg(0, "notify.show")
                val key = (spec.text("id") ?: "main").take(64)
                val ongoing = spec["ongoing"] == true
                val channel = "addon.${addon.id}"
                val system = context.getSystemService(NotificationManager::class.java)
                if (system.getNotificationChannel(channel) == null) {
                    system.createNotificationChannel(NotificationChannel(channel, addon.manifest.name.take(40), NotificationManager.IMPORTANCE_DEFAULT))
                }
                val open = PendingIntent.getActivity(
                    context, number(key), Intent(context, FrontEndActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                val builder = NotificationCompat.Builder(context, channel)
                    .setSmallIcon(R.drawable.ic_stat_session)
                    .setContentTitle(spec.text("title").orEmpty().take(120))
                    .setContentText(spec.text("text").orEmpty().take(500))
                    .setSubText(addon.manifest.name)
                    .setContentIntent(open)
                    .setOngoing(ongoing)
                    .setAutoCancel(!ongoing)
                when (val progress = spec["progress"]) {
                    is Number -> builder.setProgress(1000, (progress.toDouble().coerceIn(0.0, 1.0) * 1000).toInt(), false)
                    true -> builder.setProgress(0, 0, true)
                }
                val n = number(key)
                manager.notify(n, builder.build())
                shown += n
                true
            },
            "cancel" to HostCall.Now { args ->
                addon.require("notifications")
                val n = number(args.getOrNull(0) as? String ?: "main")
                manager.cancel(n)
                shown -= n
                null
            },
        )
    }
}
