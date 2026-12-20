package com.droiddeck.launcher.addons

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.addons.events.EventBus
import com.droiddeck.addons.format.Archive
import com.droiddeck.addons.format.Origin
import com.droiddeck.addons.format.PackageVerifier
import com.droiddeck.addons.format.SignatureFile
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/** `app.process`, `app.service`, `app.web`, `app.launcher` and launcher folders as a script sees them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AddonProcessTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val host = object : AddonHost { override val appVersion = "1.0.0" }

    private val java = File(System.getProperty("java.home"), "bin/java").path
    private val classes = generateSequence(File(FakeProgram::class.java.getResource("FakeProgram.class")!!.toURI())) { it.parentFile }.drop(5).first().path
    private val requests = mutableListOf<String>()
    private var answer = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 15\r\n\r\n{\"ping\":\"pong\"}"
    private val process = ProcessCapability(
        ctx,
        launch = { listOf(java, "-cp", classes, FakeProgram::class.java.name) },
        connect = { path, _ ->
            val sent = object : ByteArrayOutputStream() {
                override fun flush() { requests += "$path\n" + toString(Charsets.ISO_8859_1.name()) }
            }
            LocalHttp.Connection(ByteArrayInputStream(answer.toByteArray()), sent) {}
        },
        abis = { listOf("arm64-v8a") },
        portFree = { port, tcp, _ -> tcp && port >= 22102 },
    )
    private val shown = mutableListOf<AddonService.Entry>()
    private val hidden = mutableListOf<String>()
    private val service = ServiceCapability(ctx, show = { _, e -> shown += e; true }, hide = { _, id -> hidden += id })
    private val pages = mutableListOf<AddonWebPage>()
    private val web = WebCapability(ctx, open = { _, p -> pages += p }, close = {})
    private var wifiChanged: ((Boolean) -> Unit)? = null
    private val launcher = LauncherCapability(ctx, foreground = { true }, session = { false }, runtime = { true }, watch = { _, fn -> wifiChanged = fn; {} })
    private val asked = mutableListOf<AddonPrompts.Folder>()
    private val folders = FoldersCapability(ctx, storageRoot = { tmp.root }, ask = { r -> asked += r; r.answer(r.suggested) })

    private fun js(f: File) = f.path.replace('\\', '/')

    /** Without what the JVM itself prints when JAVA_TOOL_OPTIONS is set, as on some hosts. */
    private fun jvm(lines: List<*>) = lines.filterNot { it.toString().startsWith("Picked up ") }

    private fun instance(main: String, permissions: List<String>, grants: Set<String> = permissions.toSet(), programs: List<String> = listOf("tool", "helper")): AddonInstance {
        val dir = tmp.newFolder()
        val perms = permissions.joinToString(",") { "\"$it\"" }
        File(dir, "manifest.json").writeText(
            """{"id":"test.proc","name":"Proc","version":"1.0.0","apiVersion":1,"entryPoint":"scripts/main.js",
               "permissions":[$perms]${if (programs.isEmpty()) "" else ",\"programs\":[" + programs.joinToString(",") { "\"$it\"" } + "]"},
               "navigation":[{"id":"proc","title":"Proc","screen":"ui/main.json"}]
               ${if ("network" in permissions) ""","network":{"hosts":["files.example.com"]}""" else ""}}""",
        )
        File(dir, "scripts").mkdirs()
        File(dir, "scripts/main.js").writeText(main)
        File(dir, "ui").mkdirs()
        File(dir, "ui/main.json").writeText("""{"type":"Screen","children":[]}""")
        if ("tool" in programs) {
            File(dir, "bin/arm64-v8a").mkdirs()
            File(dir, "bin/arm64-v8a/tool").writeText("ELF")
        }
        File(dir, SignatureFile.FILE).writeText(SignatureFile.encode(Archive.scan(dir).digests))
        val pkg = PackageVerifier.verify(Archive.scan(dir), Origin.BUNDLED, TrustStore.EMPTY, developerMode = false)
        return AddonInstance(pkg, tmp.newFolder(), host, listOf(process, service, web, launcher, folders), { grants }, EventBus())
    }

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!condition()) {
            if (System.currentTimeMillis() > end) fail("timed out waiting for $what")
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test fun aProgramRunsWithItsArgumentsAndReportsEachLineAndItsEnd() = runBlocking {
        val a = instance(
            """
            var seen = [];
            exports.onLoad = function () {
                app.events.on("process.output", function (e) { seen.push(e.line); });
                app.events.on("process.exit", function (e) { app.state.update({ seen: seen, code: e.code, last: e.last }); });
                return app.process.start("tool", { args: ["exit", "a b", "c"], env: { FAKE_VALUE: "v" }, stdin: "hello\nworld", lines: true, log: "logs/tool.log" })
                    .then(function (h) { app.state.update({ handle: h }); });
            };
            """,
            listOf("process.native"),
        )
        a.load()
        until("the exit") { a.state.root["code"] != null }
        val expected = listOf("arg a b", "arg c", "env v home true", "in hello", "in world")
        assertEquals(expected, jvm(a.state.root["seen"] as List<*>))
        assertEquals(0L, a.state.root["code"])
        assertEquals("in world", a.state.root["last"])
        assertEquals(expected, jvm(File(a.files.root, "logs/tool.log").readLines()))
        a.unload()
    }

    @Test fun programsStopWhenAskedAndRunToTheirEnd() = runBlocking {
        val a = instance(
            """
            exports.onLoad = function () {
                return app.process.start("tool", { args: ["wait"] }).then(function (h) {
                    app.state.update({ running: app.process.running().length });
                    return app.process.wait(h, 100).then(function (still) {
                        app.state.update({ waited: still });
                        return app.process.stop(h, 500);
                    });
                }).then(function (code) {
                    app.state.update({ stopped: code !== null });
                    return app.process.run("tool", { args: ["fail", "x"], stdin: "q" });
                }).then(function (r) { app.state.update({ code: r.code, output: r.output, timedOut: r.timedOut }); });
            };
            """,
            listOf("process.native"),
        )
        a.load()
        assertEquals(1L, a.state.root["running"])
        assertEquals(null, a.state.root["waited"])
        assertEquals(true, a.state.root["stopped"])
        assertEquals(3L, a.state.root["code"])
        assertEquals(false, a.state.root["timedOut"])
        assertTrue(a.state.root["output"].toString(), (a.state.root["output"] as String).contains("arg x") && (a.state.root["output"] as String).contains("in q"))
        a.unload()
    }

    @Test fun onlyListedProgramsOfThePackageStartAndOnlyWithThePermission() = runBlocking {
        val a = instance(
            """
            exports.onLoad = function () {
                var r = {};
                function fails(key, p) { return p.then(function () { r[key] = "started"; }, function (e) { r[key] = e.message; }); }
                return fails("other", app.process.start("other"))
                    .then(function () { return fails("helper", app.process.start("helper")); })
                    .then(function () { return fails("ld", app.process.start("tool", { env: { LD_PRELOAD: "x" } })); })
                    .then(function () { return fails("cwd", app.process.start("tool", { cwd: "${js(tmp.root)}" })); })
                    .then(function () {
                        r.has = [app.process.has("tool"), app.process.has("helper")];
                        try { app.process.has("other"); } catch (e) { r.hasOther = e.message; }
                        app.state.update(r);
                    });
            };
            """,
            listOf("process.native"),
        )
        a.load()
        assertTrue(a.state.root["other"].toString(), "not listed under programs" in a.state.root["other"].toString())
        assertTrue(a.state.root["helper"].toString(), "has no 'helper'" in a.state.root["helper"].toString())
        assertTrue(a.state.root["ld"].toString(), "may not set 'LD_PRELOAD'" in a.state.root["ld"].toString())
        assertTrue(a.state.root["cwd"].toString(), "outside the add-on's files and home" in a.state.root["cwd"].toString())
        assertEquals(listOf(true, false), a.state.root["has"])
        assertTrue(a.state.root["hasOther"].toString(), "not listed under programs" in a.state.root["hasOther"].toString())
        a.unload()

        val denied = instance(
            """exports.onLoad = function () { try { app.process.paths(); } catch (e) { app.state.update({ denied: e.message }); } };""",
            listOf("process.native"), grants = emptySet(),
        )
        denied.load()
        assertTrue(denied.state.root["denied"].toString(), "process.native" in denied.state.root["denied"].toString())
        denied.unload()
    }

    @Test fun requestsReachTheProgramsSocketAndPortsAreFound() = runBlocking {
        val a = instance(
            """
            exports.onLoad = function () {
                var p = app.process.paths();
                app.state.update({ home: p.home, files: p.files });
                return app.process.request(p.home + "/gui.sock", { path: "/rest/system/ping", headers: { "X-API-Key": "k" } }).then(function (r) {
                    app.state.update({ status: r.status, body: r.body, type: r.headers["content-type"] });
                    return app.process.request("${js(File(tmp.root, "elsewhere.sock"))}", {}).catch(function (e) { app.state.update({ outside: e.message }); });
                }).then(function () {
                    return app.process.freePort({ from: 22100, skip: [22102] });
                }).then(function (port) { app.state.update({ port: port }); });
            };
            """,
            listOf("process.native"),
        )
        a.load()
        assertEquals(200L, a.state.root["status"])
        assertEquals("{\"ping\":\"pong\"}", a.state.root["body"])
        assertEquals("application/json", a.state.root["type"])
        assertEquals(22103L, a.state.root["port"])
        assertTrue(a.state.root["outside"].toString(), "outside the add-on's files and home" in a.state.root["outside"].toString())
        val sent = requests.single()
        assertTrue(sent, sent.startsWith(FolderGrants.canonical(File(a.state.root["home"] as String, "gui.sock"))))
        assertTrue(sent, "GET /rest/system/ping HTTP/1.1\r\n" in sent && "X-API-Key: k\r\n" in sent)
        a.unload()
    }

    @Test fun theServiceShowsWhatTheAddonDescribesAndPassesItsActionsOn() = runBlocking {
        val a = instance(
            """
            exports.onLoad = function () {
                app.events.on("service.action", function (e) { app.state.update({ action: e.id }); });
                var r = { started: app.service.start({ title: "Syncing", text: "2 folders", actions: [{ id: "pause", label: "Pause" }] }) };
                try { app.service.start({ title: "x", route: "nowhere" }); } catch (e) { r.route = e.message; }
                app.state.update(r);
            };
            """,
            listOf("background.service"), programs = emptyList(),
        )
        a.load()
        assertEquals(true, a.state.root["started"])
        assertTrue(a.state.root["route"].toString(), "no navigation entry 'nowhere'" in a.state.root["route"].toString())
        val entry = shown.single()
        assertEquals("Syncing", entry.notification(ctx).extras.getString(android.app.Notification.EXTRA_TITLE))
        entry.onAction("pause")
        until("the action") { a.state.root["action"] == "pause" }
        a.unload()
        assertEquals(listOf("test.proc"), hidden)
    }

    @Test fun webPagesComeFromTheAddonsSocketOrItsHosts() = runBlocking {
        val a = instance(
            """
            exports.onLoad = function () {
                var r = {};
                app.web.open({ socket: app.process.paths().home + "/gui.sock", headers: { Authorization: "Basic eA==" }, title: "GUI", script: "1" });
                try { app.web.open({ url: "https://elsewhere.example.org/" }); } catch (e) { r.host = e.message; }
                try { app.web.open({ socket: "${js(File(tmp.root, "x.sock"))}" }); } catch (e) { r.socket = e.message; }
                app.web.open({ url: "https://files.example.com/page" });
                app.state.update(r);
            };
            """,
            listOf("web.view", "process.native", "network"),
        )
        a.load()
        val local = pages[0].target as AddonWebPage.Target.Socket
        assertTrue(local.path, local.path.endsWith("gui.sock"))
        assertEquals(listOf("Authorization" to "Basic eA=="), local.headers)
        assertEquals("GUI", pages[0].title)
        assertEquals("https://files.example.com/page", (pages[1].target as AddonWebPage.Target.Url).url)
        assertTrue(a.state.root["host"].toString(), "not under network.hosts" in a.state.root["host"].toString())
        assertTrue(a.state.root["socket"].toString(), "outside the add-on's files and home" in a.state.root["socket"].toString())
        a.unload()
    }

    @Test fun theLauncherReportsItsStateAndWifiChanges() = runBlocking {
        val a = instance(
            """
            exports.onLoad = function () {
                app.events.on("launcher.network", function (e) { app.state.update({ changed: e.wifi }); });
                app.state.update({ foreground: app.launcher.foreground(), session: app.launcher.session(), runtime: app.launcher.runtime(), wifi: app.launcher.wifi() });
            };
            """,
            emptyList(), programs = emptyList(),
        )
        a.load()
        assertEquals(true, a.state.root["foreground"])
        assertEquals(false, a.state.root["session"])
        assertEquals(true, a.state.root["runtime"])
        val now = a.state.root["wifi"] as Boolean
        wifiChanged!!(!now)
        until("the change") { a.state.root["changed"] == !now }
        a.unload()
    }

    @Test fun launcherFoldersAreForProgramsAndNeverTheAddonsOwn() = runBlocking {
        val saves = File(ctx.dataDir, "saves")
        val own = File(ctx.filesDir, "addons/data/x")
        val a = instance(
            """
            exports.onLoad = function () {
                var r = {};
                return app.folders.pick({ scope: "launcher", suggested: "${js(saves)}" }).then(function (p) {
                    r.picked = p;
                    return app.folders.pick({ scope: "launcher", suggested: "${js(own)}" });
                }).catch(function (e) { r.own = e.message; }).then(function () { app.state.update(r); });
            };
            """,
            listOf("folders", "process.native"),
        )
        a.load()
        assertEquals(FolderGrants.canonical(saves), a.state.root["picked"])
        assertTrue(a.state.root["own"].toString(), "not in the launcher's storage" in a.state.root["own"].toString())
        assertTrue(asked.single().launcher)
        a.unload()

        val shared = instance(
            """exports.onLoad = function () { return app.folders.pick({ scope: "launcher" }).catch(function (e) { app.state.update({ denied: e.message }); }); };""",
            listOf("folders", "process.native"), grants = setOf("folders"),
        )
        shared.load()
        assertTrue(shared.state.root["denied"].toString(), "process.native" in shared.state.root["denied"].toString())
        shared.unload()
    }
}
