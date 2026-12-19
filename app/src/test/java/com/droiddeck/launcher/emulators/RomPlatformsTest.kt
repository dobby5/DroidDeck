package com.droiddeck.launcher.emulators

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RomPlatformsTest {
    private fun detect(name: String, vararg folders: String) = RomPlatforms.detect(File(name), folders.toList())?.id

    @Test fun twentyFivePlatformsWithUniqueIdsAndFolders() {
        assertEquals(25, RomPlatforms.all.size)
        assertEquals(RomPlatforms.all.size, RomPlatforms.all.map { it.id }.toSet().size)
        val folders = RomPlatforms.all.flatMap { it.folders }
        assertEquals(folders.size, folders.toSet().size)
        assertTrue(RomPlatforms.all.all { p -> p.folders.all { it == RomPlatforms.folderKey(it) } })
    }

    @Test fun aUniqueExtensionNamesItsPlatformAnywhere() {
        assertEquals("snes", detect("Chrono Trigger.sfc"))
        assertEquals("gba", detect("Metroid.GBA", "misc"))
        assertEquals("switch", detect("Zelda.nsp"))
        assertEquals("n3ds", detect("Pokemon.3ds"))
        assertEquals("psvita", detect("Persona 4 Golden.psvita"))
        assertEquals("ps4", detect("Bloodborne.ps4"))
    }

    @Test fun anExtensionSeveralSystemsShareNeedsAFolder() {
        assertNull(detect("game.iso"))
        assertNull(detect("game.chd"))
        assertNull(detect("game.bin"))
        assertEquals("ps2", detect("game.iso", "PS2"))
        assertEquals("gc", detect("game.iso", "GameCube"))
        assertEquals("psx", detect("game.chd", "PlayStation 1"))
        assertEquals("megadrive", detect("Sonic.bin", "Genesis"))
    }

    @Test fun theNearestPlatformFolderDecides() {
        assertEquals("psp", detect("game.iso", "PS2", "PSP"))
        assertEquals("ps2", detect("game.iso", "PSP", "PS2", "Action"))
        assertNull(detect("Zelda.sfc", "N64"))
    }

    @Test fun switch2IsOnlyPickedByItsFolder() {
        assertEquals("switch", detect("Mario Kart World.xci"))
        assertEquals("switch2", detect("Mario Kart World.xci", "Switch 2"))
        assertEquals("switch2", detect("Mario Kart World.xci", "ns2"))
    }

    @Test fun folderNamesIgnoreCaseAndPunctuation() {
        assertEquals("gc", RomPlatforms.forFolder("Game_Cube")?.id)
        assertEquals("megadrive", RomPlatforms.forFolder("Mega-Drive")?.id)
        assertEquals("nds", RomPlatforms.forFolder("Nintendo DS")?.id)
        assertNull(RomPlatforms.forFolder("Downloads"))
    }

    @Test fun filesWithoutAnExtensionOrOfUnknownTypeAreNoGames() {
        assertNull(detect("README"))
        assertNull(detect("notes.txt", "SNES"))
        assertFalse(RomPlatforms.knownExt("txt"))
        assertTrue(RomPlatforms.knownExt("NUP"))
    }

    @Test fun retroArchCoresAndThumbnailsForTheSystemsItRuns() {
        assertEquals("snes9x_libretro_android.so", RomPlatforms.byId("snes")?.retroArchCore)
        assertEquals("Nintendo_-_Super_Nintendo_Entertainment_System", RomPlatforms.byId("snes")?.thumbnails?.single())
        assertNull(RomPlatforms.byId("switch")?.retroArchCore)
        assertNull(RomPlatforms.byId(null))
        assertTrue(RomPlatforms.byId("psvita")!!.idFile)
    }
}
