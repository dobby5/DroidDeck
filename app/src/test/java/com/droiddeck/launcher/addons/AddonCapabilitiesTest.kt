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

/** `app.packages` and `app.downloads` as a script sees them. */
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

    private fun instance(main: String, permissions: List<String>, grants: Set<String> = permissions.toSet()): AddonInstance {
        val dir = tmp.newFolder()
        val perms = permissions.joinToString(",") { "\"$it\"" }
        File(dir, "manifest.json").writeText(
            """{"id":"test.caps","name":"Caps","version":"1.0.0","apiVersion":1,"entryPoint":"scripts/main.js",
               "permissions":[$perms]${if ("network" in permissions) ""","network":{"hosts":["files.example.com"]}""" else ""}}""",
        )
        File(dir, "scripts").mkdirs()
        File(dir, "scripts/main.js").writeText(main)
        val pkg = PackageVerifier.verify(Archive.scan(dir), Origin.DEVELOPER, TrustStore.EMPTY, developerMode = true)
        return AddonInstance(pkg, tmp.newFolder(), host, listOf(PackagesCapability(ctx), downloads), { grants }, EventBus())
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
        val a = instance(
            """
            exports.onLoad = function () {
                return app.packages.info(["${ctx.packageName}", "com.example.missing"]).then(function (list) {
                    app.state.update({ names: list.map(function (p) { return p.name; }), abis: app.packages.abis().length > 0 });
                    return app.packages.info(["not a package"]).catch(function (e) { app.state.update({ bad: e.message }); });
                });
            };
            """,
            listOf("packages.query"),
        )
        a.load()
        assertEquals(listOf(ctx.packageName), a.state.root["names"])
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
}
