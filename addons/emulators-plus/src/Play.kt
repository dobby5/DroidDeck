// Starting games and emulators: in DroidDeck's Linux session, or in an Android app through its launch template.
import com.droiddeck.addon.app
import com.droiddeck.addon.await

object Play {
    /**
     * Starts [rom] in [emu], the preferred emulator when null, the way the player chose. Before it starts in an Android
     * app that has an update to ask about, it sets [State.prompt] and waits for [answer] instead.
     */
    suspend fun start(romId: String, emuId: String? = null, ask: Boolean = true): Boolean {
        val rom = State.rom(romId) ?: return false
        val emu = State.emu(emuId) ?: State.preferred(rom) ?: return false.also { app.ui.toast(t(Strings.rom_no_emulator)) }
        return when (State.way(emu, rom)) {
            Ways.ANDROID -> {
                val a = emu.android!!
                val update = if (ask) Updates.toAsk(a, emu.installed) else null
                if (update != null) {
                    State.prompt = Prompt(emu.id, update, rom.id)
                    State.changed()
                    false
                } else android(emu, rom)
            }
            Ways.LINUX -> linux(emu, rom)
            else -> false.also { app.ui.toast(t(Strings.rom_install_first, emu.name)) }
        }
    }

    /** What the player answered about the update [State.prompt] offered: `update`, `skip`, `later`, or `dismiss`. */
    suspend fun answer(choice: String) {
        val p = State.prompt ?: return
        State.prompt = null
        State.changed()
        val emu = State.emu(p.emu) ?: return
        when (choice) {
            "update" -> Installs.android(emu, p.release, pin = false)
            "skip" -> { Updates.skip(emu.id, p.release); start(p.rom, emu.id, ask = false) }
            "later" -> { Updates.remindLater(emu.id); start(p.rom, emu.id, ask = false) }
        }
    }

    private fun busy(): Boolean = (app.session.running()).also { if (it) app.ui.toast(t(Strings.session_running)) }

    fun linux(emu: Emu, rom: Rom): Boolean {
        if (busy()) return false
        val core = emu.core
        val started = try {
            if (core != null) app.emulators.start(core.id, rom.path)
            else {
                val l = emu.linux ?: return false
                val guest = app.session.guestPath(rom.path) ?: return false.also { app.ui.toast(t(Strings.rom_not_in_session)) }
                app.session.run(program(l.id), l.args.map { it.replace("{path}", guest) }, rom.name, l.atPanel)
            }
        } catch (e: Throwable) {
            app.log.warn("${emu.id}: ${message(e)}")
            false
        }
        if (!started) app.ui.toast(t(Strings.emu_open_failed, emu.name))
        return started
    }

    fun program(linuxId: String): String = State.linuxInstalled[linuxId]?.program ?: "/opt/appimages/$linuxId.AppImage"

    suspend fun android(emu: Emu, rom: Rom): Boolean {
        val a = emu.android ?: return false
        val pkg = emu.installed?.pkg ?: return false
        val uses = Launcher.uses(a)
        val platform = Platforms.byId(rom.platform)
        val values = try {
            LaunchValues(
                path = rom.path.ifEmpty { null },
                uri = if ("uri" in uses && rom.path.isNotEmpty()) app.folders.uri(rom.path, if (rom.directory) "tree" else "document") else null,
                provider = if ("provider" in uses && rom.path.isNotEmpty() && !rom.directory) app.folders.uri(rom.path, "file") else null,
                id = if ("id" in uses && platform?.idFile == true && extension(rom.path) == platform.id) idFile(rom) else null,
                titleId = rom.titleId,
                pkg = pkg,
                core = platform?.retroArchCore,
            )
        } catch (e: Throwable) {
            app.log.warn("${emu.id}: ${message(e)}")
            null
        }
        val spec = values?.let { Launcher.build(a, it) }
        val result = spec?.let {
            app.packages.start(it.packageName, it.component, it.action, it.categories, it.data, null, it.extras, it.flags, fallback = true)
        }
        if (result == null && !app.packages.launch(pkg)) {
            app.ui.toast(t(Strings.emu_open_failed, emu.name))
            return false
        }
        return true
    }

    private suspend fun idFile(rom: Rom): String? = try {
        if (rom.size > 4096) null else Launcher.idFromFile(app.folders.bytes(rom.path, 0.0, rom.size.toInt()).await())
    } catch (e: Throwable) {
        null
    }

    /** Opens [emu] without a game, the way it was last started or [way]. */
    fun open(emu: Emu, way: String? = null): Boolean {
        val how = way ?: State.way(emu, null) ?: return false
        if (way != null) State.setWayChoice(emu.id, way)
        val ok = when (how) {
            Ways.ANDROID -> emu.installed?.pkg?.let { app.packages.launch(it) } ?: false
            else -> {
                if (busy()) return false
                val program = emu.core?.program ?: emu.linux?.let { program(it.id) } ?: return false
                try { app.session.run(program, title = emu.name, atPanel = emu.core?.atPanel ?: emu.linux?.atPanel ?: false) } catch (e: Throwable) { false }
            }
        }
        if (!ok) app.ui.toast(t(Strings.emu_open_failed, emu.name))
        return ok
    }
}
