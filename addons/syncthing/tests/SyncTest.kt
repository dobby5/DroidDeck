import com.droiddeck.addon.ActionEvent
import com.droiddeck.addon.app
import com.droiddeck.addon.obj
import com.droiddeck.addon.promise
import com.droiddeck.addon.testing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncTest {
    private val paths get() = Sync.paths

    private suspend fun started(fake: Fake = Fake()): Fake {
        fake.install()
        onLoad()
        Sync.setEnabled(true)
        until("Syncthing to run") { Sync.phase == Sync.Phase.RUNNING && Sync.snapshot != null }
        return fake
    }

    @Test
    fun turningOnGeneratesTheConfigStartsSyncthingAndPausesForeignFolders() = promise {
        val fake = started()
        val generate = fake.runs.single()
        assertEquals(
            listOf("generate", "--gui-user", "droiddeck", "--gui-password", "-", "--config", paths.config, "--data", paths.data),
            generate[1].args.unsafeCast<Array<String>>().toList(),
        )
        assertEquals(Prefs.guiPassword() + "\n", generate[1].stdin)
        val start = fake.starts.single()
        assertEquals("syncthing", start[0])
        assertEquals(listOf("serve", "--no-browser", "--no-restart", "--config", paths.config, "--data", paths.data), start[1].args.unsafeCast<Array<String>>().toList())
        assertEquals(paths.folderRoot, start[1].env.HOME)
        assertEquals("1", start[1].env.STNOUPGRADE)
        assertEquals(Sync.LOG, start[1].log)
        assertEquals(true, start[1].rotate)

        val config = Xml.parse(app.files.read(Sync.CONFIG)).root
        assertEquals(paths.socket, config.child("gui")!!.child("address")!!.text())
        assertEquals("true", config.elements("folder").single { it.attributes["id"] == "outside" }.child("paused")!!.text())
        assertEquals(22100, Sync.ports?.sync)
        assertEquals(21127, Sync.ports?.discovery)
        assertEquals("1234", Sync.apiKeyTail)

        until("the foreign folder to be paused") { "outside" in fake.pausedFolders }
        assertFalse("inside" in fake.pausedFolders)
        val snap = Sync.snapshot!!
        assertEquals(ME, snap.myId)
        assertEquals(listOf("Laptop"), snap.devices.map { it.name })
        assertTrue(snap.devices.single().connected)
        assertEquals(listOf("Screenshots"), snap.pendingFolders.map { it.label })

        val view = View.main()
        assertEquals("running", view.phase)
        assertEquals("status_attention", view.status.headline)
        assertEquals(listOf("outside", "Saves"), view.folders.unsafeCast<Array<dynamic>>().map { it.label })
        assertEquals("192.168.1.20:22000", view.devices[0].detail)
        assertEquals(true, view.waiting.has)
        assertTrue(Sync.needsAttention)

        off()
        assertTrue("POST /rest/system/shutdown" in fake.requests)
        assertNull(Sync.snapshot)
        assertEquals("off", View.phase())
    }

    @Test
    fun theConfigIsGeneratedOnlyOnce() = promise {
        app.files.write(Sync.CONFIG, GENERATED)
        val fake = started()
        assertTrue(fake.runs.isEmpty())
        off()
    }

    @Test
    fun pausingPausesTheDevicesAndSoDoesLosingWifiWhenItMust() = promise {
        val fake = started()
        Sync.setPaused(true)
        until("the pause") { fake.devicesPaused && Sync.devicesPaused }
        assertEquals("status_paused", View.main().status.headline)
        assertTrue(Prefs.pauseApplied())
        Sync.setPaused(false)
        until("the resume") { !fake.devicesPaused && !Sync.devicesPaused }

        testing.deliver("launcher.network", obj("wifi" to false))
        sleep(100)
        assertFalse(fake.devicesPaused, "without Wi-Fi only, losing Wi-Fi changes nothing")
        app.settings.set(Settings.wifiOnly, true)
        until("the Wi-Fi pause") { fake.devicesPaused && Sync.autoPause == "wifi" }
        assertEquals("paused_wifi", View.main().status.detail)
        testing.deliver("launcher.network", obj("wifi" to true))
        until("the resume on Wi-Fi") { !fake.devicesPaused && Sync.autoPause == null }

        app.settings.set(Settings.pauseInGames, true)
        testing.deliver("app.session", true)
        until("the game pause") { fake.devicesPaused && Sync.autoPause == "game" }
        testing.deliver("app.session", false)
        until("the resume after the game") { !fake.devicesPaused }
        off()
    }

    @Test
    fun withoutTheProgramItFailsAndCannotBeTurnedOn() = promise {
        Fake(program = false).install()
        onLoad()
        assertEquals(false, View.main().canEnable)
        assertEquals("missing", View.main().hint)
        Sync.setEnabled(true)
        until("the failure") { Sync.phase == Sync.Phase.FAILED }
        assertEquals(Sync.MISSING, Sync.failure)
        assertEquals("missing", View.main().failure)
        off()
    }

    @Test
    fun withoutTheRuntimeItStaysOff() = promise {
        Fake().install()
        testing.stub("launcher.runtime") { false }
        onLoad()
        assertEquals("needs_runtime", View.main().hint)
        Sync.setEnabled(true)
        assertFalse(Prefs.enabled())
        assertEquals("off", View.phase())
    }

    @Test
    fun anExitWhileRunningIsAFailureAndRetryStartsAgain() = promise {
        val fake = started()
        testing.deliver("process.exit", obj("handle" to "elsewhere:1", "code" to 1, "last" to ""))
        sleep(50)
        assertEquals(Sync.Phase.RUNNING, Sync.phase, "another program's end changes nothing")
        testing.deliver("process.exit", obj("handle" to fake.handle, "code" to 2, "last" to "panic: disk"))
        until("the failure") { Sync.phase == Sync.Phase.FAILED }
        assertEquals("failure_exited(2, panic: disk)", Sync.failure)
        assertEquals("failed", View.main().phase)
        retry()
        until("the restart") { Sync.phase == Sync.Phase.RUNNING && fake.starts.size == 2 }
        off()
    }

    @Test
    fun turningOffCanForgetTheIdentity() = promise {
        val fake = started()
        val password = Prefs.guiPassword()
        running(obj("value" to false).unsafeCast<ActionEvent>())
        assertEquals("off", app.state.get<String>("dialog"))
        app.state.update("forget" to true)
        turnOff()
        until("the stop") { Sync.phase == Sync.Phase.OFF }
        until("the forgetting") { fake.removed.isNotEmpty() }
        assertEquals(listOf(paths.data), fake.removed)
        assertFalse(app.files.exists(Sync.CONFIG))
        assertTrue(password != Prefs.guiPassword())
        assertFalse(Prefs.enabled())
    }

    @Test
    fun aPickedFolderIsSharedWithTheChosenDevices() = promise {
        val fake = started()
        val picked = ArrayList<dynamic>()
        testing.stub("folders.pick") { args ->
            picked.add(args[0])
            "$INSIDE/New"
        }
        addFolder()
        until("the share dialog") { app.state.get<String>("dialog") == "share" }
        assertEquals(true, picked.single().scope == "launcher")
        assertEquals(paths.folderRoot, picked.single().place)
        assertEquals("New", app.state.get<String>("share.name"))
        toggleShare(obj("id" to PEER).unsafeCast<IdEvent>())
        addShared()
        until("the new folder") { fake.added.isNotEmpty() }
        val added = fake.added.single()
        assertEquals("$INSIDE/New", added.path)
        assertEquals("New", added.label)
        assertEquals(PEER, added.devices[0].deviceID)
        assertTrue(Regex("[a-z0-9]{5}-[a-z0-9]{5}").matches(added.id.unsafeCast<String>()))
        assertEquals("", app.state.get<String>("dialog"))

        assertFalse(Sync.addFolder(OUTSIDE, "Camera", emptyList()))
        assertEquals(1, fake.added.size)
        off()
    }

    @Test
    fun anOfferedFolderIsAcceptedIntoAPickedFolder() = promise {
        val fake = started()
        var named: String? = null
        testing.stub("folders.pick") { args ->
            named = args[0].name
            "$INSIDE/Shots"
        }
        accept(obj("index" to 0).unsafeCast<IndexEvent>())
        until("the accepted folder") { fake.added.isNotEmpty() }
        assertEquals("Screenshots", named)
        assertEquals("abcde-12345", fake.added.single().id)
        assertEquals(PEER, fake.added.single().devices[0].deviceID)
        off()
    }

    @Test
    fun theWebUiOpensOnTheSocketWithTheCredential() = promise {
        started()
        var opened: dynamic = null
        testing.stub("web.open") { args -> opened = args[0] }
        webUi()
        assertEquals(paths.socket, opened.socket)
        assertEquals("Basic " + base64("droiddeck:" + Prefs.guiPassword()), opened.headers.Authorization)
        assertTrue(opened.script.unsafeCast<String>().contains("folderPath"))
        off()
        var toasted = ""
        testing.stub("ui.toast") { args -> toasted = args[0].unsafeCast<String>() }
        webUi()
        assertEquals("not_running", toasted)
    }

    @Test
    fun inTheBackgroundTheServiceShowsTheStatusAndItsActionsWork() = promise {
        val shown = ArrayList<dynamic>()
        val fake = Fake().install()
        testing.stub("service.start") { args ->
            shown.add(args[0])
            true
        }
        var running = false
        testing.stub("service.running") { running }
        testing.stub("service.update") { args ->
            shown.add(args[0])
            true
        }
        testing.stub("service.stop") { running = false }
        app.settings.set(Settings.run, "background")
        onLoad()
        Sync.setEnabled(true)
        running = true
        until("Syncthing to run") { Sync.phase == Sync.Phase.RUNNING && Sync.snapshot != null }
        until("the status in the notification") { shown.lastOrNull()?.title == "status_attention" }
        assertEquals(listOf("pause", "off"), shown.last().actions.unsafeCast<Array<dynamic>>().map { it.id })
        testing.deliver("service.action", obj("id" to "pause"))
        until("the pause") { fake.devicesPaused }
        until("the resume action") { shown.last().actions[0].label == "resume" }
        testing.deliver("service.action", obj("id" to "off"))
        until("the stop") { Sync.phase == Sync.Phase.OFF }
        assertFalse(running)
        assertFalse(Prefs.enabled())
    }

    @Test
    fun leavingTheLauncherStopsSyncthingOnlyWithoutTheService() = promise {
        started()
        testing.deliver("app.foreground", false)
        sleep(100)
        assertEquals(Sync.Phase.RUNNING, Sync.phase, "the grace period keeps it running")
        testing.deliver("app.foreground", true)
        off()
    }
}
