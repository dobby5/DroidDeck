package com.droiddeck.launcher.addons

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.addons.events.EventBus
import com.droiddeck.addons.format.Archive
import com.droiddeck.addons.format.Origin
import com.droiddeck.addons.format.PackageVerifier
import com.droiddeck.addons.format.TrustStore
import com.droiddeck.addons.runtime.AddonHost
import com.droiddeck.addons.runtime.AddonInstance
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.runtime.DesktopCatalog
import com.droiddeck.launcher.session.SessionService
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** `app.entries`, `app.session`, `app.emulators` and `app.desktop` as a script sees them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AddonShelvesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val host = object : AddonHost { override val appVersion = "1.0.0" }
    private val storage by lazy { tmp.newFolder("storage") }
    private val folders by lazy { FoldersCapability(ctx, storageRoot = { storage }, ask = { r -> r.answer(r.suggested) }, games = { emptyList() }) }

    private val published = mutableListOf<Triple<String, List<AddonEntries.Item>, String?>>()
    private val entries = EntriesCapability { _, shelf, items, label -> published += Triple(shelf, items, label) }

    private val launched = mutableListOf<Intent>()
    private var sessionRunning = false
    private val session by lazy { SessionCapability(ctx, launch = { launched += it }, running = { sessionRunning }) }
    private val launcherPackages = mutableListOf<String>()
    private val emulators by lazy {
        EmulatorsCapability(ctx, session, emulators = {
            listOf(
                Library.EmulatorInfo("duckstation", "DuckStation", "PS1", "/opt/appimages/duckstation.AppImage", "duckstation" in present, setOf("cue", "chd"), listOf("ps1"), false),
                Library.EmulatorInfo("cemu", "Cemu", "Wii U", "/opt/appimages/cemu.AppImage", "cemu" in present, setOf("wua"), listOf("wiiu"), false),
            )
        }, romsDir = { File(storage, "ROMs").path }, packages = object : EmulatorsCapability.Packages {
            override fun catalog() = listOf(DesktopCatalog.Entry("cemu", "Cemu", 1, "2.6", "appimage", "https://launcher.example.com/cemu.AppImage", "b".repeat(64), 0L, "", "cemu", "Game"))
            override fun install(entry: DesktopCatalog.Entry, progress: (String, Int) -> Unit): String? {
                progress("Downloading", 40)
                launcherPackages += "install ${entry.id} ${entry.url}"
                present[entry.id] = entry.version
                return null
            }
            override fun remove(entry: DesktopCatalog.Entry) {
                launcherPackages += "remove ${entry.id}"
                present.remove(entry.id)
            }
        }, busy = { sessionRunning })
    }

    private val installs = mutableListOf<String>()
    private val present = mutableMapOf("duckstation" to "1")
    private val desktop = DesktopCapability(ctx, installer = object : DesktopCapability.Installer {
        override fun installed(id: String) = present[id]
        override fun install(entry: DesktopCatalog.Entry, progress: (String, Int) -> Unit): String? {
            progress("Downloading", 50)
            installs += "${entry.id} ${entry.url} ${entry.sha256}"
            present[entry.id] = entry.version
            return null
        }
        override fun remove(entry: DesktopCatalog.Entry) { present.remove(entry.id) }
    }, busy = { sessionRunning })

    private fun instance(main: String, permissions: List<String>, files: Map<String, String> = emptyMap()): AddonInstance {
        val dir = tmp.newFolder()
        val network = if ("network" in permissions) ",\"network\":{\"hosts\":[\"builds.example.com\"]}" else ""
        File(dir, "manifest.json").writeText(
            """{"id":"test.shelves","name":"Shelves","version":"1.0.0","apiVersion":1,"entryPoint":"scripts/main.js",
               "permissions":[${permissions.joinToString(",") { "\"$it\"" }}]$network}""",
        )
        (mapOf("scripts/main.js" to main) + files).forEach { (path, text) -> File(dir, path).apply { parentFile!!.mkdirs() }.writeText(text) }
        val pkg = PackageVerifier.verify(Archive.scan(dir), Origin.DEVELOPER, TrustStore.EMPTY, developerMode = true)
        return AddonInstance(pkg, tmp.newFolder(), host, listOf(folders, entries, session, emulators, desktop), { permissions.toSet() }, EventBus())
    }

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            if (System.currentTimeMillis() > end) fail("timed out waiting for $what")
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test fun entriesReachTheLibraryAndTheDesktopWithTheirImages() = runBlocking {
        val a = instance(
            """
            exports.onLoad = function () {
                app.entries.set("library", [
                    { id: "game-1", title: "Game", screen: "ui/game.json", params: { n: 1 }, image: "@asset:assets/cover.png", group: "PS1", badge: "PS1" },
                    { id: "game-2", title: "Other", screen: "ui/game.json", image: "file:covers/2.png", installed: false },
                ], { label: "Retro" });
                app.entries.set("desktop", [{ id: "emu", title: "Emu", action: "openEmu", emulator: "duckstation", progress: 140 }]);
                var r = {};
                try { app.entries.set("library", [{ id: "x", title: "X", screen: "ui/none.json" }]); } catch (e) { r.screen = e.message; }
                try { app.entries.set("library", [{ id: "x", title: "X", screen: "ui/game.json", image: "https://example.com/a.png" }]); } catch (e) { r.remote = e.message; }
                try { app.entries.set("library", [{ id: "x", title: "X", screen: "ui/game.json", image: "package:org.example.emu" }]); } catch (e) { r.icon = e.message; }
                try { app.entries.set("shelf", []); } catch (e) { r.shelf = e.message; }
                app.state.update(r);
            };
            """,
            listOf("library.entries"),
            files = mapOf("ui/game.json" to """{"type": "Screen", "children": []}""", "assets/cover.png" to "png"),
        )
        a.load()
        val (shelf, items, label) = published[0]
        assertEquals("library", shelf)
        assertEquals("Retro", label)
        assertEquals(listOf("addon:test.shelves:game-1", "addon:test.shelves:game-2"), items.map { it.key })
        assertEquals("assets/cover.png", (items[0].image as File).name.let { "assets/$it" })
        assertEquals(mapOf("n" to 1L), items[0].params)
        assertEquals("PS1", items[0].group)
        assertEquals(false, items[1].installed)
        assertEquals("2.png", (items[1].image as File).name)
        val card = published[1].second.single()
        assertEquals("duckstation", card.emulator)
        assertEquals(100, card.progress)
        assertEquals("openEmu", card.action)
        assertEquals("entries.set: the screen 'ui/none.json' is not in the package", a.state.root["screen"])
        assertEquals("entries.set: save a remote image with app.net.request(save = …) and show it as file:", a.state.root["remote"])
        assertEquals("the permission 'packages.query' is not declared in manifest.json", a.state.root["icon"])
        assertEquals("entries.set: the shelf is 'library' or 'desktop'", a.state.root["shelf"])
        a.unload()
    }

    @Test fun mountsAndProgramsReachTheSession() = runBlocking {
        val card = File(storage, "Card/Games").apply { mkdirs() }
        File(card, "Game.cue").writeText("FILE")
        val cardPath = card.path.replace('\\', '/')
        val a = instance(
            """
            exports.mount = function () {
                return app.folders.pick({ suggested: "$cardPath" }).then(function (d) {
                    var r = { guest: app.session.mount(d, "/mnt/roms/Card/") };
                    try { app.session.mount(d, "/mnt/droiddeck-sd/x"); } catch (e) { r.reserved = e.message; }
                    try { app.session.mount(d, "/root/x"); } catch (e) { r.outside = e.message; }
                    r.inside = app.session.guestPath(d + "/Game.cue");
                    r.mounts = app.session.mounts().length;
                    app.state.update(r);
                });
            };
            exports.run = function () {
                var r = {};
                try { app.session.run({ program: "/opt/appimages/emu.AppImage" }); } catch (e) { r.hidden = e.message; }
                app.state.update(r);
            };
            exports.start = function () {
                var r = {};
                r.ran = app.session.run({ program: "/opt/appimages/emu.AppImage", args: ["-f", "/mnt/roms/Card/Game.cue"], title: "Emu", atPanel: true });
                r.started = app.emulators.start("duckstation", "$cardPath/Game.cue");
                try { app.emulators.start("cemu", "$cardPath/Game.cue"); } catch (e) { r.missing = e.message; }
                r.list = app.emulators.list().map(function (e) { return e.id + ":" + e.installed; }).join(",");
                app.state.update(r);
            };
            exports.busy = function () {
                try { app.session.run({ program: "/opt/appimages/emu.AppImage" }); } catch (e) { app.state.set("busy", e.message); }
            };
            """,
            listOf("folders", "session.mounts", "session.run"),
        )
        a.load()
        a.call("mount")
        until("the mount") { a.state.root["mounts"] != null }
        assertEquals("/mnt/roms/Card", a.state.root["guest"])
        assertEquals("session.mount: the mount point is a path under /mnt/ that DroidDeck does not use itself", a.state.root["reserved"])
        assertEquals("session.mount: the mount point is a path under /mnt/ that DroidDeck does not use itself", a.state.root["outside"])
        assertEquals(1L, a.state.root["mounts"])
        val mounts = AddonMounts { listOf(AddonShares.Owner("test.shelves", a.dataDir)) }
        assertEquals("/mnt/roms/Card/Game.cue", mounts.guestPath(File(card, "Game.cue")))
        assertEquals(File(card, "Game.cue").canonicalPath, mounts.hostPath("/mnt/roms/Card/Game.cue")!!.path.replace('/', File.separatorChar))

        a.call("run")
        until("the refusal") { a.state.root["hidden"] != null }
        assertEquals("session.run works only while one of the add-on's screens is open", a.state.root["hidden"])

        a.current = "test.shelves:s1"
        a.call("start")
        until("the starts") { a.state.root["list"] != null }
        assertEquals(true, a.state.root["ran"])
        assertEquals("/opt/appimages/emu.AppImage", launched[0].getStringExtra(SessionService.EXTRA_PROGRAM))
        assertEquals(SessionService.MODE_RUN, launched[0].getStringExtra(SessionService.EXTRA_MODE))
        assertEquals(listOf("-f", "/mnt/roms/Card/Game.cue"), launched[0].getStringArrayExtra(SessionService.EXTRA_PROGRAM_ARGS)!!.toList())
        assertEquals("Emu", SessionPrograms.title("/opt/appimages/emu.AppImage"))
        assertTrue(SessionPrograms.atPanel("/opt/appimages/emu.AppImage"))
        assertEquals(true, a.state.root["started"])
        assertEquals("/opt/appimages/duckstation.AppImage", launched[1].getStringExtra(SessionService.EXTRA_PROGRAM))
        assertEquals("emulators.start: Cemu is not installed", a.state.root["missing"])
        assertEquals("duckstation:true,cemu:false", a.state.root["list"])

        sessionRunning = true
        a.call("busy")
        until("the busy refusal") { a.state.root["busy"] != null }
        assertEquals("a session is running; end it first", a.state.root["busy"])
        a.unload()
    }

    @Test fun theRomsFolderIsGrantedOnRequest() = runBlocking {
        File(storage, "ROMs").mkdirs()
        val a = instance(
            """
            exports.onLoad = function () {
                var dir = app.emulators.romsFolder();
                app.state.update({ dir: dir, granted: app.folders.granted().length });
            };
            """,
            listOf("folders"),
        )
        a.load()
        assertEquals(File(storage, "ROMs").canonicalPath, a.state.root["dir"])
        assertEquals(1L, a.state.root["granted"])
        a.unload()
    }

    @Test fun desktopPackagesInstallOnlyUnderTheirOwnIds() = runBlocking {
        val sha = "a".repeat(64)
        val a = instance(
            """
            exports.install = function () {
                var progress = [];
                app.events.on("desktop.progress", function (p) { progress.push(p.id + " " + p.percent); });
                return app.desktop.install({ id: "eden", name: "Eden", url: "https://builds.example.com/eden.AppImage", sha256: "$sha", version: "0.1" })
                    .then(function (p) {
                        var r = { program: p.program, progress: progress.join(","), installed: app.desktop.installed().map(function (i) { return i.id; }).join(",") };
                        return app.desktop.install({ id: "duckstation", name: "Mine", url: "https://builds.example.com/d.AppImage", sha256: "$sha" })
                            .catch(function (e) { r.taken = e.message; })
                            .then(function () { return app.desktop.install({ id: "other", name: "Other", url: "https://elsewhere.example.org/o.AppImage", sha256: "$sha" }); })
                            .catch(function (e) { r.host = e.message; })
                            .then(function () { return app.desktop.remove("duckstation"); })
                            .catch(function (e) { r.notMine = e.message; })
                            .then(function () { return app.desktop.remove("eden"); })
                            .then(function (removed) { r.removed = removed; app.state.update(r); });
                    })
                    .catch(function (e) { app.state.set("removed", "failed: " + e.message); });
            };
            """,
            listOf("desktop.packages", "network"),
        )
        a.load()
        a.call("install")
        until("the installs") { a.state.root["removed"] != null }
        assertEquals(true, a.state.root["removed"])
        assertEquals("/opt/appimages/eden.AppImage", a.state.root["program"])
        assertEquals("eden 50", a.state.root["progress"])
        assertEquals("eden", a.state.root["installed"])
        assertEquals(listOf("eden https://builds.example.com/eden.AppImage $sha"), installs)
        assertEquals("desktop.install: the package 'duckstation' belongs to the launcher or another add-on", a.state.root["taken"])
        assertEquals("desktop.install: the host elsewhere.example.org is not listed under network.hosts", a.state.root["host"])
        assertEquals("desktop.remove: the add-on did not install 'duckstation'", a.state.root["notMine"])
        assertTrue("eden" !in present)
        a.unload()
    }

    @Test fun theLaunchersEmulatorsInstallAndGoFromItsOwnPackageList() = runBlocking {
        val a = instance(
            """
            exports.change = function () {
                var r = {}, progress = [];
                app.events.on("emulators.progress", function (p) { progress.push(p.id + " " + p.percent); });
                return app.emulators.install("cemu")
                    .then(function (done) {
                        r.installed = done;
                        r.progress = progress.join(",");
                        r.listed = app.emulators.list().filter(function (e) { return e.installed; }).map(function (e) { return e.id; }).join(",");
                        return app.emulators.install("duckstation");
                    })
                    .catch(function (e) { r.missing = e.message; })
                    .then(function () { return app.emulators.remove("cemu"); })
                    .then(function (removed) { r.removed = removed; return app.emulators.remove("cemu"); })
                    .catch(function (e) { r.gone = e.message; })
                    .then(function () { return app.emulators.install("nope"); })
                    .catch(function (e) { r.unknown = e.message; app.state.update(r); });
            };
            exports.refused = function () {
                app.emulators.install("cemu").catch(function (e) { app.state.set("refused", e.message); });
            };
            """,
            listOf("desktop.packages"),
        )
        a.load()
        a.call("change")
        until("the changes") { a.state.root["unknown"] != null }
        assertEquals(true, a.state.root["installed"])
        assertEquals("cemu 40", a.state.root["progress"])
        assertEquals("duckstation,cemu", a.state.root["listed"])
        assertEquals("emulators.install: the launcher's package list has no DuckStation", a.state.root["missing"])
        assertEquals(true, a.state.root["removed"])
        assertEquals("emulators.remove: Cemu is not installed", a.state.root["gone"])
        assertEquals("emulators.install: there is no emulator 'nope'", a.state.root["unknown"])
        assertEquals(listOf("install cemu https://launcher.example.com/cemu.AppImage", "remove cemu"), launcherPackages)
        sessionRunning = true
        a.call("refused")
        until("the refusal") { a.state.root["refused"] != null }
        assertEquals("emulators.install: wait until no session runs and no other install is busy", a.state.root["refused"])
        a.unload()
        val b = instance("exports.go = function () { app.emulators.install('cemu').catch(function (e) { app.state.set('denied', e.message); }); };", emptyList())
        b.load()
        b.call("go")
        until("the permission refusal") { b.state.root["denied"] != null }
        assertTrue((b.state.root["denied"] as String).contains("desktop.packages"))
        b.unload()
    }
}
