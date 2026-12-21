package com.droiddeck.launcher.addons

import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Looper
import android.provider.DocumentsContract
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileNotFoundException

/** Reading bytes of picked files, sharing folders with other apps, and starting their activities with content URIs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AddonSharingTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val host = object : AddonHost { override val appVersion = "1.0.0" }
    private val storage by lazy { tmp.newFolder("storage") }
    private val folders by lazy { FoldersCapability(ctx, storageRoot = { storage }, ask = { r -> r.answer(r.suggested) }, games = { emptyList() }) }
    private val started = mutableListOf<Intent>()
    private val granted = mutableListOf<String>()
    private val packages by lazy {
        PackagesCapability(ctx, starter = { started += it }, granter = { pkg, uri, flags ->
            granted += "$pkg $uri ${flags and Intent.FLAG_GRANT_PREFIX_URI_PERMISSION != 0}"
        })
    }
    private lateinit var dataDir: File

    private fun js(f: File) = f.path.replace('\\', '/')

    private fun instance(main: String, permissions: List<String>): AddonInstance {
        val dir = tmp.newFolder()
        File(dir, "manifest.json").writeText(
            """{"id":"test.share","name":"Share","version":"1.0.0","apiVersion":1,"entryPoint":"scripts/main.js",
               "permissions":[${permissions.joinToString(",") { "\"$it\"" }}]}""",
        )
        File(dir, "scripts").mkdirs()
        File(dir, "scripts/main.js").writeText(main)
        val pkg = PackageVerifier.verify(Archive.scan(dir), Origin.DEVELOPER, TrustStore.EMPTY, developerMode = true)
        dataDir = tmp.newFolder()
        return AddonInstance(pkg, dataDir, host, listOf(packages, folders), { permissions.toSet() }, EventBus())
    }

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            if (System.currentTimeMillis() > end) fail("timed out waiting for $what")
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test fun bytesOfAPickedFileArriveAsABinaryStringAndExtractIntoTheAddonsFiles() = runBlocking {
        val dir = File(storage, "Games").apply { mkdirs() }
        File(dir, "game.bin").writeBytes(ByteArray(300) { it.toByte() })
        val a = instance(
            """
            exports.read = function () {
                return app.folders.pick({ suggested: "${js(dir)}" }).then(function (d) {
                    return app.folders.bytes(d + "/game.bin", 254, 4);
                }).then(function (s) {
                    var codes = [];
                    for (var i = 0; i < s.length; i++) codes.push(s.charCodeAt(i));
                    app.state.set("codes", codes.join(","));
                    return app.folders.extract("${js(dir)}/game.bin", 10, 5, "icons/part.bin");
                }).then(function (n) {
                    app.state.set("copied", n);
                    return app.folders.bytes("${js(dir)}/game.bin", 0, 2 * 1024 * 1024).catch(function (e) { app.state.set("tooMuch", e.message); });
                });
            };
            """,
            listOf("folders"),
        )
        a.load()
        a.call("read")
        until("the reads") { a.state.root["tooMuch"] != null }
        assertEquals("254,255,0,1", a.state.root["codes"])
        assertEquals(5L, a.state.root["copied"])
        assertEquals(listOf<Byte>(10, 11, 12, 13, 14), a.files.resolve("icons/part.bin").readBytes().toList())
        assertEquals("folders.bytes reads from offset 0 or later, at most 1048576 bytes", a.state.root["tooMuch"])
        a.unload()
    }

    @Test fun aWalkListsTheTreeAndLeavesOutWhatItIsTold() = runBlocking {
        val dir = File(storage, "Library").apply { mkdirs() }
        File(dir, "A/B/C").mkdirs()
        File(dir, "A/one.txt").writeText("1")
        File(dir, "A/B/two.txt").writeText("22")
        File(dir, "A/B/C/three.txt").writeText("333")
        File(dir, "Saves").mkdirs()
        File(dir, "Saves/slot.dat").writeText("x")
        File(dir, ".hidden").writeText("x")
        File(dir, "Bundle/MARKER").apply { parentFile!!.mkdirs() }.writeText("x")
        File(dir, "Bundle/inner.txt").writeText("x")
        val a = instance(
            """
            exports.walk = function () {
                function list(w) { return w.entries.map(function (e) { return e.path + (e.sealed ? "!" : "") + ":" + e.size; }).join(","); }
                var options = { skip: ["saves"], skipInside: ["MARKER"] };
                return app.folders.pick({ suggested: "${js(dir)}" }).then(function (d) {
                    options.depth = 2;
                    return app.folders.walk(d, options).then(function (w) {
                        app.state.set("shallow", list(w));
                        options.depth = 3;
                        return app.folders.walk(d, options);
                    });
                }).then(function (w) {
                    app.state.set("deep", list(w));
                    return app.folders.walk("${js(dir)}", { limit: 2 });
                }).then(function (w) {
                    app.state.update({ cut: w.entries.length, truncated: w.truncated });
                });
            };
            """,
            listOf("folders"),
        )
        a.load()
        a.call("walk")
        until("the walks") { a.state.root["truncated"] != null }
        assertEquals("A:0,A/B:0,A/one.txt:1,Bundle!:0", a.state.root["shallow"])
        assertEquals("A:0,A/B:0,A/B/C:0,A/B/two.txt:2,A/one.txt:1,Bundle!:0", a.state.root["deep"])
        assertEquals(2L, a.state.root["cut"])
        assertEquals(true, a.state.root["truncated"])
        a.unload()
    }

    @Test fun aSharedFolderHandsItsFilesToAnotherAppsActivity() = runBlocking {
        val roms = File(storage, "ROMs").apply { mkdirs() }
        val game = File(roms, "Disc 1.cue").apply { writeText("FILE") }
        val a = instance(
            """
            exports.share = function () {
                return app.folders.pick({ suggested: "${js(roms)}" }).then(function (d) {
                    app.folders.share(d, "Games");
                    app.state.update({
                        shared: app.folders.shared().map(function (s) { return s.label; }).join(","),
                        document: app.folders.uri(d + "/Disc 1.cue"),
                        file: app.folders.uri(d + "/Disc 1.cue", "file"),
                    });
                });
            };
            exports.start = function () {
                var r = {};
                r.started = app.packages.start({
                    component: "org.example.emu/.Main", action: "android.intent.action.VIEW",
                    data: app.state.get("document"), flags: ["CLEAR_TASK"],
                    extras: [{ key: "path", type: "string", value: app.state.get("file") }, { key: "fast", type: "bool", value: true }],
                });
                try { app.packages.start({ package: "org.example.emu", data: "content://elsewhere/doc" }); } catch (e) { r.foreign = e.message; }
                try { app.packages.start({ package: "${ctx.packageName}" }); } catch (e) { r.own = e.message; }
                app.state.update(r);
            };
            exports.hidden = function () {
                try { app.packages.start({ package: "org.example.emu" }); } catch (e) { app.state.set("hidden", e.message); }
            };
            """,
            listOf("folders", "files.share", "packages.launch"),
        )
        a.load()
        a.call("share")
        until("the share") { a.state.root["file"] != null }
        assertEquals("Games", a.state.root["shared"])
        val document = Uri.parse(a.state.root["document"] as String)
        assertEquals(AddonShares.documentsAuthority(ctx), document.authority)
        assertEquals(game.canonicalPath, File(DocumentsContract.getDocumentId(document)).canonicalPath)
        assertEquals(roms.canonicalPath, File(DocumentsContract.getTreeDocumentId(document)).canonicalPath)
        assertEquals(game.canonicalPath, File(Uri.parse(a.state.root["file"] as String).path!!).canonicalPath)

        a.call("hidden")
        until("the refusal") { a.state.root["hidden"] != null }
        assertEquals("packages.start works only while one of the add-on's screens is open", a.state.root["hidden"])

        a.current = "test.share:s1"
        a.call("start")
        until("the start") { a.state.root["started"] != null }
        assertEquals("started", a.state.root["started"])
        val intent = started.single()
        assertEquals("org.example.emu.Main", intent.component?.className)
        assertEquals(document, intent.data)
        assertTrue(intent.getBooleanExtra("fast", false))
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue("org.example.emu $document false" in granted)
        assertTrue("org.example.emu ${AddonShares.treeUri(ctx, roms.canonicalPath)} true" in granted)
        assertTrue(granted.any { it.startsWith("org.example.emu content://${AddonShares.filesAuthority(ctx)}") })
        assertEquals("packages.start: only content URIs from app.folders.uri can be handed over", a.state.root["foreign"])
        assertEquals("packages.start cannot start DroidDeck's own activities", a.state.root["own"])
        a.unload()
    }

    @Test fun theProvidersServeOnlySharedFoldersThatAreStillGranted() {
        val roms = File(storage, "ROMs").apply { mkdirs() }
        File(roms, "Game.iso").writeText("iso")
        val other = File(storage, "Private").apply { mkdirs() }
        File(other, "secret.txt").writeText("no")
        val data = tmp.newFolder("data")
        File(data, FolderGrants.FILE).writeText(org.json.JSONArray(listOf(roms.canonicalPath)).toString())
        AddonShares.write(File(data, AddonShares.FILE), listOf(roms.canonicalPath to "Games", other.canonicalPath to "Private"))
        val shares = AddonShares { listOf(AddonShares.Owner("test.share", data)) }
        assertEquals(listOf("Games"), shares.all().map { it.label })

        val info = ProviderInfo().apply {
            authority = AddonShares.documentsAuthority(ctx); exported = true; grantUriPermissions = true
            readPermission = android.Manifest.permission.MANAGE_DOCUMENTS; writePermission = android.Manifest.permission.MANAGE_DOCUMENTS
        }
        val provider = Robolectric.buildContentProvider(AddonDocumentsProvider::class.java).create(info).get()
        provider.shares = { shares }
        provider.queryRoots(null).use { c ->
            assertEquals(1, c.count)
            c.moveToFirst()
            assertEquals("Games", c.getString(c.getColumnIndexOrThrow(DocumentsContract.Root.COLUMN_TITLE)))
        }
        provider.queryChildDocuments(roms.canonicalPath, null, null as String?).use { c ->
            c.moveToFirst()
            assertEquals("Game.iso", c.getString(c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)))
        }
        assertTrue(provider.isChildDocument(roms.canonicalPath, File(roms, "Game.iso").canonicalPath))
        try {
            provider.openDocument(File(other, "secret.txt").canonicalPath, "r", null)
            fail("a folder that is no longer granted was served")
        } catch (_: FileNotFoundException) {
        }

        val files = AddonFileProvider().apply { this.shares = { shares } }
        files.openFile(AddonShares.fileUri(ctx, File(roms, "Game.iso")), "r").use { assertEquals(3L, it.statSize) }
        try {
            files.openFile(AddonShares.fileUri(ctx, File(other, "secret.txt")), "r")
            fail("a file outside the shares was served")
        } catch (_: FileNotFoundException) {
        }
        assertNull(shares.owner(File(other, "secret.txt")))
    }
}
