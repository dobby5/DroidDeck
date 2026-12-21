package com.droiddeck.launcher.addons

import android.content.Context
import com.droiddeck.addons.runtime.AddonContext
import com.droiddeck.addons.runtime.Capability
import com.droiddeck.addons.runtime.HostCall
import com.droiddeck.addons.runtime.stringArg
import com.droiddeck.addons.script.ScriptError
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.runtime.DesktopCatalog
import com.droiddeck.launcher.runtime.LinuxRuntimeInstaller
import com.droiddeck.launcher.session.SessionPrefs
import com.droiddeck.launcher.session.SessionState
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/**
 * `app.emulators`: the emulators the launcher runs in its Linux session, as it ships them. An add-on lists them,
 * starts a game in one (`session.run`), reads the launcher's ROM folder (`folders`), and installs or removes them
 * from the launcher's own package list, as its desktop cards do (`desktop.packages`).
 */
internal class EmulatorsCapability(
    private val context: Context,
    private val session: SessionCapability,
    private val emulators: () -> List<Library.EmulatorInfo> = { Library.emulatorInfo(context) },
    private val romsDir: () -> String = { SessionPrefs.romsDir(context) },
    private val packages: Packages = Packages.Live(context),
    private val busy: () -> Boolean = { SessionState.running || LinuxRuntimeInstaller.isBusy() },
) : Capability {
    override val name = "emulators"
    override val events = setOf("progress")

    /** The launcher's package list and installer. */
    interface Packages {
        fun catalog(): List<DesktopCatalog.Entry>?
        fun install(entry: DesktopCatalog.Entry, progress: (String, Int) -> Unit): String?
        fun remove(entry: DesktopCatalog.Entry)

        class Live(private val context: Context) : Packages {
            override fun catalog() = DesktopCatalog.fetch()
            override fun install(entry: DesktopCatalog.Entry, progress: (String, Int) -> Unit) =
                DesktopCatalog.install(context, entry) { stage, percent -> progress(stage, percent) }.also { DesktopCatalog.changed() }
            override fun remove(entry: DesktopCatalog.Entry) {
                DesktopCatalog.remove(context, entry)
                DesktopCatalog.changed()
            }
        }
    }

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "addon-emulators").apply { isDaemon = true } }

    override fun functions(addon: AddonContext): Map<String, HostCall> {
        val grants = FolderGrants.of(addon)
        return mapOf(
            "list" to HostCall.Now {
                emulators().map {
                    mapOf(
                        "id" to it.id, "name" to it.name, "system" to it.system, "program" to it.program, "installed" to it.installed,
                        "extensions" to it.exts.sorted(), "folders" to it.folders, "atPanel" to it.atPanel,
                    )
                }
            },
            "start" to HostCall.Now { args ->
                addon.require("session.run")
                addon.require("folders")
                val e = emulator(args.stringArg(0, "emulators.start"), "emulators.start")
                if (!e.installed) throw ScriptError("emulators.start: ${e.name} is not installed")
                val game = grants.resolve(args.stringArg(1, "emulators.start"), "emulators.start")
                if (!game.exists()) throw ScriptError("emulators.start: ${game.path} does not exist")
                val guest = session.guestPath(addon, game) ?: throw ScriptError("emulators.start: ${game.path} is not reachable inside the session; mount its folder first")
                session.start(addon, e.program, Library.launchArgs(e.id, guest), e.name, e.atPanel)
            },
            "install" to HostCall.Later { args, result ->
                addon.require("desktop.packages")
                val e = emulator(args.stringArg(0, "emulators.install"), "emulators.install")
                if (busy()) throw ScriptError("emulators.install: wait until no session runs and no other install is busy")
                io.execute {
                    val problem = runCatching {
                        val catalog = packages.catalog() ?: return@runCatching "the launcher's package list could not be read"
                        val entry = catalog.firstOrNull { it.id == e.id } ?: return@runCatching "the launcher's package list has no ${e.name}"
                        packages.install(entry) { stage, percent -> addon.deliver("emulators.progress", mapOf("id" to e.id, "stage" to stage, "percent" to percent.toLong())) }
                    }.getOrElse { it.message ?: it.javaClass.simpleName }
                    result(if (problem == null) Result.success(true) else Result.failure(IOException("emulators.install: $problem")))
                }
            },
            "remove" to HostCall.Later { args, result ->
                addon.require("desktop.packages")
                val e = emulator(args.stringArg(0, "emulators.remove"), "emulators.remove")
                if (!e.installed) throw ScriptError("emulators.remove: ${e.name} is not installed")
                if (busy()) throw ScriptError("emulators.remove: wait until no session runs and no other install is busy")
                io.execute {
                    result(runCatching {
                        val entry = packages.catalog()?.firstOrNull { it.id == e.id } ?: throw IOException("emulators.remove: the launcher's package list could not be read")
                        packages.remove(entry)
                        true
                    })
                }
            },
            "romsFolder" to HostCall.Now {
                addon.require("folders")
                val dir = romsDir().takeIf { it.isNotEmpty() }?.let(::File)?.takeIf { it.isDirectory } ?: return@Now null
                grants.allow(dir, keep = true)
                FolderGrants.canonical(dir)
            },
        )
    }

    private fun emulator(id: String, call: String): Library.EmulatorInfo =
        emulators().firstOrNull { it.id == id } ?: throw ScriptError("$call: there is no emulator '$id'")
}
