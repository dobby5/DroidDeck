import com.droiddeck.addon.SteamBranch
import com.droiddeck.addon.obj
import kotlin.js.Date
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LogicTest {
    private fun copy(store: String, id: String?, title: String, folder: String? = null) = Copy(store, id, title, folder)

    private fun owned(title: String, folder: String? = null) = listOf(Found(copy("steam", "1", title, folder), How.TITLE))

    @Test
    fun titlesFollowDecompBuddysRules() {
        assertTrue(Match.sameGame("Fallout 2", "Fallout 2: A Post Nuclear Role Playing Game"))
        assertFalse(Match.sameGame("Fallout", "Fallout 2"))
        assertTrue(Match.sameGame("Civilization II", "Sid Meier's Civilization II"))
        assertTrue(Match.sameGame("Diablo", "Diablo"))
        assertTrue(Match.sameGame("Batman: Arkham City", "Batman™: Arkham City - Game of the Year Edition"))
        assertFalse(Match.sameGame("Doom", "Doom Eternal"))
        // Another subtitle is another game; an edition's name or a tagline is not.
        assertFalse(Match.sameGame("Fallout", "Fallout: New Vegas"))
        assertFalse(Match.sameGame("Half-Life", "Half-Life: Alyx"))
        assertFalse(Match.sameGame("Deus Ex", "Deus Ex: Mankind Divided™"))
        assertFalse(Match.sameGame("Call of Duty", "Call of Duty: Infinite Warfare"))
        assertTrue(Match.sameGame("Deus Ex", "Deus Ex: Game of the Year Edition"))
        assertTrue(Match.sameGame("Fallout", "Fallout: A Post Nuclear Role Playing Game"))
        assertTrue(Match.sameGame("Mafia II", "Mafia II: Definitive Edition"))
        assertFalse(Match.sameGame("The Elder Scrolls IV: Oblivion", "The Elder Scrolls IV: Oblivion Remastered"))
        assertTrue(Match.sameGame("The Elder Scrolls IV: Oblivion", "The Elder Scrolls IV: Oblivion Game of the Year Edition (2009)"))
        // Punctuation doesn't matter.
        assertTrue(Match.sameGame("The Sims: Legacy Collection", "The Sims™ Legacy Collection"))
    }

    @Test
    fun aSteamIdInTheCatalogDecidesSteamMatches() {
        val sonic = Fixtures.ports()[0]
        assertEquals(How.EXACT, Match.how(sonic, copy("steam", "200940", "Sonic CD")))
        assertNull(Match.how(sonic, copy("steam", "1", "Sonic CD")))
        assertEquals(How.TITLE, Match.how(sonic, copy("gog", "5", "Sonic CD")))
        // Steam's DOOM (2016) shares the classic's name; a port of the classic names no ID, so the title alone can't place it.
        val doom = sonic.copy(name = "DOOM", game = "DOOM", aliases = emptyList(), steamAppIds = emptyList())
        assertNull(Match.how(doom, copy("steam", "379720", "DOOM")))
        assertEquals(How.TITLE, Match.how(doom, copy("steam", "2280", "DOOM")))
    }

    @Test
    fun installedCopiesRankBeforeOwnedOnes() {
        val diablo = Fixtures.ports()[2]
        val found = Match.find(diablo, Match.Index(listOf(copy("gog", "1", "Diablo"), copy("gog", "1", "Diablo", "/sd/diablo"), copy("steam", "2", "Diablo IV"))))
        assertEquals(2, found.size)
        assertTrue(found[0].installed)
        assertFalse(found[1].installed)
    }

    @Test
    fun matchingThousandsOfOwnedGamesIsQuick() {
        val all = Fixtures.ports()
        val many = List(3000) { copy("gog", it.toString(), "Some Game $it: The Sequel") } +
            listOf(copy("gog", "x", "Diablo + Hellfire"), copy("steam", "200940", "Sonic CD"))
        val big = List(400) { all[it % all.size].copy(id = "p$it", game = "Port $it", name = "Port $it", aliases = emptyList(), steamAppIds = emptyList()) } + all
        val start = Date.now()
        val index = Match.Index(many)
        val found = LinkedHashMap<String, List<Found>>()
        for (p in big) {
            val f = Match.find(p, index)
            if (f.isNotEmpty()) found[p.id] = f
        }
        val took = Date.now() - start
        assertTrue(took < 5000, "took $took ms")
        assertEquals(listOf("sonic-cd"), found.keys.toList())
        assertEquals(How.EXACT, found.getValue("sonic-cd")[0].how)
    }

    @Test
    fun theVersionAPortNamesPicksItsSteamBranch() {
        fun br(name: String, description: String = ""): SteamBranch = obj("name" to name, "description" to description, "buildId" to 0).unsafeCast<SteamBranch>()
        val b = listOf(br("public"), br("1_5_12459"), br("1_5_12620"), br("2_5_old", "Patch 2.5"), br("2_51_old"))
        assertEquals("1_5_12620", branchFor("version 1.5.12620 (\"Voidheart\")", b))
        // A longer version that starts the same is another build.
        assertEquals("1_5_12620", branchFor("version 1.5.12620", listOf(br("1_5_12620_1")) + b))
        assertEquals("2_5_old", branchFor("version 2.5", listOf(br("1_2_5")) + b))
        assertEquals("beta_2_5", branchFor("version 2.5", listOf(br("beta_2_5"))))
        assertEquals("2_5_old", branchFor("macOS game folder (version 2.5)", b))
        assertNull(branchFor("version 3.1", b))
        assertEquals("1_5_12620", branchFor("Requires version 1.5.12620.", b))
        assertNull(branchFor("Cyberpunk 2077", b))
    }

    @Test
    fun markdownBecomesPlainText() {
        assertEquals("Copy Balatro.exe from Steam (see link (https://x))", plainText("Copy `Balatro.exe` from **Steam** (see [link](https://x))"))
        assertEquals("one and a*b", plainText("*one* and a*b"))
    }

    @Test
    fun otherAppsPrivateFoldersAndMediaFoldersFollowAndroidsRules() {
        assertTrue(GameData.isPrivateAppFolder("Android/data/org.x/files"))
        assertTrue(GameData.isPrivateAppFolder("/android/obb/org.x"))
        assertFalse(GameData.isPrivateAppFolder("Android/media/org.x"))
        assertFalse(GameData.isPrivateAppFolder("RSDK/v3"))
        assertEquals("Bad Name", GameData.safeName("Bad: Name?"))
        assertFalse(GameData.mayWrite("Android/data/org.x/files", 34, true))
        assertFalse(GameData.mayWrite("Android/data/org.x/files", 29, false))
        assertTrue(GameData.mayWrite("Android/data/org.x/files", 29, true))
        assertTrue(GameData.mayWrite("Android/media/org.x/mw2", 34, false))
        assertEquals(Kind.APP_MEDIA, GameData.kindOf("Android/media/dev.iw4j.iw4l/mw2/"))
        assertEquals(Kind.APP_PRIVATE, GameData.kindOf("Android/obb/com.x/base"))
        assertEquals(Kind.PUBLIC, GameData.kindOf("RSDK/v3"))
        assertEquals("dev.iw4j.iw4l", GameData.packageOfFolder("Android/media/dev.iw4j.iw4l/mw2"))
        assertNull(GameData.packageOfFolder("Games/Android/x"))
    }

    @Test
    fun aCatalogFolderOutsideTheStorageRootFallsBackToTheStagingFolder() {
        val port = Fixtures.ports()[0]
        assertEquals("/sd/Download/DroidDeckPorts/Sonic CD", GameData.defaultTarget(port, port.needs[0].copy(path = "../escape"), "/sd"))
        assertEquals("/sd/RSDK/v3", GameData.defaultTarget(port, port.needs[0], "/sd"))
    }

    @Test
    fun anotherBuildReadsItsOwnPrivateFolder() {
        val diablo = Fixtures.ports()[2]
        val n = GameData.forBuild(diablo.needs[0], listOf("org.diasurgical.devilutionx", "org.other"), "org.other")
        assertEquals("Android/data/org.other/files", n.path)
    }

    @Test
    fun openSa2ImportsOnlyAZipOfTheWholeGame() {
        val apk = Fixtures.ports()[0].apks[0]
        assertTrue(GameData.openSa2UsesZip(apk.copy(repo = "kittycache9/OpenSA2", pkg = "com.sa2recomp.app")))
        assertFalse(GameData.openSa2UsesZip(apk))
        assertFalse(GameData.openSa2UsesZip(null))
        assertTrue(GameData.openSa2Zip(listOf(Entry("sonic2app.exe", 3.0), Entry("resource/gd_PC/x", 4.0))))
        assertFalse(GameData.openSa2Zip(listOf(Entry("sonic2app.exe", 3.0), Entry("resource/empty", 0.0))))
        assertFalse(GameData.openSa2Zip(listOf(Entry("game/sonic2app.exe", 3.0), Entry("resource/x", 1.0))))
    }

    @Test
    fun aZipHoldsAGameWhenItHasWhatTheNeedNames() {
        val n = Fixtures.ports()[0].needs[0]
        assertTrue(GameData.zipHoldsGame(listOf(Entry("RSDK/v3/Data.rsdk", 1.0)), n))
        assertFalse(GameData.zipHoldsGame(listOf(Entry("RSDK/v3/Other.rsdk", 1.0)), n))
        assertTrue(GameData.zipHoldsGame(listOf(Entry("x/main.pak", 1.0), Entry("x/properties/a.xml", 1.0)), n.copy(fileName = null, names = listOf("main.pak", "properties"))))
        assertFalse(GameData.zipHoldsGame(emptyList(), null))
    }

    @Test
    fun aWholeFolderZipWaitsForUnfinishedFoldersInsideIt() {
        val root = "/sd/staged"
        val resource = "$root/resource"
        val pending = GameData.begin(emptyList(), resource)
        assertFalse(GameData.isPartial(pending, root))
        assertTrue(GameData.isTreePartial(pending, root))
        assertFalse(GameData.isTreePartial(pending, "/sd/staged-other"))
        assertFalse(GameData.isTreePartial(pending, "$root.zip"))
        assertFalse(GameData.isTreePartial(GameData.finish(pending, resource, true), root))
        assertTrue(GameData.isTreePartial(GameData.begin(emptyList(), root), resource))
    }

    @Test
    fun aFinishedNestedFolderIsReadyUntilAnOverlappingWrite() {
        val root = "/sd/paused-parent"
        val nested = "$root/export"
        val incoming = "$nested/sub"
        val sibling = "$root/unrelated"
        val child = "$nested/Data.rsdk"
        val paused = GameData.begin(emptyList(), root)
        val fileReady = GameData.finish(paused, child, false)
        assertTrue(GameData.isPartial(fileReady, "$child/descendant"))
        val writing = GameData.begin(fileReady, nested)
        assertTrue(GameData.isPartial(writing, child))
        val done = GameData.finish(writing, nested, true)
        assertFalse(GameData.isPartial(done, nested))
        assertFalse(GameData.isPartial(done, child))
        assertFalse(GameData.isPartial(GameData.prune(done) { true }, child))
        val pendingNested = GameData.begin(paused, incoming)
        val completeParent = GameData.finish(GameData.begin(pendingNested, nested), nested, true)
        assertTrue(GameData.isPartial(completeParent, "$incoming/incomplete.bin"))
        assertFalse(GameData.isPartial(completeParent, child))
        assertTrue(GameData.isPartial(done, root))
        assertTrue(GameData.isPartial(done, sibling))
        assertTrue(GameData.isPartial(GameData.begin(done, incoming), nested))
        assertTrue(GameData.isPartial(GameData.begin(done, root), nested))
        assertFalse(GameData.isPartial(GameData.begin(done, sibling), nested))
    }

    @Test
    fun aFinishedSingleFileDoesNotMakeItsUnfinishedFolderReady() {
        val folder = "/sd/paused-export"
        val marks = GameData.finish(GameData.begin(emptyList(), folder), "$folder/Data.rsdk", false)
        assertTrue(GameData.isPartial(marks, folder))
        assertTrue(GameData.isPartial(marks, "$folder/half.bin"))
        assertFalse(GameData.isPartial(marks, "$folder/Data.rsdk"))
        assertTrue(GameData.isPartial(GameData.begin(marks, folder), "$folder/Data.rsdk"))
    }

    @Test
    fun pruningDropsMarksOfWhatIsGone() {
        val marks = GameData.begin(GameData.begin(emptyList(), "/sd/gone"), "/sd/half")
        assertEquals(listOf("/sd/half"), GameData.prune(marks) { it != "/sd/gone" })
    }

    @Test
    fun yourGamesComeFirst() {
        val all = Fixtures.ports()
        val rows = listOf(PortRow(all[0], emptyList(), null), PortRow(all[1], owned("Balatro"), null), PortRow(all[2], owned("Diablo", "/sd/g"), null))
        assertEquals(listOf("db:devx", "balatro", "sonic-cd"), View.visible(rows, "", Filter.ALL, Sort.SUGGESTED).map { it.port.id })
        assertEquals(listOf("db:devx", "balatro"), View.visible(rows, "", Filter.YOURS, Sort.SUGGESTED).map { it.port.id })
        assertEquals(listOf("sonic-cd"), View.visible(rows, "sonic", Filter.ALL, Sort.SUGGESTED).map { it.port.id })
        val byName = View.visible(rows, "", Filter.ALL, Sort.TITLE_ASC).map { it.port.name.lowercase() }
        assertEquals(byName.sorted(), byName)
        assertEquals(byName.reversed(), View.visible(rows, "", Filter.ALL, Sort.TITLE_DESC).map { it.port.name.lowercase() })
        val popular = View.visible(rows, "", Filter.ALL, Sort.POPULAR).map { it.port.downloads }
        assertEquals(popular.sortedDescending(), popular)
    }

    @Test
    fun yourGamesAreTheOnesStillToSetUp() {
        val all = Fixtures.ports()
        val rows = listOf(
            PortRow(all[1], owned("Balatro"), Installed("com.example.balatro", "1.0", null, null, Trust.OK)),
            PortRow(all[2], owned("Balatro"), null),
        )
        assertEquals(listOf(all[2].id), View.visible(rows, "", Filter.YOURS, Sort.SUGGESTED).map { it.port.id })
        assertEquals(listOf(all[1].id), View.visible(rows, "", Filter.INSTALLED, Sort.SUGGESTED).map { it.port.id })
    }
}
