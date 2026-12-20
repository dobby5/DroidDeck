package com.droiddeck.launcher.addons

import android.content.Context
import android.net.Uri
import com.droiddeck.addons.runtime.AddonContext
import com.droiddeck.addons.runtime.AddonInstance
import com.droiddeck.addons.runtime.Capability
import com.droiddeck.addons.runtime.HostCall
import com.droiddeck.addons.runtime.objectArg
import com.droiddeck.addons.runtime.text
import com.droiddeck.addons.script.ScriptError
import java.io.File

/**
 * `app.web`, permission `web.view`: `open({ title, url, script })` shows an https page of a host the manifest lists;
 * `open({ title, socket, headers, script })` shows the page the add-on's program serves on a Unix socket in its files
 * or home, which also needs `process.native`. `script` runs after each page loads. The page closes with the add-on.
 */
internal class WebCapability(
    private val context: Context,
    private val open: (Context, AddonWebPage) -> Unit = AddonWebPage::open,
    private val close: (String) -> Unit = AddonWebPage::close,
) : Capability {
    override val name = "web"

    override fun functions(addon: AddonContext): Map<String, HostCall> {
        addon.onStop { close(addon.id) }
        val roots = { listOf(addon.files.root, File(addon.dataDir, "process")).map { FolderGrants.canonical(it) } }
        return mapOf(
            "open" to HostCall.Now { args ->
                addon.require("web.view")
                val spec = args.objectArg(0, "web.open")
                val name = (addon as? AddonInstance)?.resolve(addon.manifest.name) ?: addon.manifest.name
                val title = spec.text("title")?.take(80) ?: name
                val script = spec.text("script")?.also { if (it.length > MAX_SCRIPT) throw ScriptError("web.open: script is longer than $MAX_SCRIPT characters") }
                val socket = spec.text("socket")
                val target = if (socket != null) {
                    addon.require("process.native")
                    if (!File(socket).isAbsolute) throw ScriptError("web.open: socket must be an absolute path")
                    val path = FolderGrants.canonical(File(socket))
                    if (roots().none { path.startsWith(it + File.separator) }) throw ScriptError("web.open: $socket is outside the add-on's files and home")
                    val headers = (spec["headers"] as? Map<*, *>).orEmpty().map { (k, v) ->
                        val key = k as String
                        val value = v as? String ?: throw ScriptError("web.open: header $key must be a string")
                        if (!HEADER.matches(key) || value.any { it == '\r' || it == '\n' }) throw ScriptError("web.open: header '$key' is not allowed")
                        key to value
                    }
                    AddonWebPage.Target.Socket(path, headers)
                } else {
                    val url = spec.text("url") ?: throw ScriptError("web.open needs a url or a socket")
                    val host = Uri.parse(url).takeIf { it.scheme == "https" && url.length <= 2048 }?.host
                        ?: throw ScriptError("web.open takes an https URL")
                    addon.require("network")
                    if (!addon.manifest.allowsHost(host)) throw ScriptError("web.open: $host is not under network.hosts in manifest.json")
                    AddonWebPage.Target.Url(url, addon.manifest::allowsHost)
                }
                open(context, AddonWebPage(addon.id, title, target, script))
                null
            },
            "close" to HostCall.Now { close(addon.id); null },
        )
    }

    private companion object {
        const val MAX_SCRIPT = 64 shl 10
        val HEADER = Regex("[A-Za-z0-9-]{1,64}")
    }
}
