package com.droiddeck.launcher.addons

import android.content.Context
import com.droiddeck.addons.runtime.AddonContext
import com.droiddeck.addons.runtime.Capability
import com.droiddeck.addons.runtime.HostCall
import com.droiddeck.addons.runtime.objectArg
import com.droiddeck.addons.runtime.stringArg
import com.droiddeck.addons.runtime.text
import com.droiddeck.addons.script.ScriptError
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.runtime.DesktopCatalog
import com.droiddeck.launcher.runtime.LinuxRuntimeInstaller
import com.droiddeck.launcher.session.SessionState
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.net.URL
import java.util.concurrent.Executors

/**
 * `app.desktop`, permission `desktop.packages`: AppImages an add-on installs into the launcher's Linux runtime, through
 * the same installer as the launcher's own packages. The add-on names the build (an https URL on a host it lists, and
 * its SHA-256); IDs the launcher's packages use are refused, and an add-on removes only the packages it installed,
 * which `desktop.json` beside its files records.
 */
internal class DesktopCapability(
    private val context: Context,
    private val installer: Installer = Installer.Live(context),
    private val busy: () -> Boolean = { SessionState.running || LinuxRuntimeInstaller.isBusy() },
) : Capability {
    override val name = "desktop"
    override val events = setOf("progress")

    interface Installer {
        fun installed(id: String): String?
        fun install(entry: DesktopCatalog.Entry, progress: (String, Int) -> Unit): String?
        fun remove(entry: DesktopCatalog.Entry)

        class Live(private val context: Context) : Installer {
            override fun installed(id: String) = DesktopCatalog.installed(context, id)
            override fun install(entry: DesktopCatalog.Entry, progress: (String, Int) -> Unit) =
                DesktopCatalog.install(context, entry) { stage, percent -> progress(stage, percent) }.also { DesktopCatalog.changed() }
            override fun remove(entry: DesktopCatalog.Entry) {
                DesktopCatalog.remove(context, entry)
                DesktopCatalog.changed()
            }
        }
    }

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "addon-desktop").apply { isDaemon = true } }

    override fun functions(addon: AddonContext): Map<String, HostCall> {
        val record = File(addon.dataDir, FILE)
        return mapOf(
            "installed" to HostCall.Now {
                addon.require("desktop.packages")
                owned(record).mapNotNull { id -> installer.installed(id)?.let { mapOf("id" to id, "version" to it, "program" to program(id)) } }
            },
            "busy" to HostCall.Now { busy() },
            "install" to HostCall.Later { args, result ->
                addon.require("desktop.packages")
                addon.require("network")
                val spec = args.objectArg(0, "desktop.install")
                val entry = entry(addon, spec)
                if (entry.id in reserved() || (installer.installed(entry.id) != null && entry.id !in owned(record))) {
                    throw ScriptError("desktop.install: the package '${entry.id}' belongs to the launcher or another add-on")
                }
                if (busy()) throw ScriptError("desktop.install: wait until no session runs and no other install is busy")
                synchronized(record) { save(record, owned(record) + entry.id) }
                io.execute {
                    val problem = runCatching {
                        installer.install(entry) { stage, percent -> addon.deliver("desktop.progress", mapOf("id" to entry.id, "stage" to stage, "percent" to percent.toLong())) }
                    }.getOrElse { it.message ?: it.javaClass.simpleName }
                    if (problem == null) result(Result.success(mapOf("id" to entry.id, "version" to entry.version, "program" to program(entry.id))))
                    else {
                        if (installer.installed(entry.id) == null) synchronized(record) { save(record, owned(record) - entry.id) }
                        result(Result.failure(IOException("desktop.install: $problem")))
                    }
                }
            },
            "remove" to HostCall.Later { args, result ->
                addon.require("desktop.packages")
                val id = args.stringArg(0, "desktop.remove")
                if (id !in owned(record)) throw ScriptError("desktop.remove: the add-on did not install '$id'")
                if (busy()) throw ScriptError("desktop.remove: wait until no session runs and no other install is busy")
                io.execute {
                    result(runCatching {
                        installer.remove(DesktopCatalog.Entry(id, id, 1, "", KIND, "", "", 0L, "", "", ""))
                        synchronized(record) { save(record, owned(record) - id) }
                        true
                    })
                }
            },
        )
    }

    private fun entry(addon: AddonContext, spec: Map<String, Any?>): DesktopCatalog.Entry {
        val id = spec.text("id")?.takeIf { ID.matches(it) } ?: throw ScriptError("desktop.install needs an 'id' of 2–40 lower-case letters, digits or '-'")
        val name = spec.text("name")?.trim()?.take(80)?.ifEmpty { null } ?: throw ScriptError("desktop.install needs a 'name'")
        val url = spec.text("url") ?: throw ScriptError("desktop.install needs a 'url'")
        val host = runCatching { URL(url) }.getOrNull()?.takeIf { it.protocol == "https" }?.host ?: throw ScriptError("desktop.install: the url must be https")
        if (!addon.manifest.allowsHost(host)) throw ScriptError("desktop.install: the host $host is not listed under network.hosts")
        val sha = spec.text("sha256")?.lowercase()?.takeIf { SHA.matches(it) } ?: throw ScriptError("desktop.install needs the build's 'sha256'")
        if ((spec.text("kind") ?: KIND) != KIND) throw ScriptError("desktop.install installs AppImages: the kind is 'appimage'")
        return DesktopCatalog.Entry(
            id, name, 1, spec.text("version")?.take(64).orEmpty(), KIND, url, sha, (spec["size"] as? Number)?.toLong() ?: 0L,
            spec.text("notes")?.take(200).orEmpty(), spec.text("icon")?.takeIf { ICON.matches(it) } ?: "applications-games",
            spec.text("category")?.takeIf { CATEGORY.matches(it) } ?: "Game",
        )
    }

    /** The IDs of the launcher's own packages. */
    private fun reserved(): Set<String> = Library.emulatorInfo(context).map { it.id }.toSet() +
        setOf(DesktopCatalog.PROTON_SEED_ID, DesktopCatalog.EMULATORS_ID, DesktopCatalog.DESKTOP_ID) +
        Library.packageIds()

    companion object {
        const val FILE = "desktop.json"
        private const val KIND = "appimage"
        private val ID = Regex("[a-z0-9][a-z0-9-]{1,39}")
        private val SHA = Regex("[0-9a-f]{64}")
        private val ICON = Regex("[A-Za-z0-9._-]{1,64}")
        private val CATEGORY = Regex("[A-Za-z0-9;]{1,80}")

        fun program(id: String) = "/opt/appimages/$id.AppImage"

        fun owned(record: File): Set<String> = runCatching {
            JSONArray(record.readText()).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        }.getOrDefault(emptySet())

        fun save(record: File, ids: Set<String>) {
            record.parentFile?.mkdirs()
            val tmp = File(record.path + ".tmp")
            tmp.writeText(JSONArray(ids.sorted()).toString())
            if (!tmp.renameTo(record)) { record.delete(); tmp.renameTo(record) }
        }
    }
}
