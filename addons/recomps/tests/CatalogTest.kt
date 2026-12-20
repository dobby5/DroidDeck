import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CatalogTest {
    private val arm = listOf("arm64-v8a")

    @Test
    fun recompaKeepsOnlyPcPortsWithAReleasedApk() {
        val list = Catalog.fromRecompa(Fixtures.shapedRecompa(), arm)
        assertEquals(listOf("sonic-cd", "balatro"), list.map { it.id })
        val sonic = list[0]
        val a = sonic.apks[0]
        assertEquals(1, sonic.apks.size)
        assertEquals("org.rems.soniccd", a.pkg)
        assertEquals(listOf("cc", "dd"), a.signers)
        assertEquals("ab", a.sha256)
        val n = sonic.needs[0]
        assertEquals(Delivery.SHARED_FOLDER, n.delivery)
        assertEquals("RSDK/v3", n.path)
        assertEquals("Data.rsdk", n.fileName)
        assertEquals(listOf("200940"), sonic.steamAppIds)
        val balatro = list[1]
        assertEquals(1, balatro.apks.size)
        assertTrue(Regex(balatro.apks[0].zipEntry!!).containsMatchIn("balatro-1.apk"))
        assertTrue(balatro.vulkan)
        assertEquals(Delivery.IN_APP_PICKER, balatro.needs[0].delivery)
        assertTrue(balatro.needs[0].zipOk)
    }

    @Test
    fun decompBuddyAddsTheAndroidReleasesRecompaLacks() {
        val all = Fixtures.ports()
        assertEquals(listOf("sonic-cd", "balatro", "db:devx"), all.map { it.id })
        val sonic = all[0]
        assertEquals(listOf("recompa", "decomp-buddy"), sonic.sources)
        assertEquals(2000.0, sonic.downloads)
        val diablo = all[2]
        val a = diablo.apks[0]
        assertEquals("https://github.com/x/devilutionX/releases/download/1.5.0/devilutionx.apk", a.url)
        assertEquals("org.diasurgical.devilutionx", a.pkg)
        assertEquals("beef", a.sha256)
        assertEquals("Diablo", diablo.game)
        val n = diablo.needs[0]
        assertEquals(Delivery.SHARED_FOLDER, n.delivery)
        assertEquals("Android/data/org.diasurgical.devilutionx/files", n.path)
        assertEquals("DIABDAT.MPQ", n.fileName)
    }

    @Test
    fun theApkForThisCpuIsPickedAndEveryReleasesHashIsKnown() {
        val port = Catalog.fromRecompa(Fixtures.shapedUpdates(), listOf("arm64-v8a", "armeabi-v7a"))[0]
        val a = port.apks[0]
        assertEquals("https://e.invalid/arm.apk", a.url)
        assertEquals("armsha", a.sha256)
        assertEquals(mapOf("x86sha" to "v0.7.0", "armsha" to "v0.7.0", "oldsha" to "v0.6.0", "formersha" to "v0.1.8"), a.knownTags)
        assertEquals("v0.6.0", Apks.tagFor(a, "OLDSHA", null))
        assertEquals("v0.6.0", Apks.tagFor(a, null, "0.6.0"))
        assertNull(Apks.tagFor(a, "nope", "9.9"))
        val zipped = port.apks[1]
        assertEquals("inner/j.apk", zipped.entryPath)
        assertEquals("entrysha", zipped.entrySha256)
    }

    @Test
    fun signersDecideWhetherAnInstallIsUpdated() {
        val port = Catalog.fromRecompa(Fixtures.shapedUpdates(), arm)[0]
        val a = port.apks[0]
        assertEquals(Trust.OK, Apks.trust(a, port.apks, "ch.plum.ac2", listOf("new")))
        assertEquals(Trust.OLD_KEY, Apks.trust(null, port.apks, "ch.plum.ac2", listOf("oldkey")))
        assertEquals(Trust.UNKNOWN_SIGNER, Apks.trust(null, port.apks, "ch.plum.ac2", listOf("someone")))
        fun copyAs(repo: String, signers: List<String>) = a.copy(repo = repo, signers = signers)
        val unsigned = listOf(copyAs("a/one", emptyList()), copyAs("b/two", emptyList()))
        assertEquals(Trust.UNVERIFIED, Apks.trust(Apks.owner(unsigned, listOf("x"), null, false), unsigned, "ch.plum.ac2", listOf("x")))
        assertEquals("b/two", Apks.owner(unsigned, listOf("x"), "b/two", true)?.repo)
        val shared = listOf(copyAs("a/one", listOf("k")), copyAs("b/two", listOf("k")))
        assertEquals("b/two", Apks.owner(shared, listOf("k"), "b/two", true)?.repo)
        assertEquals("a/one", Apks.owner(shared, listOf("k"), null, false)?.repo)
    }

    @Test
    fun catalogPathsCannotLeaveTheStorageRoot() {
        assertNull(Catalog.safePath("../../data/data/com.droiddeck.launcher"))
        assertNull(Catalog.safePath("a/./b"))
        assertEquals("RSDK/v3", Catalog.safePath("RSDK/v3/"))
        assertNull(Catalog.safePath("/RSDK/v3/"))
    }

    @Test
    fun foldersZipsAndFileNamesComeFromTheInstructions() {
        val port = Catalog.fromRecompa(Fixtures.shapedUpdates(), arm)[0]
        val (a, b) = port.needs
        assertEquals("Android/data/io.x.pvz/files", a.path)
        assertEquals(PathSource.INSTRUCTIONS, a.pathSource)
        assertEquals(listOf("main.pak", "properties"), a.names)
        assertEquals(false, a.wantsZip)
        assertNull(b.path)
        assertTrue(b.wantsZip)
        assertTrue(b.zipOk)
        assertEquals("thor/x", Catalog.pathInText("Copy it to `/sdcard/thor/x` and `/sdcard/thor/x/`."))
        assertNull(Catalog.pathInText("Copy it to `/sdcard/a` or `/sdcard/b`."))
    }

    @Test
    fun decompBuddysFolderFillsARecompaNeedWithoutOne() {
        val recompa = Catalog.fromRecompa(Fixtures.shapedRecompa(), arm)
        val balatro = recompa[1]
        val buddy = balatro.copy(
            id = "db:bal", sources = listOf("decomp-buddy"),
            needs = listOf(Fixtures.need("").copy(id = "db0", label = "x", path = "Balatro/game", pathSource = PathSource.DECOMP_BUDDY)),
        )
        val merged = Catalog.merge(recompa, listOf(buddy)).first { it.id == "balatro" }
        assertEquals("Balatro/game", merged.needs[0].path)
        assertEquals(PathSource.DECOMP_BUDDY, merged.needs[0].pathSource)
        // Buddy's Steam app ID fills in when Recompa names none; Recompa's own stays when it does.
        val withId = Catalog.merge(recompa.map { if (it.id == "balatro") it.copy(steamAppIds = emptyList()) else it }, listOf(buddy.copy(steamAppIds = listOf("2379780"))))
            .first { it.id == "balatro" }
        assertEquals(listOf("2379780"), withId.steamAppIds)
        val own = Catalog.merge(recompa.map { if (it.id == "balatro") it.copy(steamAppIds = listOf("1")) else it }, listOf(buddy.copy(steamAppIds = listOf("2379780"))))
            .first { it.id == "balatro" }
        assertEquals(listOf("1"), own.steamAppIds)
    }

    @Test
    fun theBuildAPortNeedsComesFromItsInstructions() {
        assertEquals("macos", Catalog.osIn("You need the files from your own copy of Cyberpunk 2077 **for macOS**."))
        assertEquals("linux", Catalog.osIn("Hollow Knight: Silksong from Steam (Linux version)"))
        assertEquals("linux", Catalog.osIn("RimWorld for Linux (Steam or GOG)"))
        assertNull(Catalog.osIn("Copy your PC installation to the nfsu1 folder."))
        // This catalog's own "Windows version" stands; the other catalog's "macOS version" fills in only when it's silent.
        assertNull(Catalog.withHint(Fixtures.need("Use the Windows version of the game."), "macOS version (2.5)").os)
        assertEquals("macos", Catalog.withHint(Fixtures.need("Copy the game folder."), "macOS version (2.5)").os)
    }

    @Test
    fun steamIdsComeFromStoreLinksAndAppNumbers() {
        assertEquals(listOf("10150"), Catalog.steamIdsIn("You need PC Prototype (Steam, app 10150, build 19788432)."))
        assertEquals(listOf("382900"), Catalog.steamIdsIn("FINAL FANTASY VI (PC, Steam 2015, app 382900)"))
        assertEquals(listOf("517790"), Catalog.steamIdsIn("see https://store.steampowered.com/app/517790/Caesar_3/"))
        assertEquals(emptyList(), Catalog.steamIdsIn("Copy the app folder 1234 times"))
    }

    @Test
    fun aPortThatRunsOneStoresBuildSaysWhich() {
        val sonic = Fixtures.ports()[0]
        val need = Fixtures::need
        // CyPort's fork build runs both stores, so its page offers either.
        assertNull(Catalog.storeOnly(sonic.copy(id = "cyport"), null))
        assertNull(Catalog.storeOnly(sonic.copy(id = "cyport"), need("Cyberpunk 2077 for Mac, GOG version 2.3.1.")))
        val cyport = Catalog.withForkOverrides(listOf(sonic.copy(id = "cyport"), sonic))[0]
        assertEquals(listOf("xXJSONDeruloXx/cyport-android"), cyport.apks.map { it.repo })
        assertEquals("com.cyport.android", cyport.apks[0].pkg)
        // Upstream's CyPort on the same package reads as the old key: uninstall first.
        assertEquals(Trust.OLD_KEY, Apks.trust(null, cyport.apks, "com.cyport.android", listOf("e78570dbbb2ea64edaf784d258ea8ae52072dbe53e64f53d13229b7df271f3bd")))
        assertEquals(sonic.apks, Catalog.withForkOverrides(listOf(sonic))[0].apks)
        assertEquals("gog", Catalog.storeOnly(sonic, need("Cyberpunk 2077 for macOS, version 2.5 (GOG).")))
        assertEquals("steam", Catalog.storeOnly(sonic, need("Use the Steam version of the game.")))
        assertNull(Catalog.storeOnly(sonic, need("Your copy from GOG or Steam works.")))
        assertNull(Catalog.storeOnly(sonic, need("Use the Steam or GOG version of the game.")))
        assertEquals("gog", Catalog.storeOnly(sonic, need("Use the GOG version, not Steam.")))
        assertNull(Catalog.storeOnly(sonic, need("Use the Steam version or GOG.")))
        assertNull(Catalog.storeOnly(sonic, need("Use the GOG release or the Steam one.")))
        assertNull(Catalog.storeOnly(sonic, need("Copy the game folder.")))
        assertNull(Catalog.storeOnly(sonic, need("GOG version 2.3.1; the Steam Mac version 2.5.0 also works.")))
        assertEquals("steam", Catalog.storeOnly(sonic, need("Use the Steam Linux build.")))
    }

    @Test
    fun theShapesKeepWhatTheCatalogsAreReadFor() {
        val r = Fixtures.shapedRecompa()
        assertEquals(listOf("sonic-cd", "balatro"), records(r.ports).map { text(it, "id") })
        assertEquals("undefined", jsTypeOf(r.ports[0].assets[0].accepted))
        val b = Fixtures.shapedBuddy()
        assertEquals(listOf("github:x/devilutionx", "github:rubberduckycooly/sonic-cd-11-decompilation"), records(b.games).map { text(it, "id") })
    }

    @Test
    fun theCachedCatalogReadsBackAsItWasWritten() {
        val ports = Fixtures.ports()
        val written = kotlin.js.JSON.stringify(ports.map { Catalog.store(it) }.toTypedArray())
        assertEquals(ports, Catalog.restore(kotlin.js.JSON.parse(written)))
    }
}
