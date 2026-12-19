package com.droiddeck.launcher.emulators

import android.content.Context
import com.droiddeck.launcher.session.SessionPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class RomFoldersTest {
    @get:Rule val tmp = TemporaryFolder()
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test fun theFirstFolderIsRootRomsAndTheOthersAreMountedByName() {
        assertEquals(
            listOf("/root/ROMs", "/mnt/roms/Switch", "/mnt/roms/PS2_Games", "/mnt/roms/switch-2", "/mnt/roms/roms"),
            RomFolders.guests(listOf("/sdcard/ROMs", "/storage/1234/Switch", "/sdcard/PS2 Games", "/sdcard/other/switch", "/sdcard/###")),
        )
        assertEquals(emptyList<String>(), RomFolders.guests(emptyList()))
    }

    @Test fun anUnreachableFolderIsKeptAndMarked() {
        val here = tmp.newFolder("here")
        val folders = RomFolders.folders(listOf(here.path, "/nonexistent/roms"))
        assertTrue(folders[0].reachable)
        assertFalse(folders[1].reachable)
        assertEquals("/mnt/roms/roms", folders[1].guest)
        assertEquals("roms", folders[1].name)
    }

    @Test fun aFileMapsToTheGuestPathOfTheFolderHoldingIt() {
        assumeTrue("Android paths", File.separatorChar == '/')
        val folders = RomFolders.folders(listOf("/sdcard/ROMs", "/sdcard/ROMs2"), reachable = { true })
        assertEquals("/root/ROMs/snes/Zelda.sfc", RomFolders.guestPath(folders, File("/sdcard/ROMs/snes/Zelda.sfc")))
        assertEquals("/mnt/roms/ROMs2/Game.iso", RomFolders.guestPath(folders, File("/sdcard/ROMs2/Game.iso")))
        assertEquals("/root/ROMs", RomFolders.guestPath(folders, File("/sdcard/ROMs")))
        assertNull(RomFolders.guestPath(folders, File("/sdcard/ROMsX/Game.iso")))
        assertEquals("/sdcard/ROMs2", RomFolders.owner(folders, File("/sdcard/ROMs2/a/b.gba"))?.path)
    }

    @Test fun foldersAreAddedOnceMovedAndRemovedAndTheFirstIsTheSessionsRomFolder() {
        val a = tmp.newFolder("a").path
        val b = tmp.newFolder("b").path
        val c = tmp.newFolder("c").path
        RomFolders.setPaths(context, emptyList())
        assertTrue(RomFolders.add(context, a))
        assertTrue(RomFolders.add(context, "$b/"))
        assertFalse(RomFolders.add(context, "$a/"))
        assertTrue(RomFolders.add(context, c))
        assertEquals(listOf(a, b, c), RomFolders.paths(context))
        RomFolders.move(context, c, -2)
        assertEquals(listOf(c, a, b), RomFolders.paths(context))
        assertEquals(c, SessionPrefs.romsDir(context))
        RomFolders.move(context, c, -1)
        assertEquals(listOf(c, a, b), RomFolders.paths(context))
        RomFolders.remove(context, c)
        assertEquals(listOf(a, b), RomFolders.paths(context))
        assertEquals(a, SessionPrefs.romsDir(context))
    }

    @Test fun onlyFilesInsideARomFolderAreShared() {
        assumeTrue("Android paths", File.separatorChar == '/')
        val a = tmp.newFolder("shared").path
        RomFolders.setPaths(context, listOf(a))
        assertTrue(RomFolders.inside(context, File(a, "snes/game.sfc")))
        assertTrue(RomFolders.inside(context, File(a)))
        assertFalse(RomFolders.inside(context, File("$a-other/game.sfc")))
        assertFalse(RomFolders.inside(context, File(a, "../escape.sfc")))
    }

    @Test fun theOldSingleRomFolderCarriesOver() {
        context.getSharedPreferences("session", Context.MODE_PRIVATE).edit().clear().commit()
        assertEquals(emptyList<String>(), RomFolders.paths(context))
        SessionPrefs.setRomsDir(context, "/sdcard/ROMs")
        assertEquals(listOf("/sdcard/ROMs"), RomFolders.paths(context))
    }
}
