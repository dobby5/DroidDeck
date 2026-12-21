package com.droiddeck.launcher.addons

import android.content.Context
import android.content.Intent
import com.droiddeck.addons.runtime.AddonContext
import com.droiddeck.addons.runtime.Capability
import com.droiddeck.addons.runtime.HostCall
import com.droiddeck.addons.runtime.objectArg
import com.droiddeck.addons.runtime.stringArg
import com.droiddeck.addons.runtime.text
import com.droiddeck.addons.script.ScriptError
import com.droiddeck.launcher.SessionActivity
import com.droiddeck.launcher.frontend.AddedGames
import com.droiddeck.launcher.session.SessionService
import com.droiddeck.launcher.session.SessionState
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * `app.session`: programs started in a game session (`session.run`), and granted folders mounted in every session
 * (`session.mounts`, [AddonMounts]).
 */
internal class SessionCapability(
    private val context: Context,
    private val launch: (Intent) -> Unit = { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
    private val running: () -> Boolean = { SessionState.running },
) : Capability {
    override val name = "session"

    override fun functions(addon: AddonContext): Map<String, HostCall> {
        val grants = FolderGrants.of(addon)
        val list = File(addon.dataDir, AddonMounts.FILE)
        val own = AddonMounts { listOf(AddonShares.Owner(addon.id, addon.dataDir)) }
        return mapOf(
            "run" to HostCall.Now { args ->
                addon.require("session.run")
                val spec = args.objectArg(0, "session.run")
                val program = spec.text("program")?.takeIf { it.startsWith("/") && it.length <= 512 && !it.contains("..") }
                    ?: throw ScriptError("session.run needs a 'program', an absolute path inside the session")
                val argv = (spec["args"] as? List<*>).orEmpty().map { it as? String ?: throw ScriptError("session.run: args are strings") }
                if (argv.size > MAX_ARGS || argv.any { it.length > 4096 }) throw ScriptError("session.run takes at most $MAX_ARGS arguments of up to 4096 characters")
                start(addon, program, argv, spec.text("title")?.take(80), spec["atPanel"] == true)
            },
            "running" to HostCall.Now { running() },
            "mount" to HostCall.Now { args ->
                addon.require("session.mounts")
                addon.require("folders")
                val dir = grants.resolve(args.stringArg(0, "session.mount"), "session.mount")
                if (!dir.isDirectory) throw ScriptError("session.mount: ${dir.path} is not a folder")
                if (grants.kept().none { dir.path == it || dir.path.startsWith(it + File.separator) }) throw ScriptError("session.mount: only a folder the user confirmed, or one inside it, can be mounted")
                val guest = AddonMounts.guest(args.stringArg(1, "session.mount"))
                    ?: throw ScriptError("session.mount: the mount point is a path under /mnt/ that DroidDeck does not use itself")
                synchronized(lock) {
                    val others = AddonMounts.read(list).filterNot { it.second == guest }
                    if (others.size >= AddonMounts.MAX_MOUNTS) throw ScriptError("session.mount: an add-on mounts at most ${AddonMounts.MAX_MOUNTS} folders")
                    val taken = AddonMounts.live.all().filter { it.addon != addon.id }.map { it.guest } + others.map { it.second }
                    if (taken.any { guest == it || guest.startsWith("$it/") || it.startsWith("$guest/") }) throw ScriptError("session.mount: $guest is in use")
                    AddonMounts.write(list, others + (dir.path to guest))
                }
                guest
            },
            "unmount" to HostCall.Now { args ->
                addon.require("session.mounts")
                val guest = args.stringArg(0, "session.unmount").trimEnd('/')
                synchronized(lock) {
                    val all = AddonMounts.read(list)
                    all.any { it.second == guest }.also { if (it) AddonMounts.write(list, all.filterNot { m -> m.second == guest }) }
                }
            },
            "mounts" to HostCall.Now {
                addon.require("session.mounts")
                own.all().map { mapOf("path" to it.path, "guest" to it.guest) }
            },
            "guestPath" to HostCall.Now { args ->
                addon.require("folders")
                val file = grants.resolve(args.stringArg(0, "session.guestPath"), "session.guestPath")
                guestPath(addon, file)
            },
        )
    }

    /** Where [file] appears inside a session: through a mount of [addon] or of another add-on, else as the launcher maps it. */
    fun guestPath(addon: AddonContext, file: File): String? =
        AddonMounts { listOf(AddonShares.Owner(addon.id, addon.dataDir)) }.guestPath(file) ?: AddonMounts.live.guestPath(file) ?: AddedGames.guestPath(context, file)

    /** Starts [program] in a game session, while one of the add-on's screens is open and no session runs. */
    fun start(addon: AddonContext, program: String, args: List<String>, title: String?, atPanel: Boolean): Boolean {
        if (!addon.showing) throw ScriptError("session.run works only while one of the add-on's screens is open")
        if (running()) throw ScriptError("a session is running; end it first")
        SessionPrograms.register(program, title, atPanel)
        launch(
            Intent(context, SessionActivity::class.java)
                .putExtra(SessionService.EXTRA_MODE, SessionService.MODE_RUN)
                .putExtra(SessionService.EXTRA_PROGRAM, program)
                .putExtra(SessionService.EXTRA_PROGRAM_ARGS, args.toTypedArray()),
        )
        return true
    }

    private val lock = Any()

    companion object {
        const val MAX_ARGS = 64
    }
}

/** The names and placement add-ons gave the programs they started, for the session's title and its panel. */
internal object SessionPrograms {
    private class Info(val title: String?, val atPanel: Boolean)

    private val programs = ConcurrentHashMap<String, Info>()

    fun register(program: String, title: String?, atPanel: Boolean) {
        programs[program] = Info(title, atPanel)
    }

    fun title(program: String?): String? = program?.let { programs[it]?.title }

    fun atPanel(program: String?): Boolean = program?.let { programs[it]?.atPanel } == true
}
