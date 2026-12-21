import com.droiddeck.addon.IntentFlag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CatalogTest {
    private fun app(id: String) = Catalog.android().single { it.id == id }

    private fun values(pkg: String, path: String? = "/storage/emulated/0/ROMs/snes/Super Mario.sfc", uri: String? = null, id: String? = null,
                       titleId: String? = null, core: String? = null) = LaunchValues(path, uri, uri, id, titleId, pkg, core)

    private fun extra(spec: StartSpec, key: String): Any? = spec.extras.firstOrNull { it.key == key }?.let { it.value ?: it.values }

    @Test
    fun theCatalogListsTwentyEmulatorsEachWithItsOwnPackages() {
        val catalog = Catalog.android()
        assertEquals(20, catalog.size)
        assertEquals(catalog.size, catalog.map { it.id }.toSet().size)
        val packages = catalog.flatMap { it.packages }
        assertEquals(packages.size, packages.toSet().size)
        assertTrue(catalog.all { it.packages.isNotEmpty() && it.name.isNotBlank() && it.platforms.isNotEmpty() })
        val known = Platforms.all.map { it.id }.toSet() + "*"
        assertTrue(catalog.flatMap { it.platforms }.all { it in known })
    }

    @Test
    fun aDirectDownloadIsCheckedAgainstTheProjectsKey() {
        for (a in Catalog.android()) {
            assertTrue(a.signers.all { Regex("^[0-9a-f]{64}$").matches(it) }, a.id)
            if (a.download != null) assertTrue(a.canDownload, "${a.id} downloads without a key to check")
        }
        assertFalse(app("droidplay").canDownload)
    }

    @Test
    fun eachEmulatorTakesTheGameItsOwnWay() {
        val kinds = mapOf(
            "retroarch" to Handover.FILE_PATH, "ppsspp" to Handover.DOCUMENT_URI, "eden" to Handover.PROVIDER_URI,
            "vita3k" to Handover.ID_FILE, "bachata" to Handover.ID_FILE, "droidplay" to Handover.TITLE_ID, "banana" to Handover.TITLE_ID,
            "argosy" to Handover.DEEP_LINK, "rpcs3" to Handover.OPEN_APP, "x360mobile" to Handover.OPEN_APP,
        )
        for ((id, kind) in kinds) assertEquals(kind, Launcher.handover(app(id)), id)
    }

    @Test
    fun platformsAndFileTypes() {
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

    @Test
    fun retroArchGetsThePathAndTheCoreForTheSystem() {
        val core = Platforms.byId("snes")!!.retroArchCore
        val spec = Launcher.build(app("retroarch"), values("com.retroarch.aarch64", core = core))!!
        assertEquals("com.retroarch.aarch64/com.retroarch.browser.retroactivity.RetroActivityFuture", spec.component)
        assertNull(spec.packageName)
        assertEquals("/storage/emulated/0/ROMs/snes/Super Mario.sfc", extra(spec, "ROM"))
        assertEquals("/data/data/com.retroarch.aarch64/cores/snes9x_libretro_android.so", extra(spec, "LIBRETRO"))
        assertEquals(listOf(IntentFlag.CLEAR_TASK, IntentFlag.CLEAR_TOP), spec.flags)
        assertNull(Launcher.build(app("retroarch"), values("com.retroarch", core = null)))
    }

    @Test
    fun vita3kAndBachataBootTheIdTheirFileNames() {
        val vita = Launcher.build(app("vita3k"), values("org.vita3k.emulator", id = "PCSE00000"))!!
        assertEquals(listOf("-r", "PCSE00000"), extra(vita, "AppStartParameters"))
        assertNull(Launcher.build(app("vita3k"), values("org.vita3k.emulator")))
        val ps4 = Launcher.build(app("bachata"), values("com.bachatas4.android", id = "CUSA00900"))!!
        assertEquals("CUSA00900", extra(ps4, "game_id"))
        assertEquals("CUSA00900", Launcher.idFromFile("\n  CUSA00900  \nignored\n"))
    }

    @Test
    fun droidPlayAndBananaStartByTitleId() {
        val droidplay = Launcher.build(app("droidplay"), values("org.nxnative.android", path = null, titleId = "0100000000010000"))!!
        assertEquals("org.nxnative.android/org.nxnative.android.Launcher", droidplay.component)
        assertEquals("0100000000010000", extra(droidplay, "game"))
        assertEquals(true, extra(droidplay, "play"))
        val banana = Launcher.build(app("banana"), values("dev.bananative.android", path = "/sdcard/ROMs/switch/Game.nup"))!!
        assertEquals("dev.bananative.android/dev.bananative.android.Launch", banana.component)
        assertEquals("/sdcard/ROMs/switch/Game.nup", extra(banana, "game"))
        assertNull(extra(banana, "title_id"))
    }

    @Test
    fun argosyGetsADeepLinkWithTheEncodedPath() {
        val spec = Launcher.build(app("argosy"), values("com.nendo.argosy"))!!
        assertEquals("argosy://launch?path=%2Fstorage%2Femulated%2F0%2FROMs%2Fsnes%2FSuper%20Mario.sfc", spec.data)
        assertEquals("com.nendo.argosy", spec.packageName)
        assertNull(spec.component)
        assertEquals("android.intent.action.VIEW", spec.action)
    }

    @Test
    fun aContentUriIsHandedToTheEmulator() {
        val uri = "content://launcher.addondocuments/storage/emulated/0/ROMs/psp/Game.iso"
        val spec = Launcher.build(app("ppsspp"), values("org.ppsspp.ppsspp", uri = uri))!!
        assertEquals(uri, spec.data)
        assertEquals(setOf("uri"), Launcher.uses(app("ppsspp")) - setOf("package"))
        assertNull(Launcher.build(app("rpcs3"), values("net.rpcs3")))
    }

    @Test
    fun templatesNeedEveryValueTheyName() {
        val v = values("pkg", titleId = "0100000000010000")
        assertEquals("pkg:0100000000010000", Launcher.expand("{package}:{titleid}", v))
        assertNull(Launcher.expand("{id}", v))
        assertEquals("a%2Fb%20c", Launcher.expand("{path:url}", values("pkg", path = "a/b c")))
        assertEquals("{unknown", Launcher.expand("{unknown", v))
    }

    @Test
    fun linuxEmulatorsComeWithAPinnedBuildOrTheirProjectsReleases() {
        val linux = Catalog.linux().associateBy { it.id }
        assertEquals(setOf("eden", "flycast", "azahar"), linux.keys)
        val eden = linux.getValue("eden")
        assertEquals(listOf("-f", "-g", "{path}"), eden.args)
        assertNotNull(eden.build?.sha256)
        assertTrue(eden.build!!.url.startsWith("https://"))
        assertNull(eden.release)
        assertEquals("github", linux.getValue("flycast").release?.kind)
        assertTrue(linux.getValue("azahar").atPanel)
        assertEquals(setOf("n3ds"), linux.getValue("azahar").platforms)
    }
}
