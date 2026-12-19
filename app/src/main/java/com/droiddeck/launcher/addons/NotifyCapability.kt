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
import com.droiddeck.addons.runtime.AddonInstance
import com.droiddeck.addons.runtime.Capability
import com.droiddeck.launcher.FrontEndActivity
import com.droiddeck.launcher.R
import org.luaj.vm2.LuaTable
import java.util.concurrent.ConcurrentHashMap

/**
 * `app.notify.show{ id, title, text, progress, ongoing }` and `app.notify.cancel(id)`, permission `notifications`. Each
 * add-on posts on a channel of its own, and its notifications go away when it stops.
 */
internal class NotifyCapability(private val context: Context) : Capability {
    override val name = "notify"

    override fun install(table: LuaTable, addon: AddonContext) {
        val shown = ConcurrentHashMap.newKeySet<Int>()
        val manager = NotificationManagerCompat.from(context)
        fun number(key: String) = "${addon.id}:$key".hashCode()
        table.set("show", AddonInstance.fn("notify.show") { a ->
            addon.require("notifications")
            if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                return@fn false
            }
            val spec = a.checktable(1)
            val key = spec.get("id").optjstring("main").take(64)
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
                .setContentTitle(spec.get("title").optjstring("").take(120))
                .setContentText(spec.get("text").optjstring("").take(500))
                .setSubText(addon.manifest.name)
                .setContentIntent(open)
                .setOngoing(spec.get("ongoing").optboolean(false))
                .setAutoCancel(!spec.get("ongoing").optboolean(false))
            val progress = spec.get("progress")
            if (progress.isnumber()) builder.setProgress(1000, (progress.todouble().coerceIn(0.0, 1.0) * 1000).toInt(), false)
            else if (progress.isboolean() && progress.toboolean()) builder.setProgress(0, 0, true)
            val n = number(key)
            manager.notify(n, builder.build())
            shown += n
            true
        })
        table.set("cancel", AddonInstance.fn("notify.cancel") { a ->
            addon.require("notifications")
            val n = number(a.optjstring(1, "main"))
            manager.cancel(n)
            shown -= n
            null
        })
        addon.onStop { shown.forEach(manager::cancel) }
    }
}
