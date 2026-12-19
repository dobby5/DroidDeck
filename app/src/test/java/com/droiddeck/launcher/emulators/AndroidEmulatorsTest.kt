package com.droiddeck.launcher.emulators

import android.content.Intent
import com.droiddeck.launcher.emulators.AndroidEmulatorLaunch.Kind
import com.droiddeck.launcher.emulators.AndroidEmulatorLaunch.Values
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class AndroidEmulatorsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val catalog by lazy { AndroidEmulators.catalog(RuntimeEnvironment.getApplication()) }
    private fun app(id: String) = catalog.single { it.id == id }

    private fun values(pkg: String, path: String? = "/storage/emulated/0/ROMs/snes/Super Mario.sfc", uri: String? = null,
                       id: String? = null, titleId: String? = null, core: String? = null) =
        Values(path, uri, uri, id, titleId, pkg, core)

    @Test fun theCatalogListsTwentyEmulatorsEachWithItsOwnPackages() {
        assertEquals(20, catalog.size)
        assertEquals(catalog.size, catalog.map { it.id }.toSet().size)
        val packages = catalog.flatMap { it.packages }
        assertEquals(packages.size, packages.toSet().size)
        assertTrue(catalog.all { it.packages.isNotEmpty() && it.name.isNotBlank() && it.platforms.isNotEmpty() })
        val known = RomPlatforms.all.map { it.id }.toSet() + "*"
        assertTrue(catalog.flatMap { it.platforms }.all { it in known })
    }

    @Test fun aDirectDownloadIsCheckedAgainstTheProjectsKey() {
        for (app in catalog) {
            assertTrue(app.id, app.signers.all { it.matches(Regex("[0-9a-f]{64}")) })
            if (app.download != null) assertTrue("${app.id} downloads without a key to check", app.canDownload)
        }
        assertFalse(app("droidplay").canDownload)
    }

    @Test fun eachEmulatorTakesTheGameItsOwnWay() {
        val kinds = mapOf(
            "retroarch" to Kind.FILE_PATH, "ppsspp" to Kind.DOCUMENT_URI, "eden" to Kind.PROVIDER_URI,
            "vita3k" to Kind.ID_FILE, "bachata" to Kind.ID_FILE, "droidplay" to Kind.TITLE_ID, "banana" to Kind.TITLE_ID,
            "argosy" to Kind.DEEP_LINK, "rpcs3" to Kind.OPEN_APP, "x360mobile" to Kind.OPEN_APP,
        )
        for ((id, kind) in kinds) assertEquals(id, kind, AndroidEmulatorLaunch.kind(app(id)))
    }

    @Test fun platformsAndFileTypes() {
        assertTrue(app("eden").accepts("switch", "NSP"))
        assertFalse(app("eden").accepts("switch", "nup"))
        assertTrue(app("banana").accepts("switch", "nup"))
        assertTrue(app("banana").accepts("switch2", "nup"))
        assertTrue(app("droidplay").supports("switch2"))
        assertFalse(app("banana").accepts("switch", "nsp"))
        assertTrue(app("argosy").supports("saturn"))
        assertFalse(app("argosy").supports(null))
        assertTrue(app("retroarch").accepts("snes", "sfc"))
        assertFalse(app("retroarch").supports("switch"))
        assertTrue(app("argosy").frontend)
        assertEquals("libdmhost_", app("droidplay").bundled)
    }

    @Test fun retroArchGetsThePathAndTheCoreForTheSystem() {
        val core = RomPlatforms.byId("snes")!!.retroArchCore
        val built = AndroidEmulatorLaunch.build(app("retroarch"), "com.retroarch.aarch64", values("com.retroarch.aarch64", core = core))!!
        val intent = built.intent
        assertEquals("com.retroarch.aarch64", intent.component?.packageName)
        assertEquals("com.retroarch.browser.retroactivity.RetroActivityFuture", intent.component?.className)
        assertEquals("/storage/emulated/0/ROMs/snes/Super Mario.sfc", intent.getStringExtra("ROM"))
        assertEquals("/data/data/com.retroarch.aarch64/cores/snes9x_libretro_android.so", intent.getStringExtra("LIBRETRO"))
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
        assertTrue(built.grants.isEmpty())
        assertNull(AndroidEmulatorLaunch.build(app("retroarch"), "com.retroarch", values("com.retroarch", core = null)))
    }

    @Test fun vita3kAndBachataBootTheIdTheirFileNames() {
        val vita = AndroidEmulatorLaunch.build(app("vita3k"), "org.vita3k.emulator", values("org.vita3k.emulator", id = "PCSE00000"))!!
        assertArrayEquals(arrayOf("-r", "PCSE00000"), vita.intent.getStringArrayExtra("AppStartParameters"))
        assertNull(AndroidEmulatorLaunch.build(app("vita3k"), "org.vita3k.emulator", values("org.vita3k.emulator")))
        val ps4 = AndroidEmulatorLaunch.build(app("bachata"), "com.bachatas4.android", values("com.bachatas4.android", id = "CUSA00900"))!!
        assertEquals("CUSA00900", ps4.intent.getStringExtra("game_id"))
        val file = tmp.newFile("Bloodborne.ps4").apply { writeText("\n  CUSA00900  \nignored\n") }
        assertEquals("CUSA00900", AndroidEmulatorLaunch.readIdFile(file))
    }

    @Test fun droidPlayAndBananaStartByTitleId() {
        val droidplay = AndroidEmulatorLaunch.build(app("droidplay"), "org.nxnative.android",
            values("org.nxnative.android", path = null, titleId = "0100000000010000"))!!.intent
        assertEquals("org.nxnative.android/org.nxnative.android.Launcher", droidplay.component?.flattenToString())
        assertEquals("0100000000010000", droidplay.getStringExtra("game"))
        assertTrue(droidplay.getBooleanExtra("play", false))
        val banana = AndroidEmulatorLaunch.build(app("banana"), "dev.bananative.android",
            values("dev.bananative.android", path = "/sdcard/ROMs/switch/Game.nup"))!!.intent
        assertEquals("dev.bananative.android/dev.bananative.android.Launch", banana.component?.flattenToString())
        assertEquals("/sdcard/ROMs/switch/Game.nup", banana.getStringExtra("game"))
        assertFalse(banana.hasExtra("title_id"))
    }

    @Test fun argosyGetsADeepLinkWithTheEncodedPath() {
        val intent = AndroidEmulatorLaunch.build(app("argosy"), "com.nendo.argosy", values("com.nendo.argosy"))!!.intent
        assertEquals("argosy://launch?path=%2Fstorage%2Femulated%2F0%2FROMs%2Fsnes%2FSuper%20Mario.sfc", intent.dataString)
        assertEquals("com.nendo.argosy", intent.`package`)
        assertNull(intent.component)
        assertEquals(Intent.ACTION_VIEW, intent.action)
    }

    @Test fun aContentUriIsGrantedToTheEmulator() {
        val uri = "content://com.droiddeck.launcher.roms/document/psp%2FGame.iso"
        val built = AndroidEmulatorLaunch.build(app("ppsspp"), "org.ppsspp.ppsspp", values("org.ppsspp.ppsspp", uri = uri))!!
        assertEquals(uri, built.intent.dataString)
        assertEquals(listOf(uri), built.grants.map { it.toString() })
        assertTrue(built.intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertNull(AndroidEmulatorLaunch.build(app("rpcs3"), "net.rpcs3", values("net.rpcs3")))
    }

    @Test fun templatesNeedEveryValueTheyName() {
        val v = values("pkg", titleId = "0100000000010000")
        assertEquals("pkg:0100000000010000", AndroidEmulatorLaunch.expand("{package}:{titleid}", v))
        assertNull(AndroidEmulatorLaunch.expand("{id}", v))
        assertEquals("a%2Fb%20c", AndroidEmulatorLaunch.expand("{path:url}", values("pkg", path = "a/b c")))
        assertEquals("{unknown", AndroidEmulatorLaunch.expand("{unknown", v))
    }

    @Test fun anInstallDroidDeckCannotUpdateIsForeign() {
        fun installed(origin: AndroidEmulators.Origin, official: Boolean) =
            AndroidEmulators.Installed("pkg", "1.0", 1, 0, official, null, origin)
        val app = app("ppsspp")
        assertFalse(AndroidEmulators.foreign(app, installed(AndroidEmulators.Origin.DROIDDECK, true)))
        assertFalse(AndroidEmulators.foreign(app, installed(AndroidEmulators.Origin.OTHER, true)))
        assertTrue(AndroidEmulators.foreign(app, installed(AndroidEmulators.Origin.OTHER, false)))
        assertTrue(AndroidEmulators.foreign(app, installed(AndroidEmulators.Origin.PLAY, true)))
        assertNotNull(app.play)
    }
}
