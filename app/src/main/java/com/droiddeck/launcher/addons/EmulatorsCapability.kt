package com.droiddeck.launcher.addons

import android.content.Context
import com.droiddeck.addons.runtime.AddonContext
import com.droiddeck.addons.runtime.Capability
import com.droiddeck.addons.runtime.HostCall
import com.droiddeck.addons.runtime.stringArg
import com.droiddeck.addons.script.ScriptError
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.session.SessionPrefs
import java.io.File

/**
 * `app.emulators`: the emulators the launcher runs in its Linux session, as it ships them. An add-on lists them,
 * starts a game in one (`session.run`), and reads the launcher's ROM folder (`folders`); it changes none of them.
 */
internal class EmulatorsCapability(
    private val context: Context,
    private val session: SessionCapability,
    private val emulators: () -> List<Library.EmulatorInfo> = { Library.emulatorInfo(context) },
    private val romsDir: () -> String = { SessionPrefs.romsDir(context) },
) : Capability {
    override val name = "emulators"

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
                val id = args.stringArg(0, "emulators.start")
                val e = emulators().firstOrNull { it.id == id } ?: throw ScriptError("emulators.start: there is no emulator '$id'")
                if (!e.installed) throw ScriptError("emulators.start: ${e.name} is not installed")
                val game = grants.resolve(args.stringArg(1, "emulators.start"), "emulators.start")
                if (!game.exists()) throw ScriptError("emulators.start: ${game.path} does not exist")
                val guest = session.guestPath(addon, game) ?: throw ScriptError("emulators.start: ${game.path} is not reachable inside the session; mount its folder first")
                session.start(addon, e.program, Library.launchArgs(e.id, guest), e.name, e.atPanel)
            },
            "romsFolder" to HostCall.Now {
                addon.require("folders")
                val dir = romsDir().takeIf { it.isNotEmpty() }?.let(::File)?.takeIf { it.isDirectory } ?: return@Now null
                grants.allow(dir, keep = true)
                FolderGrants.canonical(dir)
            },
        )
    }
}
