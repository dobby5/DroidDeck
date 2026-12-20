package com.droiddeck.launcher.addons

import android.content.Context
import androidx.core.app.NotificationCompat
import com.droiddeck.addons.runtime.AddonContext
import com.droiddeck.addons.runtime.AddonInstance
import com.droiddeck.addons.runtime.Capability
import com.droiddeck.addons.runtime.HostCall
import com.droiddeck.addons.runtime.objectArg
import com.droiddeck.addons.runtime.text
import com.droiddeck.addons.script.ScriptError

/**
 * `app.service`, permission `background.service`: keeps the launcher running in the background with a notification
 * the add-on describes, `{ title, text, progress, actions: [{ id, label }], route }`. A tap opens `route`, one of the
 * add-on's navigation entries; an action arrives as `service.action` with its `id`. It ends when the add-on stops.
 */
internal class ServiceCapability(
    private val context: Context,
    private val show: (Context, AddonService.Entry) -> Boolean = AddonService::show,
    private val hide: (Context, String) -> Unit = AddonService::hide,
) : Capability {
    override val name = "service"
    override val events = setOf("action")

    override fun functions(addon: AddonContext): Map<String, HostCall> {
        val number = "addon-service:${addon.id}".hashCode()
        var shown = false
        addon.onStop { if (shown) hide(context, addon.id) }

        fun entry(spec: Map<String, Any?>): AddonService.Entry {
            val name = (addon as? AddonInstance)?.resolve(addon.manifest.name) ?: addon.manifest.name
            val title = spec.text("title").orEmpty().take(120)
            val text = spec.text("text").orEmpty().take(500)
            val route = spec.text("route")?.also { r ->
                if (addon.manifest.navigation.none { it.id == r }) throw ScriptError("service: no navigation entry '$r' in manifest.json")
            } ?: addon.manifest.navigation.firstOrNull()?.id
            val progress = spec["progress"]
            val actions = (spec["actions"] as? List<*>).orEmpty().map { a ->
                val m = a as? Map<*, *> ?: throw ScriptError("service: each action is { id, label }")
                val id = (m["id"] as? String)?.takeIf { it.isNotBlank() && it.length <= 64 } ?: throw ScriptError("service: an action needs an id")
                id to ((m["label"] as? String)?.take(40) ?: throw ScriptError("service: action $id needs a label"))
            }
            if (actions.size > MAX_ACTIONS) throw ScriptError("service: at most $MAX_ACTIONS actions")
            return AddonService.Entry(addon.id, number, { c ->
                val b = AddonService.builder(c, AddonService.channel(c, addon.id, name))
                    .setContentTitle(title).setContentText(text).setSubText(name)
                    .setContentIntent(AddonService.open(c, route, number))
                when (progress) {
                    is Number -> b.setProgress(1000, (progress.toDouble().coerceIn(0.0, 1.0) * 1000).toInt(), false)
                    true -> b.setProgress(0, 0, true)
                }
                actions.forEachIndexed { i, (id, label) ->
                    b.addAction(NotificationCompat.Action.Builder(0, label, AddonService.action(c, addon.id, id, number + i + 1)).build())
                }
                b.build()
            }) { id -> if (addon.active) addon.deliver(ACTION, mapOf("id" to id)) }
        }

        return mapOf(
            "start" to HostCall.Now { args ->
                addon.require("background.service")
                val spec = args.objectArg(0, "service.start")
                show(context, entry(spec)).also { shown = shown || it }
            },
            "update" to HostCall.Now { args ->
                addon.require("background.service")
                if (!shown) return@Now false
                show(context, entry(args.objectArg(0, "service.update")))
            },
            "stop" to HostCall.Now {
                addon.require("background.service")
                if (shown) hide(context, addon.id)
                shown = false
                null
            },
            "running" to HostCall.Now { addon.require("background.service"); shown && AddonService.active(addon.id) },
        )
    }

    companion object {
        const val ACTION = "service.action"
        private const val MAX_ACTIONS = 3
    }
}
