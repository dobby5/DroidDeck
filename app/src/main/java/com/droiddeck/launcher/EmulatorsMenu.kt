package com.droiddeck.launcher

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.droiddeck.launcher.emulators.AndroidEmulatorInstaller
import com.droiddeck.launcher.emulators.AndroidEmulatorLaunch
import com.droiddeck.launcher.emulators.AndroidEmulatorUpdates
import com.droiddeck.launcher.emulators.ContainerEmulatorUpdates
import com.droiddeck.launcher.emulators.EmulatorChoices
import com.droiddeck.launcher.emulators.EmulatorReleases
import com.droiddeck.launcher.emulators.RomFolders
import com.droiddeck.launcher.emulators.RomPlatforms
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.runtime.DesktopCatalog
import com.droiddeck.launcher.session.OfflineMode
import com.droiddeck.launcher.ui.EmulatorUpdatePrompt
import com.droiddeck.launcher.ui.EmulatorsActions
import com.droiddeck.launcher.ui.EmulatorsState
import com.droiddeck.launcher.ui.romLaunchWith
import com.droiddeck.launcher.update.ApkSessions

/** The launcher's side of the emulators: ROM folders, update checks, installs and starting games. */
internal class EmulatorsMenu(
    private val activity: Activity,
    private val ui: Handler,
    private val emulators: () -> List<Library.Emulator>,
    private val catalog: () -> List<DesktopCatalog.Entry>?,
    private val onChanged: () -> Unit,
    private val onPickFolder: () -> Unit,
    private val startContainer: (Library.Emulator, Library.Rom) -> Unit,
    private val installContainer: (Library.Emulator, EmulatorReleases.Release?) -> Unit,
) {
    var roms by mutableStateOf<List<Library.Rom>>(emptyList())
    var folders by mutableStateOf<List<RomFolders.Folder>>(emptyList())
    var interval by mutableStateOf(AndroidEmulatorUpdates.DAILY)
    var lastCheck by mutableLongStateOf(0L)
    var checking by mutableStateOf(false)
    var prompt by mutableStateOf<EmulatorUpdatePrompt?>(null)
    var playStore by mutableStateOf(true)

    init {
        AndroidEmulatorInstaller.onChanged = { onChanged() }
    }

    fun state() = EmulatorsState(roms, folders, interval, lastCheck, checking, prompt, playStore)

    fun actions() = EmulatorsActions(
        onAddFolder = onPickFolder,
        onRemoveFolder = { path -> RomFolders.remove(activity, path); foldersChanged() },
        onMoveFolder = { path, by -> RomFolders.move(activity, path, by); foldersChanged() },
        onInterval = { value -> AndroidEmulatorUpdates.setInterval(activity, value); interval = AndroidEmulatorUpdates.interval(activity) },
        onCheck = { check(manual = true) },
        onInstallAndroid = ::installAndroid,
        onCancelAndroid = { e -> AndroidEmulatorInstaller.cancel(activity, e.id) },
        onGooglePlay = { e -> e.android?.let { app -> AndroidEmulatorInstaller.openPlay(activity, app.play ?: app.packages.first()) } },
        onOpenAndroid = { e -> openAndroid(e) },
        onUninstallAndroid = { e -> e.androidInstalled?.let { ApkSessions.uninstall(activity, it.pkg) } },
        onOpenLink = { url -> runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
        versions = ::versions,
        onInstallContainer = installContainer,
        onResumeUpdates = { e, android ->
            if (android) AndroidEmulatorUpdates.setPinned(activity, e.id, null)
            else Library.packageId(e.id)?.let { ContainerEmulatorUpdates.setPinned(activity, it, null) }
            onChanged()
        },
        onLaunchWith = { e, how -> EmulatorChoices.setLaunchWith(activity, e.id, how) },
        onPlatformEmulator = { platform, id -> EmulatorChoices.setPlatformEmulator(activity, platform, id); onChanged() },
        onPromptUpdate = {
            prompt?.let { p -> installAndroid(p.emulator, p.release, false) }
            prompt = null
        },
        onPromptSkip = {
            prompt?.let { p ->
                AndroidEmulatorUpdates.skip(activity, p.emulator.id, p.release)
                startAndroid(p.emulator, p.rom)
            }
            prompt = null
        },
        onPromptLater = {
            prompt?.let { p ->
                AndroidEmulatorUpdates.remindLater(activity, p.emulator.id)
                startAndroid(p.emulator, p.rom)
            }
            prompt = null
        },
        onPromptDismiss = { prompt = null },
    )

    fun reload() {
        folders = RomFolders.list(activity)
        interval = AndroidEmulatorUpdates.interval(activity)
        lastCheck = AndroidEmulatorUpdates.lastCheck(activity)
        playStore = AndroidEmulatorInstaller.playAvailable(activity)
    }

    fun onResume() {
        reload()
        if (!OfflineMode.enabled(activity) && AndroidEmulatorUpdates.due(activity)) check(manual = false)
    }

    fun addFolder(path: String) {
        if (RomFolders.add(activity, path)) foldersChanged()
    }

    private fun foldersChanged() {
        folders = RomFolders.list(activity)
        onChanged()
    }

    fun check(manual: Boolean) {
        if (checking) return
        checking = true
        val entries = catalog() ?: DesktopCatalog.bundled(activity)
        Thread({
            val found = runCatching { AndroidEmulatorUpdates.check(activity) }.getOrDefault(0)
            runCatching { ContainerEmulatorUpdates.check(activity, entries) }
            ui.post {
                checking = false
                lastCheck = AndroidEmulatorUpdates.lastCheck(activity)
                if (manual) Toast.makeText(
                    activity, if (found > 0) activity.getString(R.string.emu_updates_found, found) else activity.getString(R.string.emu_updates_none),
                    Toast.LENGTH_SHORT,
                ).show()
                onChanged()
            }
        }, "emulator-updates").start()
    }

    private fun versions(e: Library.Emulator, android: Boolean): List<EmulatorReleases.Release> =
        if (android) e.android?.download?.let { EmulatorReleases.versions(it) }.orEmpty()
        else (catalog() ?: DesktopCatalog.bundled(activity)).firstOrNull { it.id == Library.packageId(e.id) }
            ?.let { DesktopCatalog.releases(it) }.orEmpty()

    private fun installAndroid(e: Library.Emulator, release: EmulatorReleases.Release?, pin: Boolean) {
        val app = e.android ?: return
        if (release != null) {
            AndroidEmulatorInstaller.install(activity, app, release, pin)
            return
        }
        val source = app.download ?: return
        Thread({
            val latest = runCatching { EmulatorReleases.latest(source) }.getOrNull()
            ui.post {
                if (latest == null) Toast.makeText(activity, activity.getString(R.string.emu_no_release, app.name), Toast.LENGTH_LONG).show()
                else {
                    AndroidEmulatorUpdates.setLatest(activity, app.id, latest)
                    AndroidEmulatorInstaller.install(activity, app, latest, pin)
                }
            }
        }, "emulator-release").start()
    }

    private fun openAndroid(e: Library.Emulator) {
        val pkg = e.androidInstalled?.pkg ?: return
        val intent = AndroidEmulatorLaunch.openApp(activity, pkg)
        if (intent == null || runCatching { activity.startActivity(intent) }.isFailure) {
            Toast.makeText(activity, activity.getString(R.string.emu_open_failed, e.name), Toast.LENGTH_SHORT).show()
        }
    }

    /** Starts [rom] where the player chose: in DroidDeck's session or in the emulator's Android app, after asking about an update. */
    fun play(rom: Library.Rom) {
        val e = emulators().firstOrNull { it.id == rom.emulatorId } ?: return
        when (romLaunchWith(activity, e, rom)) {
            EmulatorChoices.CONTAINER -> startContainer(e, rom)
            EmulatorChoices.ANDROID -> {
                val app = e.android ?: return
                val update = AndroidEmulatorUpdates.toAsk(activity, app, e.androidInstalled)
                if (update != null) prompt = EmulatorUpdatePrompt(e, update, rom)
                else startAndroid(e, rom)
            }
            else -> {}
        }
    }

    private fun startAndroid(e: Library.Emulator, rom: Library.Rom) {
        val app = e.android ?: return
        val pkg = e.androidInstalled?.pkg ?: return
        val game = AndroidEmulatorLaunch.Game(rom.hostPath.takeIf { rom.isFile }, RomPlatforms.byId(rom.platform), rom.titleId)
        if (!AndroidEmulatorLaunch.start(activity, app, pkg, game)) {
            Toast.makeText(activity, activity.getString(R.string.emu_open_failed, e.name), Toast.LENGTH_SHORT).show()
        }
    }
}
