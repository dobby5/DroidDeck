package com.droiddeck.launcher.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ExplorerListingTest {
    @get:Rule val tmp = TemporaryFolder()

    private val exe: (File) -> Boolean = { it.extension.lowercase() in PickKind.EXE.extensions }
    private val image: (File) -> Boolean = { it.extension.lowercase() in PickKind.IMAGE.extensions }

    private fun storage(): File {
        val root = tmp.newFolder("emulated0")
        for (d in listOf("Download", "Android", "DCIM", "Games", "Documents", "Winlator", ".thumbnails", "alarms")) File(root, d).mkdirs()
        for (f in listOf("Setup.exe", "game.EXE", "cover.jpg", "notes.txt", "logo.PNG", "icon.ico", "hero.webp", ".hidden.exe")) File(root, f).writeText("x")
        return root
    }

    @Test fun everyFolderIsListedAToZAndDotFoldersAreNot() {
        val listing = explorerListing(storage(), exe)
        assertEquals(listOf("alarms", "Android", "DCIM", "Documents", "Download", "Games", "Winlator"), listing.folders.map { it.file.name })
    }

    @Test fun hiddenEntriesAreShownOnRequest() {
        val root = storage()
        val hidden = File(root, ".Games").apply { mkdirs() }
        File(hidden, "Game.exe").writeText("game")
        assertFalse(explorerListing(root, exe).folders.any { it.file.name == ".Games" })
        val listing = explorerListing(root, exe, showHidden = true)
        assertTrue(listing.folders.any { it.file.name == ".Games" })
        assertTrue(listing.files.any { it.name == ".hidden.exe" })
        assertEquals(listOf("Game.exe"), explorerListing(hidden, exe).files.map { it.name })
    }

    @Test fun onlyTheFilesThePickerTakes() {
        val root = storage()
        assertEquals(listOf("game.EXE", "Setup.exe"), explorerListing(root, exe).files.map { it.name })
        assertEquals(listOf("cover.jpg", "hero.webp", "icon.ico", "logo.PNG"), explorerListing(root, image).files.map { it.name })
        assertTrue(explorerListing(root, { false }).files.isEmpty())
    }

    @Test fun aFolderPickerCanKeepFoldersOut() {
        val listing = explorerListing(storage(), exe, browsable = { it.name != "Android" })
        assertFalse(listing.folders.any { it.file.name == "Android" })
        assertTrue(listing.folders.any { it.file.name == "Download" })
    }

    @Test fun aFolderTheAppCannotReadIsListedButMarked() {
        val root = storage()
        val locked = File(root, "Android")
        locked.setReadable(false, false)
        try {
            assumeFalse("running as root reads everything", locked.list() != null)
            val folders = explorerListing(root, exe).folders.associate { it.file.name to it.readable }
            assertFalse(folders.getValue("Android"))
            assertTrue(folders.getValue("Download"))
        } finally {
            locked.setReadable(true, false)
        }
    }

    @Test fun folderStatsCountFoldersFilesAndPossibleGames() {
        val dir = tmp.newFolder("Games")
        for (d in listOf("Witcher", "saves", ".cache")) File(dir, d).mkdirs()
        for (f in listOf("Setup.exe", "Zelda.nsp", "Mario.sfc", "track.bin", "disc.cue", "readme.txt", "archive.zip", ".hidden.exe")) File(dir, f).writeText("x")
        val stats = folderStats(dir)
        assertEquals(2, stats.folders)
        assertEquals(7, stats.files)
        assertEquals(4, stats.games)
        assertEquals(5, folderStats(dir, showHidden = true).games)
    }

    @Test fun possibleGamesAreProgramsRomsAndPs3Folders() {
        val dir = tmp.newFolder("roms")
        fun file(name: String) = File(dir, name).apply { writeText("x") }
        assertTrue(possibleGame(file("Game.EXE")))
        assertTrue(possibleGame(file("Tool.AppImage")))
        assertTrue(possibleGame(file("Game.xci")))
        assertTrue(possibleGame(file("Game.gba")))
        assertTrue(possibleGame(file("Game.iso")))
        assertFalse(possibleGame(file("Game.bin")))
        assertFalse(possibleGame(file("Game.7z")))
        assertFalse(possibleGame(file("notes.txt")))
        assertFalse(possibleGame(file("noext")))
        assertTrue(possibleGame(File(dir, "PS3_GAME").apply { mkdirs() }))
        assertFalse(possibleGame(File(dir, "Other").apply { mkdirs() }))
    }
}
