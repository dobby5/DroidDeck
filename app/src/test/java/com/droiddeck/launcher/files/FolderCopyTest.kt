package com.droiddeck.launcher.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FolderCopyTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun link(at: File, to: File): Boolean = runCatching { Files.createSymbolicLink(at.toPath(), to.toPath()) }.isSuccess

    private fun entries(zip: File) = ZipFile(zip).use { z -> z.entries().asSequence().map { it.name }.toSet() }

    @Test fun aCopyReplacesOnlyFilesItDidNotAlreadyCopy() {
        val src = tmp.newFolder("ed1")
        File(src, "a.bin").writeText("AAAA")
        val target = File(tmp.newFolder("dst"), "game")
        val record = File(tmp.root, "record.json")
        FolderCopy.copy(FolderCopy.Plan(src, target, zip = false, record = record))
        // Another edition: same name, size and modified time, different bytes, from another folder.
        val other = tmp.newFolder("ed2")
        File(other, "a.bin").writeText("BBBB")
        File(other, "a.bin").setLastModified(File(src, "a.bin").lastModified())
        FolderCopy.copy(FolderCopy.Plan(other, target, zip = false, record = record))
        assertEquals("BBBB", File(target, "a.bin").readText())
        File(target, "a.bin").setLastModified(1000)
        FolderCopy.copy(FolderCopy.Plan(other, target, zip = false, record = record))
        assertEquals(1000L, File(target, "a.bin").lastModified())
        assertTrue(target.listFiles()!!.none { it.name.endsWith(".part") })
        File(target.parentFile, "keep.zip").writeText("old")
        File(target.parentFile, "keep.zip.part").writeText("mine")
        FolderCopy.copy(FolderCopy.Plan(src, File(target.parentFile, "keep.zip"), zip = true))
        assertEquals("mine", File(target.parentFile, "keep.zip.part").readText())
    }

    @Test fun aMoveEmptiesTheSourceButWhatItKeeps() {
        val src = tmp.newFolder("install")
        File(src, "Data/sub").mkdirs()
        File(src, "Data/sub/b.pak").writeText("BB")
        File(src, "a.bin").writeText("AAAA")
        File(src, ".droiddeck-store.json").writeText("{}")
        val target = File(tmp.newFolder("port"), "game")
        val plan = FolderCopy.Plan(src, target, zip = false, record = File(tmp.root, "mv.json"), move = true, keep = setOf(".droiddeck-store.json"))
        assertEquals(target, FolderCopy.copy(plan))
        assertEquals("AAAA", File(target, "a.bin").readText())
        assertEquals("BB", File(target, "Data/sub/b.pak").readText())
        assertEquals(listOf(".droiddeck-store.json"), src.list()!!.toList())
    }

    @Test fun aStoppedMoveFinishesWhenStartedAgain() {
        val src = tmp.newFolder("half")
        (1..3).forEach { File(src, "f$it.bin").writeText("x".repeat(it)) }
        val target = File(tmp.newFolder("to"), "game")
        val plan = FolderCopy.Plan(src, target, zip = false, record = File(tmp.root, "half.json"), move = true)
        var stop = false
        assertThrows(InterruptedException::class.java) { FolderCopy.copy(plan, { stop }) { stop = true } }
        assertTrue(File(target, "f1.bin").isFile)
        assertFalse(File(src, "f1.bin").exists())
        FolderCopy.copy(plan)
        assertEquals(listOf("f1.bin", "f2.bin", "f3.bin"), target.list()!!.sorted())
        assertFalse(src.exists())
        assertEquals(target, FolderCopy.copy(plan))
    }

    @Test fun movingAfterACopyTakesOnlyWhatWasCopied() {
        val src = tmp.newFolder("copied")
        File(src, "a.bin").writeText("AAAA")
        val target = File(tmp.newFolder("dest"), "game")
        val record = File(tmp.root, "c.json")
        FolderCopy.copy(FolderCopy.Plan(src, target, zip = false, record = record))
        File(src, "b.bin").writeText("B")
        FolderCopy.copy(FolderCopy.Plan(src, target, zip = false, record = record, move = true))
        assertEquals(listOf("a.bin", "b.bin"), target.list()!!.sorted())
        assertFalse(src.exists())
    }

    @Test fun aMoveIntoAZipTakesTheFilesOnlyOnceTheArchiveIsWhole() {
        val src = tmp.newFolder("zipme")
        File(src, "d").mkdirs()
        File(src, "d/x.txt").writeText("X")
        val zip = FolderCopy.copy(FolderCopy.Plan(src, File(tmp.newFolder("z"), "game"), zip = true, move = true))
        assertEquals(File(tmp.root, "z/game.zip"), zip)
        ZipFile(zip).use { assertEquals("X", it.getInputStream(it.getEntry("d/x.txt")).bufferedReader().readText()) }
        assertFalse(src.exists())
    }

    @Test fun aZipMoveRetriedKeepsTheArchiveItAlreadyMade() {
        val src = tmp.newFolder("zipretry")
        File(src, "a.txt").writeText("A")
        File(src, "b.txt").writeText("B")
        val out = File(tmp.newFolder("zr"), "game")
        val zip = FolderCopy.copy(FolderCopy.Plan(src, out, zip = true))
        File(src, "a.txt").delete()
        FolderCopy.copy(FolderCopy.Plan(src, out, zip = true, move = true))
        assertEquals(setOf("a.txt", "b.txt"), entries(zip))
        assertFalse(src.exists())
        FolderCopy.copy(FolderCopy.Plan(src, out, zip = true, move = true))
        ZipFile(zip).use { z -> assertEquals(2, z.size()) }
    }

    @Test fun aNewArchiveGoesBesideOneThatIsKept() {
        val src = tmp.newFolder("keepzip")
        File(src, "a.txt").writeText("A")
        val dir = tmp.newFolder("zips")
        File(dir, "game.zip").writeText("prior")
        val out = FolderCopy.copy(FolderCopy.Plan(src, File(dir, "game.zip"), zip = true, keepExistingZip = true))
        assertEquals(File(dir, "game (2).zip"), out)
        assertEquals("prior", File(dir, "game.zip").readText())
        assertEquals(setOf("a.txt"), entries(out))
        assertThrows(IllegalArgumentException::class.java) { FolderCopy.Plan(src, File(dir, "game.zip"), zip = true, move = true, keepExistingZip = true) }
        assertEquals("A", File(src, "a.txt").readText())
    }

    @Test fun aMoveNeverDeletesASourceWhoseOutputWasChanged() {
        val src = tmp.newFolder("guard")
        File(src, "a.bin").writeText("AAAA")
        val target = File(tmp.newFolder("guardout"), "game")
        val record = File(tmp.root, "guard.json")
        FolderCopy.copy(FolderCopy.Plan(src, target, zip = false, record = record))
        File(target, "a.bin").writeText("BBBB")
        File(target, "a.bin").setLastModified(File(src, "a.bin").lastModified())
        FolderCopy.copy(FolderCopy.Plan(src, target, zip = false, record = record, move = true))
        assertEquals("AAAA", File(target, "a.bin").readText())
    }

    @Test fun aSourceThatChangesWhileItIsReadLeavesTheOldCopy() {
        val src = tmp.newFolder("moving")
        File(src, "a.bin").writeText("NEW!")
        val target = File(tmp.newFolder("out"), "game").apply { mkdirs() }
        File(target, "a.bin").writeText("old")
        val plan = FolderCopy.Plan(src, target, zip = false, record = File(tmp.root, "moving.json"))
        val touched = AtomicBoolean(false)
        assertThrows(IOException::class.java) {
            FolderCopy.copy(plan) { if (touched.compareAndSet(false, true)) File(src, "a.bin").setLastModified(5_000) }
        }
        assertEquals("old", File(target, "a.bin").readText())
        assertTrue(target.listFiles()!!.none { it.name.endsWith(".part") })
        FolderCopy.copy(plan)
        assertEquals("NEW!", File(target, "a.bin").readText())
    }

    @Test fun onlyTheNamedFilesAreTaken() {
        val src = tmp.newFolder("named")
        File(src, "properties").mkdirs()
        File(src, "properties/a.xml").writeText("a")
        File(src, "main.pak").writeText("pak")
        File(src, "Game.exe").writeText("exe")
        val target = File(tmp.newFolder("namedout"), "t")
        val only = listOf("main.pak", "properties").map { FolderCopy.locate(src, it)!! }
        FolderCopy.copy(FolderCopy.Plan(src, target, zip = false, only = only, move = true))
        assertEquals("a", File(target, "properties/a.xml").readText())
        assertEquals("pak", File(target, "main.pak").readText())
        assertFalse(File(target, "Game.exe").exists())
        assertEquals(listOf("Game.exe"), src.list()!!.toList())
        val one = File(tmp.newFolder("one"), "Data.rsdk").apply { writeText("data") }
        val out = File(tmp.root, "v3")
        assertEquals(File(out, "Data.rsdk"), FolderCopy.copy(FolderCopy.Plan(one.parentFile, out, zip = false, only = listOf(one))))
    }

    @Test fun overlappingFoldersAreRefused() {
        val game = tmp.newFolder("Game")
        File(game, "A").mkdirs()
        File(game, "A/a.bin").writeText("12345")
        assertTrue(FolderCopy.overlaps(File(game, "A"), game))
        assertTrue(FolderCopy.overlaps(game, File(game, "A/out")))
        assertFalse(FolderCopy.overlaps(File(game, "A"), File(game, "B")))
        assertFalse(FolderCopy.overlaps(File(tmp.root, "Gam"), game))
        assertThrows(FolderCopy.Overlap::class.java) { FolderCopy.copy(FolderCopy.Plan(File(game, "A"), game, zip = false)) }
        assertEquals("12345", File(game, "A/a.bin").readText())
    }

    @Test fun locateFindsANamedFileWithoutCase() {
        val root = tmp.newFolder("game")
        File(root, "Data/Sub").mkdirs()
        File(root, "Data/Sub/diabdat.mpq").writeText("x")
        assertTrue(FolderCopy.locate(root, "DIABDAT.MPQ")!!.path.equals(File(root, "Data/Sub/diabdat.mpq").path, ignoreCase = true))
        assertNull(FolderCopy.locate(root, "missing.bin"))
        assertNull(FolderCopy.locate(root, "../game"))
    }

    @Test fun aLinkInTheTargetCannotCarryACopyOutside() {
        val src = tmp.newFolder("lsrc")
        File(src, "sub").mkdirs()
        File(src, "sub/a.bin").writeText("x")
        val outside = tmp.newFolder("outside")
        val target = tmp.newFolder("ltarget")
        assumeTrue("this host cannot make symbolic links", link(File(target, "sub"), outside))
        assertThrows(IOException::class.java) { FolderCopy.copy(FolderCopy.Plan(src, target, zip = false)) }
        assertFalse(File(outside, "a.bin").exists())
        val deeper = tmp.newFolder("lsrc2")
        File(deeper, "sub/new").mkdirs()
        File(deeper, "sub/new/b.bin").writeText("y")
        assertThrows(IOException::class.java) { FolderCopy.copy(FolderCopy.Plan(deeper, target, zip = false)) }
        assertFalse(File(outside, "new").exists())
    }

    @Test fun locateDoesNotSearchLinkedFoldersOutside() {
        val src = tmp.newFolder("game2")
        val outside = tmp.newFolder("elsewhere")
        File(outside, "DIABDAT.MPQ").writeText("x")
        assumeTrue("this host cannot make symbolic links", link(File(src, "link"), outside))
        assertNull(FolderCopy.locate(src, "DIABDAT.MPQ"))
        assertNull(FolderCopy.locate(src, "link/DIABDAT.MPQ"))
    }

    @Test fun deleteDoesNotFollowLinks() {
        val dir = tmp.newFolder("gone")
        File(dir, "a/b").mkdirs()
        File(dir, "a/b/c.txt").writeText("c")
        val outside = tmp.newFolder("kept")
        File(outside, "k.txt").writeText("k")
        val linked = link(File(dir, "a/out"), outside)
        assertTrue(FolderCopy.delete(dir))
        assertFalse(dir.exists())
        if (linked) assertEquals("k", File(outside, "k.txt").readText())
        assertEquals(1L, FolderCopy.size(outside))
    }
}
