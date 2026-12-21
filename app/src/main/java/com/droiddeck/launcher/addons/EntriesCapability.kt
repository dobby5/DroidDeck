package com.droiddeck.launcher.addons

import com.droiddeck.addons.format.PackagePaths
import com.droiddeck.addons.runtime.AddonContext
import com.droiddeck.addons.runtime.AddonInstance
import com.droiddeck.addons.runtime.Capability
import com.droiddeck.addons.runtime.HostCall
import com.droiddeck.addons.runtime.stringArg
import com.droiddeck.addons.script.ScriptError

/**
 * `app.entries`, permission `library.entries`: the add-on's entries in the Library and its cards on the Desktop page
 * ([AddonEntries]). Each `set` replaces the add-on's entries of that shelf; they go when the add-on stops.
 */
internal class EntriesCapability(private val publish: (String, String, List<AddonEntries.Item>, String?) -> Unit = AddonEntries::set) : Capability {
    override val name = "entries"

    override fun functions(addon: AddonContext): Map<String, HostCall> {
        addon.onStop { AddonEntries.clear(addon.id) }
        return mapOf(
            "set" to HostCall.Now { args ->
                addon.require("library.entries")
                val shelf = args.stringArg(0, "entries.set")
                val max = when (shelf) {
                    AddonEntries.LIBRARY -> MAX_LIBRARY
                    AddonEntries.DESKTOP -> MAX_DESKTOP
                    else -> throw ScriptError("entries.set: the shelf is 'library' or 'desktop'")
                }
                val raw = args.getOrNull(1) as? List<*> ?: throw ScriptError("entries.set takes a list of entries")
                if (raw.size > max) throw ScriptError("entries.set: the $shelf shelf holds at most $max entries")
                val label = ((args.getOrNull(2) as? Map<*, *>)?.get("label") as? String)?.trim()?.take(40)?.ifEmpty { null }
                    ?.let { (addon as? AddonInstance)?.resolve(it) ?: it }
                val items = raw.map { item(addon, shelf, it as? Map<*, *> ?: throw ScriptError("entries.set: an entry is an object")) }
                if (items.map { it.id }.toSet().size != items.size) throw ScriptError("entries.set: two entries share an id")
                publish(addon.id, shelf, items, label)
                null
            },
            "clear" to HostCall.Now {
                addon.require("library.entries")
                publish(addon.id, AddonEntries.LIBRARY, emptyList(), null)
                publish(addon.id, AddonEntries.DESKTOP, emptyList(), null)
                null
            },
        )
    }

    private fun item(addon: AddonContext, shelf: String, e: Map<*, *>): AddonEntries.Item {
        fun text(key: String, max: Int): String? = when (val v = e[key]) {
            null -> null
            is String -> v.trim().take(max).ifEmpty { null }
            else -> throw ScriptError("entries.set: '$key' must be a string")
        }
        val id = text("id", 128)?.takeIf { ID.matches(it) } ?: throw ScriptError("entries.set: an entry needs an 'id' of letters, digits, '.', '_', ':' or '-'")
        val title = text("title", 200) ?: throw ScriptError("entries.set: the entry '$id' needs a 'title'")
        val screen = text("screen", 200)?.also {
            if (!PackagePaths.valid(it) || addon.packageFile(it) == null) throw ScriptError("entries.set: the screen '$it' is not in the package")
        }
        val action = text("action", 64)
        if (screen == null && action == null) throw ScriptError("entries.set: the entry '$id' needs a 'screen' or an 'action'")
        if (shelf == AddonEntries.LIBRARY && screen == null) throw ScriptError("entries.set: a library entry opens a 'screen'")
        @Suppress("UNCHECKED_CAST")
        val params = (e["params"] as? Map<String, Any?>) ?: emptyMap()
        val progress = (e["progress"] as? Number)?.toInt()?.coerceIn(-1, 100)
        return AddonEntries.Item(
            addon = addon.id, id = id, title = title,
            image = text("image", 512)?.let { image(addon, it) }, wide = text("wide", 512)?.let { image(addon, it) },
            group = text("group", 60), badge = text("badge", 24), installed = e["installed"] != false,
            screen = screen, params = params, subtitle = text("subtitle", 120), progress = progress,
            available = e["available"] == true, emulator = text("emulator", 40), action = action,
        )
    }

    /** An image source as a model the launcher's image loader draws: a package asset, an add-on file, or an app's icon. */
    private fun image(addon: AddonContext, raw: String): Any? = when {
        raw.startsWith("package:") -> {
            addon.require("packages.query")
            AddonEntries.AppIcon(PackagesCapability.packageName(raw.removePrefix("package:")))
        }
        raw.startsWith("file:") -> runCatching { addon.files.resolve(raw.removePrefix("file:")) }.getOrElse { throw ScriptError("entries.set: ${it.message}") }
        raw.startsWith("https://") -> throw ScriptError("entries.set: save a remote image with app.net.request(save = …) and show it as file:")
        else -> addon.packageFile(raw.removePrefix("@asset:"))
    }

    companion object {
        const val MAX_LIBRARY = 20_000
        const val MAX_DESKTOP = 64
        private val ID = Regex("[A-Za-z0-9._:-]{1,128}")
    }
}
