package com.droiddeck.launcher.emulators

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RomScanTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(root: File, path: String, text: String = "x") = File(root, path).apply { parentFile.mkdirs(); writeText(text) }

    private fun scan(root: File, guest: String = RomFolders.FIRST_GUEST) =
        RomScan.scan(RomFolders.Folder(root.path, guest, true)).associate { it.file.relativeTo(root).path.replace('\\', '/') to it }

    @Test fun gamesAreFoundByExtensionAndPlatformFolder() {
        val root = tmp.newFolder("ROMs")
        file(root, "Zelda.sfc")
        file(root, "PS2/Okami.iso")
        file(root, "GameCube/Metroid Prime.iso")
        file(root, "misc/unknown.iso")
        file(root, "snes/readme.txt")
        val found = scan(root)
        assertEquals(setOf("Zelda.sfc", "PS2/Okami.iso", "GameCube/Metroid Prime.iso"), found.keys)
        assertEquals("ps2", found.getValue("PS2/Okami.iso").platform.id)
        assertEquals("gc", found.getValue("GameCube/Metroid Prime.iso").platform.id)
        assertEquals("/root/ROMs/PS2/Okami.iso", found.getValue("PS2/Okami.iso").guestPath)
        assertEquals("/mnt/roms/More/Zelda.sfc", scan(root, "/mnt/roms/More").getValue("Zelda.sfc").guestPath)
    }

    @Test fun theTracksADiscSheetNamesAreNotGamesOfTheirOwn() {
        val root = tmp.newFolder("ROMs")
        file(root, "psx/Game (Disc 1).cue", "FILE \"Game (Disc 1) (Track 1).bin\" BINARY\n  TRACK 01 MODE2/2352\nFILE \"Game (Disc 1) (Track 2).bin\" BINARY\n")
        file(root, "psx/Game (Disc 1) (Track 1).bin")
        file(root, "psx/Game (Disc 1) (Track 2).bin")
        file(root, "psx/Other.cue", "FILE Other.bin BINARY\n")
        file(root, "psx/Other.bin")
        file(root, "dreamcast/Shenmue.gdi", "3\n1 0 4 2352 track01.bin 0\n2 600 0 2352 \"track 02.raw\" 0\n")
        file(root, "dreamcast/track01.bin")
        file(root, "dreamcast/track 02.raw")
        file(root, "psx/Multi.m3u", "# discs\nGame (Disc 1).cue\n")
        val found = scan(root).keys
        assertEquals(setOf("psx/Multi.m3u", "psx/Other.cue", "dreamcast/Shenmue.gdi"), found)
    }

    @Test fun biosSavesHiddenAndDeepFoldersAreSkipped() {
        val root = tmp.newFolder("ROMs")
        file(root, "bios/scph1001.gba")
        file(root, "Saves/Zelda.gba")
        file(root, ".trash/Zelda.gba")
        file(root, ".hidden.gba")
        file(root, "a/b/c/d/e/f/g/Deep.gba")
        file(root, "a/b/Shallow.gba")
        assertEquals(setOf("a/b/Shallow.gba"), scan(root).keys)
    }

    @Test fun aPs3GameFolderIsOneGame() {
        val root = tmp.newFolder("ROMs")
        file(root, "PS3/Demon's Souls/PS3_GAME/USRDIR/EBOOT.BIN")
        file(root, "PS3/Demon's Souls/PS3_GAME/PARAM.SFO")
        file(root, "PS3/Demon's Souls/PS3_DISC.SFB")
        val found = scan(root)
        assertEquals(setOf("PS3/Demon's Souls"), found.keys)
        assertTrue(found.getValue("PS3/Demon's Souls").directory)
        assertEquals("ps3", found.getValue("PS3/Demon's Souls").platform.id)
    }

    @Test fun anUnreachableFolderIsNotScanned() {
        val root = tmp.newFolder("ROMs")
        file(root, "Zelda.sfc")
        assertEquals(1, RomScan.scan(listOf(RomFolders.Folder(root.path, "/root/ROMs", true))).size)
        assertEquals(0, RomScan.scan(listOf(RomFolders.Folder(root.path, "/root/ROMs", false))).size)
    }

    @Test fun titlesLoseTagsAndUnderscores() {
        assertEquals("Chrono Trigger", RomScan.displayTitle("Chrono Trigger (USA) [!]"))
        assertEquals("Super Mario World", RomScan.displayTitle("Super_Mario_World"))
        assertEquals("(USA)", RomScan.displayTitle("(USA)"))
    }
}
