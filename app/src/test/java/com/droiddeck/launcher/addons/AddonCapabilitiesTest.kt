package com.droiddeck.launcher.addons

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.addons.events.EventBus
import com.droiddeck.addons.format.Archive
import com.droiddeck.addons.format.Origin
import com.droiddeck.addons.format.PackageVerifier
import com.droiddeck.addons.format.TrustStore
import com.droiddeck.addons.runtime.AddonHost
import com.droiddeck.addons.runtime.AddonInstance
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
import java.security.MessageDigest

/** `app.packages`, `app.downloads`, `app.folders` and `app.library` as a script sees them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AddonCapabilitiesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val host = object : AddonHost { override val appVersion = "1.0.0" }
    private val payload = "file contents".toByteArray()
    private val payloadSha = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
    private val fetched = mutableListOf<String>()

    private val downloads = DownloadsCapability(ctx) { url, target, _, sha, _, progress ->
        fetched += url
        target.parentFile?.mkdirs()
        target.writeBytes(payload)
        progress(1f)
        sha == null || sha == payloadSha
    }

    private val storage by lazy { tmp.newFolder("storage") }
    private val asked = mutableListOf<AddonPrompts.Folder>()
    private var choose: (AddonPrompts.Folder) -> File? = { it.suggested }
    private val plans = mutableListOf<String>()
    private val games = mutableListOf<LibraryCapability.Game>()
    private val folders by lazy { FoldersCapability(ctx, storageRoot = { storage }, ask = { r -> asked += r; r.answer(choose(r)) }, games = { games.toList() }) }
    private val library by lazy {
        LibraryCapability(ctx, object : LibraryCapability.Source {
            override fun installed() = games.toList()
            override fun owned() = listOf(
                com.droiddeck.launcher.stores.CatalogItem(com.droiddeck.launcher.stores.Store.GOG, "1207658930", "Owned Game", null, owned = true),
                com.droiddeck.launcher.stores.CatalogItem(com.droiddeck.launcher.stores.Store.STEAM, "70", "Owned on Steam", null, owned = true),
            )
            override fun steamPlan(appId: Int, os: String, branch: String): Map<String, Any?> {
                plans += "$appId|$os|$branch"
                return mapOf("downloadBytes" to 10L, "installBytes" to 20L, "buildId" to 3L, "branches" to emptyList<Any>(), "error" to null)
            }
        })
    }

    private fun js(f: File) = f.path.replace('\\', '/')

    private fun instance(main: String, permissions: List<String>, grants: Set<String> = permissions.toSet(), extra: String = ""): AddonInstance {
        val dir = tmp.newFolder()
        val perms = permissions.joinToString(",") { "\"$it\"" }
        File(dir, "manifest.json").writeText(
            """{"id":"test.caps","name":"Caps","version":"1.0.0","apiVersion":1,"entryPoint":"scripts/main.js",
               "permissions":[$perms]${if ("network" in permissions) ""","network":{"hosts":["files.example.com"]}""" else ""}$extra}""",
        )
        File(dir, "scripts").mkdirs()
        File(dir, "scripts/main.js").writeText(main)
        val pkg = PackageVerifier.verify(Archive.scan(dir), Origin.DEVELOPER, TrustStore.EMPTY, developerMode = true)
        return AddonInstance(pkg, tmp.newFolder(), host, listOf(PackagesCapability(ctx), downloads, folders, library), { grants }, EventBus())
    }

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            if (System.currentTimeMillis() > end) fail("timed out waiting for $what")
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test fun packagesDescribeInstalledApps() = runBlocking {
        shadowOf(ctx.packageManager).setInstallSourceInfo(ctx.packageName, "com.example.store", "com.example.store")
        val a = instance(
            """
            exports.onLoad = function () {
                return app.packages.info(["${ctx.packageName}", "com.example.missing"]).then(function (list) {
                    app.state.update({ names: list.map(function (p) { return p.name; }), abis: app.packages.abis().length > 0, installer: list[0].installer });
                    return app.packages.info(["not a package"]).catch(function (e) { app.state.update({ bad: e.message }); });
                });
            };
            """,
            listOf("packages.query"),
        )
        a.load()
        assertEquals(listOf(ctx.packageName), a.state.root["names"])
        assertEquals("com.example.store", a.state.root["installer"])
        assertEquals(true, a.state.root["abis"])
        assertEquals("'not a package' is not a package name", a.state.root["bad"])
        a.unload()
    }

    @Test fun permissionsGuardPackages() = runBlocking {
        val a = instance(
            """
            exports.onLoad = function () {
                var r = {};
                try { app.packages.launch("com.example.app"); } catch (e) { r.launch = e.message; }
                try { app.packages.uninstall("com.example.app"); } catch (e) { r.uninstall = e.message; }
                app.state.update(r);
                return app.packages.info([]).catch(function (e) { app.state.update({ info: e.message }); });
            };
            """,
            listOf("packages.query", "packages.launch"), grants = setOf("packages.launch"),
        )
        a.load()
        assertEquals("the permission 'packages.install' is not declared in manifest.json", a.state.root["uninstall"])
        assertTrue(a.state.root["launch"] == null)
        assertEquals("the permission 'packages.query' was not granted", a.state.root["info"])
        a.unload()
    }

    @Test fun fetchQueuesARowAndReportsIt() = runBlocking {
        val a = instance(
            """
            exports.onLoad = function () {
                app.events.on("downloads.changed", function (s) { app.state.set("last", s.state); app.state.set("lastKey", s.key); });
            };
            exports.start = function () {
                return app.downloads.fetch({ key: "data", label: "Data", url: "https://files.example.com/a.bin", sha256: "$payloadSha", size: ${payload.size}, to: "cache/a.bin" })
                    .then(function (r) { app.state.update({ path: r.path, size: r.size, rows: app.downloads.list().length, status: app.downloads.status("data").state }); });
            };
            exports.wrong = function () {
                return app.downloads.fetch({ key: "bad", url: "https://files.example.com/b.bin", sha256: "${"0".repeat(64)}", to: "b.bin" })
                    .catch(function (e) { app.state.update({ wrong: e.message }); });
            };
            exports.refused = function () {
                return Promise.all([["host", "https://elsewhere.example.org/x"], ["http", "http://files.example.com/x"]].map(function (c) {
                    return app.downloads.fetch({ key: c[0], url: c[1], to: "x" }).catch(function (e) { app.state.set(c[0], e.message); });
                }));
            };
            """,
            listOf("downloads", "network"),
        )
        a.load()
        a.call("start")
        until("the fetch") { a.state.root["path"] != null }
        assertEquals("cache/a.bin", a.state.root["path"])
        assertEquals(payload.size.toLong(), a.state.root["size"])
        assertEquals("installed", a.state.root["status"])
        assertEquals("file contents", a.files.read("cache/a.bin"))
        until("the last event") { a.state.root["last"] == "installed" }
        assertEquals("data", a.state.root["lastKey"])
        assertEquals(listOf("https://files.example.com/a.bin"), fetched)

        a.call("wrong")
        until("the failure") { a.state.root["wrong"] != null }
        assertEquals("the download failed", a.state.root["wrong"])
        a.call("refused")
        until("the refusals") { a.state.root["http"] != null }
        assertEquals("downloads.fetch: the host elsewhere.example.org is not listed under network.hosts", a.state.root["host"])
        assertEquals("downloads.fetch: only https URLs are allowed", a.state.root["http"])
        a.unload()
    }

    @Test fun foldersNeedTheUsersConfirmation() = runBlocking {
        val game = File(storage, "Games/Old Game").apply { mkdirs() }
        File(game, "Data").mkdirs()
        File(game, "Data/MAIN.PAK").writeText("pak")
        File(game, "readme.txt").writeText("hi")
        val ports = File(storage, "Ports/Old Game")
        val a = instance(
            """
            exports.denied = function () {
                try { app.folders.stat("${js(game)}"); } catch (e) { app.state.set("denied", e.message); }
                return app.folders.pick({ suggested: "${js(tmp.newFolder("elsewhere"))}" }).catch(function (e) { app.state.set("outside", e.message); });
            };
            exports.grant = function () {
                return app.folders.pick({ title: "The game", suggested: "${js(game)}" }).then(function (source) {
                    return app.folders.pick({ suggested: "${js(ports)}" }).then(function (target) {
                        return Promise.all([app.folders.locate(source, "data/main.pak"), app.folders.holds(source, ["readme.txt", "missing"])]).then(function (r) {
                            app.state.update({ source: source, target: target, found: r[0], holds: r[1], granted: app.folders.granted().length });
                        });
                    });
                });
            };
            exports.copy = function () {
                return app.folders.copy({ key: "data", label: "Data", source: "${js(game)}", target: "${js(ports)}", only: ["data/main.pak"] })
                    .then(function (r) { app.state.set("copied", r.path); return app.folders.list("${js(ports)}"); })
                    .then(function (list) { app.state.set("listed", list.map(function (e) { return e.name + ":" + e.kind; }).join(",")); });
            };
            exports.move = function () {
                return app.folders.copy({ key: "all", source: "${js(game)}", target: "${js(ports)}/all.zip", zip: true, move: true })
                    .then(function (r) { app.state.update({ zipped: r.path, left: app.folders.stat("${js(game)}/readme.txt") === null }); });
            };
            exports.cancelled = function () {
                return app.folders.pick({ suggested: "${js(File(storage, "Other"))}" }).then(function (p) { app.state.set("cancelled", p === null); });
            };
            """,
            listOf("folders"),
        )
        a.load()
        a.call("denied")
        until("the refusals") { a.state.root["outside"] != null }
        assertEquals("folders.stat: the add-on may not use ${js(game)}; ask with app.folders.pick", a.state.root["denied"])
        assertEquals("folders.pick: suggest a folder on shared storage below ${storage.canonicalPath}", a.state.root["outside"])
        assertTrue(asked.isEmpty())

        a.call("grant")
        until("the grants") { a.state.root["holds"] != null }
        assertEquals("The game", asked.first().title)
        assertEquals(game.canonicalPath, a.state.root["source"])
        assertTrue(File(game, "Data/MAIN.PAK").canonicalPath.equals(a.state.root["found"] as String, ignoreCase = true))
        assertEquals(listOf("readme.txt"), a.state.root["holds"])
        assertEquals(2, (a.state.root["granted"] as Number).toInt())

        a.call("copy")
        until("the copy") { a.state.root["listed"] != null }
        assertEquals("pak", File(ports, "MAIN.PAK").readText())
        assertEquals("main.pak:file", (a.state.root["listed"] as String).lowercase())

        a.call("move")
        until("the move") { a.state.root["zipped"] != null }
        assertEquals(true, a.state.root["left"])
        java.util.zip.ZipFile(File(ports, "all.zip")).use { z -> assertEquals(setOf("data/main.pak", "readme.txt"), z.entries().asSequence().map { it.name.lowercase() }.toSet()) }

        choose = { null }
        a.call("cancelled")
        until("the cancel") { a.state.root["cancelled"] != null }
        assertEquals(true, a.state.root["cancelled"])
        a.unload()
    }

    @Test fun copiesHoldTheirFoldersAndNameWhereAMoveCameFrom() = runBlocking {
        val game = File(storage, "Steam/common/Game").apply { mkdirs() }
        File(game, "Data").mkdirs()
        File(game, "Data/MAIN.PAK").writeText("pak")
        File(game, "readme.txt").writeText("hi")
        games += LibraryCapability.Game("steam", "220", "Game", game, 5L, null)
        val ports = File(storage, "Ports/Game")
        val a = instance(
            """
            function fail(name) { return function (e) { app.state.set(name, e.message); }; }
            exports.grant = function () {
                return app.folders.pick({ suggested: "${js(game)}" }).then(function () { return app.folders.pick({ suggested: "${js(ports)}" }); })
                    .then(function () { app.state.set("granted", true); });
            };
            exports.busy = function () {
                return app.folders.copy({ key: "busy", source: "${js(game)}", target: "${js(ports)}", only: ["readme.txt"] }).catch(fail("busy"));
            };
            exports.folder = function () {
                return app.folders.copy({ key: "folder", source: "${js(game)}", target: "${js(ports)}", only: ["Data"], oneFile: true }).catch(fail("folder"));
            };
            exports.entries = function () {
                return app.folders.copy({ key: "zip", source: "${js(game)}", target: "${js(ports)}/data.zip", zip: true })
                    .then(function (r) { app.state.set("copyOrigin", r.origin); return app.folders.zipEntries(r.path); })
                    .then(function (list) {
                        app.state.set("entries", list.map(function (e) { return e.name.toLowerCase() + ":" + e.size; }).sort().join(","));
                        return app.folders.zipEntries("${js(game)}/readme.txt");
                    }).catch(fail("notZip"));
            };
            exports.one = function () {
                return app.folders.copy({ key: "one", source: "${js(game)}", target: "${js(ports)}", only: ["readme.txt"], oneFile: true, move: true })
                    .then(function (r) { app.state.update({ one: r.path, origin: r.origin }); });
            };
            exports.again = function () {
                return app.folders.copy({ key: "again", source: "${js(game)}", target: "${js(ports)}", only: ["readme.txt"], oneFile: true, move: true })
                    .then(function (r) { app.state.set("again", r.path); });
            };
            exports.all = function () {
                return app.folders.copy({ key: "all", source: "${js(game)}", target: "${js(ports)}/all", move: true })
                    .then(function (r) { app.state.set("all", r.origin); });
            };
            """,
            listOf("folders"),
        )
        a.load()
        a.call("grant")
        until("the grants") { a.state.root["granted"] != null }

        AddonJobs.holding(listOf(File(ports, "inner")), "busy") {
            a.call("busy")
            until("the refused copy") { a.state.root["busy"] != null }
        }
        assertEquals(ctx.getString(com.droiddeck.launcher.R.string.addons_folder_busy), a.state.root["busy"])
        a.call("folder")
        until("the refused folder") { a.state.root["folder"] != null }
        assertTrue(a.state.root["folder"].toString(), "is a folder, not a file" in a.state.root["folder"].toString())

        a.call("entries")
        until("the entries") { a.state.root["notZip"] != null }
        assertEquals(null, a.state.root["copyOrigin"])
        assertEquals("data/main.pak:3,readme.txt:2", a.state.root["entries"])
        assertEquals("folders.zipEntries: ${File(game, "readme.txt").canonicalPath} is not a ZIP archive", a.state.root["notZip"])

        a.call("one")
        until("the move") { a.state.root["one"] != null }
        assertEquals(File(ports, "readme.txt").canonicalPath, a.state.root["one"])
        assertEquals(mapOf("store" to "steam", "id" to "220", "whole" to false), a.state.root["origin"])
        assertTrue(!File(game, "readme.txt").exists())
        a.call("again")
        until("the repeated move") { a.state.root["again"] != null }
        assertEquals("hi", File(ports, "readme.txt").readText())
        a.call("all")
        until("the whole move") { a.state.root["all"] != null }
        assertEquals(mapOf("store" to "steam", "id" to "220", "whole" to true), a.state.root["all"])
        assertEquals("pak", File(ports, "all/Data/MAIN.PAK").readText())
        a.unload()
    }

    @Test fun libraryListsGamesAndGrantsTheirFolders() = runBlocking {
        val folder = File(tmp.newFolder("steamapps"), "common/Game").apply { mkdirs() }
        File(folder, "game.exe").writeText("exe")
        games += LibraryCapability.Game("steam", "220", "Game", folder, 5L, null)
        val a = instance(
            """
            exports.list = function () {
                return app.library.games().then(function (list) {
                    var installed = list.filter(function (g) { return g.installed; })[0];
                    return app.folders.locate(installed.folder, "GAME.EXE").then(function (exe) {
                        app.state.update({ titles: list.map(function (g) { return g.store + ":" + g.title; }), exe: exe });
                    });
                });
            };
            exports.plan = function () {
                return app.library.steamPlan(220).then(function (p) {
                    return app.library.steamPlan("220", "windows", "public").then(function () { app.state.set("bytes", p.downloadBytes); });
                });
            };
            exports.export = function () {
                return app.library.export({ key: "x", store: "steam", id: "220", target: "${js(storage)}" }).catch(function (e) { app.state.set("export", e.message); });
            };
            exports.manage = function () {
                try { app.library.install("gog", "1207658930"); } catch (e) { app.state.set("install", e.message); }
            };
            """,
            listOf("library.read", "folders", "downloads"),
        )
        a.load()
        a.call("list")
        until("the games") { a.state.root["exe"] != null }
        assertEquals(listOf("steam:Game", "gog:Owned Game", "steam:Owned on Steam"), a.state.root["titles"])
        assertTrue(File(folder, "game.exe").canonicalPath.equals(a.state.root["exe"] as String, ignoreCase = true))

        a.call("plan")
        until("the plan") { a.state.root["bytes"] != null }
        assertEquals(10L, (a.state.root["bytes"] as Number).toLong())
        assertEquals(listOf("220|windows|public"), plans)

        a.call("export")
        until("the refused export") { a.state.root["export"] != null }
        assertEquals("library.export: the add-on may not use ${js(storage)}; ask with app.folders.pick", a.state.root["export"])
        a.call("manage")
        until("the refused install") { a.state.root["install"] != null }
        assertEquals("the permission 'library.manage' is not declared in manifest.json", a.state.root["install"])
        a.unload()
    }

    @Test fun gamePagesAskForButtons() = runBlocking {
        val main = """
            exports.actions = function (game) {
                if (game.steamAppId !== 220) return [];
                return Promise.resolve([{ label: "Port for " + game.title, screen: "ui/port.json", params: { id: "hl" } }, { label: "" }]);
            };
            """
        val a = instance(main, listOf("library.read"), extra = ""","exports":["actions"],"gameActions":"actions"""")
        val off = instance(main, listOf("library.read"), grants = emptySet(), extra = ""","exports":["actions"],"gameActions":"actions"""")
        a.load()
        off.load()
        val found = AddonGameActions.ask(mapOf("store" to "steam", "id" to "220", "title" to "Half-Life", "steamAppId" to 220), listOf(a, off))
        assertEquals(listOf("Port for Half-Life"), found.map { it.label })
        assertEquals("ui/port.json", found.single().screen)
        assertEquals(mapOf("id" to "hl"), found.single().params)
        assertTrue(AddonGameActions.ask(mapOf("title" to "Other"), listOf(a)).isEmpty())
        a.unload()
        off.unload()
    }
}
