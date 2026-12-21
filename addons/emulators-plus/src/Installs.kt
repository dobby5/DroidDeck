// Installing, updating and removing emulators: Android apps from their projects' downloads through the Downloads tab,
// checked against the signing keys the catalog lists, AppImages through DroidDeck's package installer, and DroidDeck's
// own emulators from its package list.
import com.droiddeck.addon.app
import com.droiddeck.addon.await

object Installs {
    fun apkKey(id: String) = "apk-$id"

    /** Downloads and installs [emu]'s Android app: [release], or the newest when null; [pin] keeps that version. */
    suspend fun android(emu: Emu, release: Release?, pin: Boolean) {
        val a = emu.android ?: return
        val source = a.download ?: return
        if (!a.canDownload) return
        if (!app.packages.canInstall()) {
            app.packages.allowInstalls()
            return
        }
        val build = release ?: Updates.latest(a.id) ?: Releases.latest(source)
        if (build == null) {
            app.ui.toast(t(Strings.emu_no_release, a.name))
            return
        }
        try {
            val done = app.downloads.installApk(
                key = apkKey(a.id), url = build.url, label = t(Strings.emu_job_apk, a.name, build.version),
                size = build.size.takeIf { it > 0 }, cover = a.icon?.takeIf { it.startsWith("https://") && !it.endsWith(".svg") },
                sha256 = build.sha256, expectSigners = a.signers.toList(),
            ).await()
            val info = app.packages.info(listOf(done.packageName)).await().firstOrNull()
            Updates.setRecord(done.packageName, build, info?.updatedAt ?: 0.0)
            Updates.setPinned(a.id, if (pin) build.version else null)
        } catch (e: Throwable) {
            app.ui.toast(t(Strings.emu_install_refused, a.name, message(e)))
        }
        State.refreshInstalled()
    }

    fun cancelAndroid(emu: Emu) { emu.android?.let { app.downloads.cancel(apkKey(it.id)) } }

    fun googlePlay(emu: Emu) {
        val a = emu.android ?: return
        app.packages.openStore(a.play ?: a.packages.first())
    }

    fun uninstall(emu: Emu) { emu.installed?.let { app.packages.uninstall(it.pkg) } }

    /** Installs or updates [emu]'s AppImage: [release], else the catalog's build or the newest release; picking one pins it. */
    suspend fun linux(emu: Emu, release: Release?) {
        val l = emu.linux ?: return launcher(emu)
        if (app.desktop.busy()) {
            app.ui.toast(t(Strings.linux_busy))
            return
        }
        val build = release ?: l.build ?: Updates.linuxLatest(l.id)?.takeIf { it.sha256 != null }
            ?: l.release?.let { s -> Releases.versions(s).firstOrNull { it.sha256 != null } }
        val sha = build?.sha256
        if (build == null || sha == null) {
            app.ui.toast(t(Strings.emu_no_release, l.name))
            return
        }
        State.progress[l.id] = -1
        State.changed()
        try {
            app.desktop.install(l.id, l.name, build.url, sha, build.version, build.size.takeIf { it > 0 }, l.icon, l.category, l.notes.ifEmpty { null }).await()
            Updates.setLinuxPinned(l.id, if (release != null) build.version else null)
        } catch (e: Throwable) {
            app.ui.toast(t(Strings.emu_install_refused, l.name, message(e)))
        }
        State.progress.remove(l.id)
        State.refreshInstalled()
    }

    /** Installs DroidDeck's own build of [emu], as its desktop card would. */
    private suspend fun launcher(emu: Emu) {
        val c = emu.core ?: return
        if (app.desktop.busy()) {
            app.ui.toast(t(Strings.linux_busy))
            return
        }
        State.progress[c.id] = -1
        State.changed()
        try {
            app.emulators.install(c.id).await()
        } catch (e: Throwable) {
            app.ui.toast(t(Strings.emu_install_refused, c.name, message(e)))
        }
        State.progress.remove(c.id)
        State.refreshInstalled()
    }

    suspend fun removeLinux(emu: Emu) {
        val l = emu.linux
        val c = emu.core
        try {
            if (l != null) {
                app.desktop.remove(l.id).await()
                Updates.setLinuxPinned(l.id, null)
            } else if (c != null) {
                app.emulators.remove(c.id).await()
            }
        } catch (e: Throwable) {
            app.ui.toast(message(e))
        }
        State.refreshInstalled()
    }

    /** The versions to pick from, newest first, of [emu]'s Android app when [android], else of its AppImage. */
    suspend fun versions(emu: Emu, android: Boolean): List<Release> {
        if (android) return emu.android?.download?.let { Releases.versions(it) }.orEmpty()
        val l = emu.linux ?: return emptyList()
        val listed = l.release?.let { s -> Releases.versions(s).filter { it.sha256 != null } }.orEmpty()
        return listed.ifEmpty { listOfNotNull(l.build) }
    }

    fun resumeUpdates(emu: Emu, android: Boolean) {
        if (android) Updates.setPinned(emu.id, null) else Updates.setLinuxPinned(emu.id, null)
        State.changed()
    }

    /** Looks for new builds of the installed emulators the add-on updates; returns how many have one. */
    suspend fun check(): Int {
        State.checking = true
        State.changed()
        try {
            for (e in State.emus) {
                val a = e.android
                if (a?.download != null && e.installed != null && !Updates.foreign(e.installed)) Releases.latest(a.download)?.let { Updates.setLatest(a.id, it) }
                val l = e.linux
                if (l?.release != null && e.linuxVersion != null) Releases.versions(l.release).firstOrNull { it.sha256 != null }?.let { Updates.setLinuxLatest(l.id, it) }
            }
            Updates.checked()
        } finally {
            State.checking = false
            State.changed()
        }
        return State.emus.count { androidUpdate(it) != null || linuxUpdate(it) != null }
    }

    fun androidUpdate(emu: Emu): Release? = emu.android?.let { Updates.available(it, emu.installed) }

    fun linuxUpdate(emu: Emu): String? = emu.linux?.let { Updates.linuxAvailable(it, emu.linuxVersion, Updates.linuxPinned(it.id), Updates.linuxLatest(it.id)) }
}
