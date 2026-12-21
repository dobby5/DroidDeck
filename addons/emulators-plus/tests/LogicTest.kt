import com.droiddeck.addon.app
import kotlin.js.JSON
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LogicTest {
    private fun detect(name: String, vararg folders: String) = Platforms.detect(name, folders.toList())?.id

    private fun file(rel: String, size: Double = 1.0) = Listed(rel, false, size, 0.0)

    private fun found(vararg entries: Listed, sheets: Map<String, String> = emptyMap()) =
        Scan.found(entries.toList()) { e -> sheets[e.rel]?.let { Scan.sheetParts(extension(e.rel), it) }.orEmpty() }.associateBy { it.rel }

    @Test
    fun twentyFivePlatformsWithUniqueIdsAndFolders() {
        assertEquals(25, Platforms.all.size)
        assertEquals(Platforms.all.size, Platforms.all.map { it.id }.toSet().size)
        val folders = Platforms.all.flatMap { it.folders }
        assertEquals(folders.size, folders.toSet().size)
        assertTrue(Platforms.all.all { p -> p.folders.all { it == Platforms.folderKey(it) } })
    }

    @Test
    fun aUniqueExtensionNamesItsPlatformAnywhere() {
        assertEquals("snes", detect("Chrono Trigger.sfc"))
        assertEquals("gba", detect("Metroid.GBA", "misc"))
        assertEquals("switch", detect("Zelda.nsp"))
        assertEquals("n3ds", detect("Pokemon.3ds"))
        assertEquals("psvita", detect("Persona 4 Golden.psvita"))
        assertEquals("ps4", detect("Bloodborne.ps4"))
    }

    @Test
    fun anExtensionSeveralSystemsShareNeedsAFolder() {
        assertNull(detect("game.iso"))
        assertNull(detect("game.chd"))
        assertNull(detect("game.bin"))
        assertEquals("ps2", detect("game.iso", "PS2"))
        assertEquals("gc", detect("game.iso", "GameCube"))
        assertEquals("psx", detect("game.chd", "PlayStation 1"))
        assertEquals("megadrive", detect("Sonic.bin", "Genesis"))
        assertEquals("psp", detect("game.iso", "PS2", "PSP"))
        assertEquals("ps2", detect("game.iso", "PSP", "PS2", "Action"))
        assertNull(detect("Zelda.sfc", "N64"))
    }

    @Test
    fun switch2IsOnlyPickedByItsFolder() {
        assertEquals("switch", detect("Mario Kart World.xci"))
        assertEquals("switch2", detect("Mario Kart World.xci", "Switch 2"))
        assertEquals("switch2", detect("Mario Kart World.xci", "ns2"))
        assertEquals("gc", Platforms.forFolder("Game_Cube")?.id)
        assertEquals("megadrive", Platforms.forFolder("Mega-Drive")?.id)
        assertNull(Platforms.forFolder("Downloads"))
        assertNull(detect("README"))
        assertNull(detect("notes.txt", "SNES"))
        assertTrue(Platforms.knownExt("NUP"))
        assertEquals("snes9x_libretro_android.so", Platforms.byId("snes")?.retroArchCore)
        assertTrue(Platforms.byId("psvita")!!.idFile)
    }

    @Test
    fun gamesAreFoundByExtensionAndPlatformFolder() {
        val games = found(file("Zelda.sfc"), file("PS2/Okami.iso"), file("GameCube/Metroid Prime.iso"), file("misc/unknown.iso"), file("snes/readme.txt"))
        assertEquals(setOf("Zelda.sfc", "PS2/Okami.iso", "GameCube/Metroid Prime.iso"), games.keys)
        assertEquals("ps2", games.getValue("PS2/Okami.iso").platform.id)
        assertEquals("gc", games.getValue("GameCube/Metroid Prime.iso").platform.id)
    }

    @Test
    fun theTracksADiscSheetNamesAreNotGamesOfTheirOwn() {
        val sheets = mapOf(
            "psx/Game (Disc 1).cue" to "FILE \"Game (Disc 1) (Track 1).bin\" BINARY\n  TRACK 01 MODE2/2352\nFILE \"Game (Disc 1) (Track 2).bin\" BINARY\n",
            "psx/Other.cue" to "FILE Other.bin BINARY\n",
            "dreamcast/Shenmue.gdi" to "3\n1 0 4 2352 track01.bin 0\n2 600 0 2352 \"track 02.raw\" 0\n",
            "psx/Multi.m3u" to "# discs\nGame (Disc 1).cue\n",
        )
        val games = found(
            file("psx/Game (Disc 1).cue"), file("psx/Game (Disc 1) (Track 1).bin"), file("psx/Game (Disc 1) (Track 2).bin"),
            file("psx/Other.cue"), file("psx/Other.bin"), file("dreamcast/Shenmue.gdi"), file("dreamcast/track01.bin"),
            file("dreamcast/track 02.raw"), file("psx/Multi.m3u"), sheets = sheets,
        )
        assertEquals(setOf("psx/Multi.m3u", "psx/Other.cue", "dreamcast/Shenmue.gdi"), games.keys)
    }

    @Test
    fun aPs3GameFolderIsOneGame() {
        val games = found(Listed("PS3/Demon's Souls", true, 0.0, 5.0, sealed = true), Listed("PS3", true, 0.0, 0.0))
        assertEquals(setOf("PS3/Demon's Souls"), games.keys)
        assertTrue(games.getValue("PS3/Demon's Souls").directory)
        assertEquals("ps3", games.getValue("PS3/Demon's Souls").platform.id)
    }

    @Test
    fun titlesLoseTagsAndUnderscores() {
        assertEquals("Chrono Trigger", Scan.displayTitle("Chrono Trigger (USA) [!]"))
        assertEquals("Super Mario World", Scan.displayTitle("Super_Mario_World"))
        assertEquals("(USA)", Scan.displayTitle("(USA)"))
    }

    @Test
    fun switchTitleIdsTellGamesUpdatesAndDlcApart() {
        assertEquals(TitleKind.BASE, Switch.kind("0100000000010000"))
        assertEquals(TitleKind.UPDATE, Switch.kind("0100000000010800"))
        assertEquals(TitleKind.DLC, Switch.kind("0100000000011001"))
        assertNull(Switch.kind("short"))
        assertEquals("0100000000010000", Switch.baseOf("0100000000010800"))
        assertEquals("0100000000010000", Switch.baseOf("0100000000011001"))
        assertEquals("0100000000010000", Switch.baseOf("0100000000010000"))
        assertEquals("0100ABCD00010000", Switch.idFromName("Game [0100abcd00010000][v0].nsp"))
        assertEquals("0100000000010800", Switch.idFromName("Game 0100000000010800 v65536.nsp"))
        assertNull(Switch.idFromName("Game A0100000000010800.nsp"))
        assertEquals(65536.0, Switch.versionFromName("Game [0100000000010800][v65536].nsp"))
        assertEquals("switch2", Switch.platformOf("0400000000010000", "switch"))
        assertEquals("switch", Switch.platformOf("0100000000010000", "switch2"))
        assertEquals("switch2", Switch.platformOf(null, "switch2"))
        assertEquals(listOf("0100000000010000"), Switch.portIds(listOf("libdmhost_0100000000010000.so", "libmain.so", "dmhost_0100000000010000.so")))
    }

    @Test
    fun updatesAndDlcJoinTheirGame() {
        class F(val path: String, val id: String?)
        val files = listOf(
            F("/r/Game.nsp", "0100000000010000"), F("/r/Game [v65536].nsp", "0100000000010800"), F("/r/Game [v131072].nsp", "0100000000010800"),
            F("/r/Game DLC.nsp", "0100000000011001"), F("/r/Other.xci", null), F("/r/Lost DLC.nsp", "0100000000021001"),
        )
        val split = Switch.split(files, { it.path }, { it.id }, { fileName(it.path) })
        assertEquals(listOf("/r/Game.nsp", "/r/Other.xci"), split.games.map { it.path })
        val addons = split.addons.getValue(split.games[0])
        assertEquals(listOf(TitleKind.UPDATE, TitleKind.UPDATE, TitleKind.DLC), addons.map { it.kind })
        assertEquals(131072.0, addons[0].version)
        assertEquals(listOf("/r/Lost DLC.nsp"), split.orphans.map { it.path })
    }

    @Test
    fun namesMatchWithoutCaseAccentsOrPunctuation() {
        assertEquals("pokemonviolet", Switch.nameKey("Pokémon Violet"))
        val index = mapOf(
            "0100000000010000" to Title("0100000000010000", "Pokémon Violet", null, null),
            "0100000000020000" to Title("0100000000020000", "Pokemon Violet", "icon", null),
        )
        val names = Switch.byName(index)
        assertEquals("0100000000020000", Switch.idForName(names, "Pokemon Violet (EU) [www.example.com]"))
        assertNull(Switch.idForName(names, "Pokemon Violet Update"))
    }

    private val sha = "a".repeat(64)

    private val releases = """[
        {"tag_name":"v2.1","draft":true,"assets":[{"name":"app-release.apk","browser_download_url":"https://x/draft.apk"}]},
        {"tag_name":"v2.0-rc1","prerelease":true,"published_at":"2026-12-01","assets":[{"name":"app-release.apk","browser_download_url":"https://x/rc.apk"}]},
        {"tag_name":"v1.9","published_at":"2026-11-01","assets":[
            {"name":"app-debug.apk","browser_download_url":"https://x/debug.apk"},
            {"name":"app-release.apk","browser_download_url":"https://x/1.9.apk","size":1234,"digest":"sha256:$sha","updated_at":"2026-11-02"}]},
        {"tag_name":"v1.8","assets":[{"name":"source.zip","browser_download_url":"https://x/src.zip"}]},
        {"tag_name":"nightly-7","assets":[{"name":"app-release.apk","browser_download_url":"https://x/n7.apk","digest":"md5:abc"}]}
    ]"""

    private fun source(json: String) = Releases.source(JSON.parse(json))!!

    @Test
    fun githubReleasesSkipDraftsPrereleasesAndReleasesWithoutTheAsset() {
        val found = Releases.parseReleases(JSON.parse(releases), source("""{"kind":"github","repo":"o/a","asset":"release\\.apk$"}"""))
        assertEquals(listOf("v1.9", "nightly-7"), found.map { it.version })
        assertEquals("https://x/1.9.apk", found[0].url)
        assertEquals(sha, found[0].sha256)
        assertEquals(1234.0, found[0].size)
        assertEquals("2026-11-02", found[0].published)
        assertNull(found[1].sha256)
        val pre = source("""{"kind":"github","repo":"o/a","asset":"release\\.apk$","prerelease":true}""")
        assertEquals(listOf("v2.0-rc1", "v1.9", "nightly-7"), Releases.parseReleases(JSON.parse(releases), pre).map { it.version })
        val tagged = source("""{"kind":"github","repo":"o/a","asset":"release\\.apk$","tag":"^v"}""")
        assertEquals(listOf("v1.9"), Releases.parseReleases(JSON.parse(releases), tagged).map { it.version })
        assertNull(Releases.source(null))
        assertNull(Releases.source(JSON.parse("""{"repo":"o/a"}""")))
        assertNull(source("""{"kind":"url","sha256":"short"}""").sha256)
    }

    @Test
    fun dolphinsBuildIsItsAndroidArtifactAndAListingIsNewestFirst() {
        val dolphin = Releases.parseDolphin(JSON.parse("""{"shortrev":"2512-123","date":"2026-12-10","artifacts":[
            {"system":"Windows x64","url":"https://dl/win.7z"},{"system":"Android","url":"https://dl/dolphin.apk"}]}"""))!!
        assertEquals("2512-123", dolphin.version)
        assertEquals("https://dl/dolphin.apk", dolphin.url)
        assertNull(Releases.parseDolphin(JSON.parse("""{"shortrev":"1","artifacts":[{"system":"Windows","url":"u"}]}""")))
        val listing = Source("listing", index = "https://buildbot/stable/", pattern = Regex("href=\"(\\d+\\.\\d+\\.\\d+)/\""),
            url = "https://buildbot/stable/{version}/RetroArch.apk")
        val found = Releases.parseListing("""<a href="1.19.1/"> <a href="1.20.0/"> <a href="1.9.0/"> <a href="1.20.0/"> <a href="latest/">""", listing)
        assertEquals(listOf("1.20.0", "1.19.1", "1.9.0"), found.map { it.version })
        assertEquals("https://buildbot/stable/1.20.0/RetroArch.apk", found[0].url)
    }

    @Test
    fun versionsCompareByNumberThenLetters() {
        assertTrue(Releases.compare("v1.10", "1.9") > 0)
        assertTrue(Releases.compare("2609b", "2609") > 0)
        assertTrue(Releases.compare("2609", "2609b") < 0)
        assertEquals(0, Releases.compare("V2.0", "v2.0"))
        assertTrue(Releases.compare("1.0", "1.0.1") < 0)
        assertTrue(Releases.newer("v1.20.0", "1.19.1"))
        assertTrue(Releases.newer("1.0.1", "1.0"))
        assertFalse(Releases.newer("1.0", "1.0"))
        assertFalse(Releases.newer("1.0", "1.0.1"))
        assertFalse(Releases.newer("nightly", "1.0"))
        assertFalse(Releases.newer("1.0", null))
        assertTrue(Releases.newer("2609b", "2609"))
        assertFalse(Release("continuous", "u", sha256 = sha).identity == Release("continuous", "u", sha256 = "b".repeat(64)).identity)
        assertEquals("continuous|2026-12-01", Release("continuous", "u", published = "2026-12-01").identity)
    }

    @Test
    fun checksAreDueByTheChosenInterval() {
        val day = 24 * 3600_000.0
        assertTrue(Updates.due(Updates.START, 0.0, 10.0, false))
        assertFalse(Updates.due(Updates.START, 0.0, 10.0, true))
        assertFalse(Updates.due(Updates.DAILY, day, day * 1.5, false))
        assertTrue(Updates.due(Updates.DAILY, day, day * 2, false))
        assertTrue(Updates.due(Updates.DAILY, day * 5, day, false))
        assertFalse(Updates.due(Updates.WEEKLY, 0.0, day * 6, false))
        assertTrue(Updates.due(Updates.WEEKLY, 0.0, day * 7, false))
        assertFalse(Updates.due(Updates.NEVER, 0.0, day * 70, false))
        assertEquals(Updates.DAILY, Updates.interval())
        Updates.setInterval("hourly")
        assertEquals(Updates.DAILY, Updates.interval())
        Updates.setInterval(Updates.WEEKLY)
        assertEquals(Updates.WEEKLY, Updates.interval())
    }

    private fun installed(version: String = "1.18", updated: Double = 100.0, official: Boolean = true, origin: Origin = Origin.LAUNCHER) =
        Installed("org.ppsspp.ppsspp", version, 1.0, updated, official, null, origin, "PPSSPP")

    @Test
    fun anUpdateIsOfferedOnlyForDroidDecksOwnUnpinnedInstalls() {
        val ppsspp = Catalog.android().single { it.id == "ppsspp" }
        val latest = Release("1.19", "https://x/1.19.apk", sha)
        Updates.setLatest("ppsspp", latest)
        assertEquals("1.19", Updates.latest("ppsspp")?.version)
        assertEquals(sha, Updates.latest("ppsspp")?.sha256)
        assertEquals("1.19", Updates.available(ppsspp, installed())?.version)
        assertNull(Updates.available(ppsspp, installed(version = "1.19")))
        assertNull(Updates.available(ppsspp, installed(origin = Origin.PLAY)))
        assertNull(Updates.available(ppsspp, installed(official = false, origin = Origin.OTHER)))
        assertEquals("1.19", Updates.available(ppsspp, installed(origin = Origin.OTHER))?.version)
        assertFalse(Updates.foreign(installed(origin = Origin.OTHER)))
        assertTrue(Updates.foreign(installed(official = false, origin = Origin.OTHER)))
        assertTrue(Updates.foreign(installed(origin = Origin.PLAY)))
        Updates.setPinned("ppsspp", "1.18")
        assertNull(Updates.available(ppsspp, installed()))
        Updates.setPinned("ppsspp", null)
        // While DroidDeck's own install of a reused tag is in place, the build's identity decides.
        Updates.setRecord("org.ppsspp.ppsspp", latest, 100.0)
        assertNull(Updates.available(ppsspp, installed(version = "1.18")))
        assertEquals("1.19", Updates.available(ppsspp, installed(version = "1.18", updated = 200.0))?.version)
    }

    @Test
    fun skippingAVersionOrRemindingLaterSilencesThePrompt() {
        val ppsspp = Catalog.android().single { it.id == "ppsspp" }
        val latest = Release("1.19", "https://x/1.19.apk", sha)
        Updates.setLatest("ppsspp", latest)
        assertEquals("1.19", Updates.toAsk(ppsspp, installed())?.version)
        Updates.skip("ppsspp", latest)
        assertNull(Updates.toAsk(ppsspp, installed()))
        Updates.setLatest("ppsspp", Release("1.20", "https://x/1.20.apk", "b".repeat(64)))
        assertEquals("1.20", Updates.toAsk(ppsspp, installed(), now = 1000.0)?.version)
        Updates.remindLater("ppsspp", now = 1000.0)
        assertNull(Updates.toAsk(ppsspp, installed(), now = 2000.0))
        assertEquals("1.20", Updates.toAsk(ppsspp, installed(), now = 1000.0 + Updates.REMIND_MS + 1)?.version)
    }

    @Test
    fun aLinuxPackageUpdatesToItsCatalogBuildOrANewerReleaseWithAHash() {
        val linux = Catalog.linux().associateBy { it.id }
        val eden = linux.getValue("eden")
        assertNull(Updates.linuxAvailable(eden, eden.build!!.version, null, null))
        assertEquals(eden.build!!.version, Updates.linuxAvailable(eden, "v0.1.0", null, null))
        assertNull(Updates.linuxAvailable(eden, "v0.1.0", "v0.1.0", null))
        assertNull(Updates.linuxAvailable(eden, null, null, null))
        val flycast = linux.getValue("flycast")
        assertNull(Updates.linuxAvailable(flycast, "2.4", null, Release("2.5", "https://x/f.AppImage")))
        assertEquals("2.5", Updates.linuxAvailable(flycast, "2.4", null, Release("2.5", "https://x/f.AppImage", sha)))
        assertNull(Updates.linuxAvailable(flycast, "2.5", null, Release("2.5", "https://x/f.AppImage", sha)))
    }

    @Test
    fun foldersAreMountedUnderTheirNamesKeptUnique() {
        assertEquals(
            listOf("/mnt/roms/ROMs", "/mnt/roms/Games", "/mnt/roms/roms-2", "/mnt/roms/My_Games", "/mnt/roms/roms-3"),
            Folders.guests(listOf("/storage/1234-5678/ROMs", "/storage/emulated/0/Games", "/storage/emulated/0/Other/roms", "/sdcard/My Games", "/")),
        )
    }

    @Test
    fun aFolderIsAddedOnceMovedAndRemoved() {
        app.storage.remove("folders")
        assertTrue(Folders.add("/storage/emulated/0/A"))
        assertTrue(Folders.add("/storage/emulated/0/B"))
        assertFalse(Folders.add("/storage/emulated/0/A"))
        assertFalse(Folders.add("/storage/emulated/0/A/inner"))
        Folders.move("/storage/emulated/0/B", -1)
        assertEquals(listOf("/storage/emulated/0/B", "/storage/emulated/0/A"), Folders.added())
        Folders.remove("/storage/emulated/0/B")
        assertEquals(listOf("/storage/emulated/0/A"), Folders.added())
    }

    @Test
    fun coversAreFoundByNameRegionAndSerial() {
        val names = listOf("Super Mario World (Europe)", "Super Mario World (USA)", "Super Mario World 2 (USA)", "Zelda (Japan)")
        assertEquals("Super Mario World (USA)", Covers.nearest("Super Mario World (U) [!]", names))
        assertEquals("Super Mario World (Europe)", Covers.nearest("Super_Mario World (Europe)", names))
        assertEquals("Zelda (Japan)", Covers.nearest("Zelda", names))
        assertNull(Covers.nearest("Metroid", names))
        assertEquals("SLUS-21348", Covers.serialFromCnf("BOOT2 = cdrom0:\\SLUS_213.48;1\r\nVER = 1.00\r\n"))
        assertNull(Covers.serialFromCnf("VER = 1.00"))
        assertEquals(
            "https://raw.githubusercontent.com/libretro-thumbnails/Nintendo_-_Super_Nintendo_Entertainment_System/master/Named_Boxarts/Super%20Mario%20World%20(USA).png",
            Covers.thumbnailUrl("Nintendo_-_Super_Nintendo_Entertainment_System", "Super Mario World (USA)"),
        )
        assertEquals("https://raw.githubusercontent.com/libretro-thumbnails/X/master/Named_Boxarts/A_B.png", Covers.thumbnailUrl("X", "A/B"))
        val query = Covers.nintendoQuery("switch2", "Mario Kart™ World")!!
        assertTrue("q=Mario%20Kart%20World" in query, query)
        assertTrue("nintendoswitch2" in query)
        assertNull(Covers.nintendoQuery("switch", "0100000000010000"))
        val answer = JSON.parse<dynamic>("""{"response":{"docs":[{"title":"Mario Kart World Deluxe","image_url_sq_s":"https://a/1.png"},
            {"title":"MARIO KART™ WORLD","image_url_sq_s":"https://a/2.png"}]}}""")
        assertEquals("https://a/2.png", Covers.nintendoMatch(answer, "Mario Kart World"))
    }
}
