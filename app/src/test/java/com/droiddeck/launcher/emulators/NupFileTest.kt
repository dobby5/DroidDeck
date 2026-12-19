package com.droiddeck.launcher.emulators

import com.droiddeck.launcher.emulators.SwitchTitles.Kind
import com.droiddeck.launcher.frontend.Library
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
class NupFileTest {
    @get:Rule val tmp = TemporaryFolder()

    private val oot = "0400486024DEC000"
    private val ootUpdate = "0400486024DEC800"
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0x10, 'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte())

    private class Pkg(val id: String, val kind: Int, val version: Int, val tlvs: List<Pair<Int, ByteArray>> = emptyList())

    private fun tlvs(list: List<Pair<Int, ByteArray>>): ByteArray = ByteArrayOutputStream().apply {
        for ((type, body) in list) {
            write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putShort(type.toShort()).putShort(0.toShort()).putInt(body.size).array())
            write(body)
        }
    }.toByteArray()

    private fun localized(lang: String, data: ByteArray): ByteArray =
        byteArrayOf(lang.length.toByte()) + lang.toByteArray() +
            ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.size).array() + data

    /** A container laid out as SPEC.md describes it: superblock, table of contents, package records, then metadata. */
    private fun nup(file: File, packages: List<Pkg>): File {
        val metas = packages.map { tlvs(it.tlvs) }
        val toc = 0x80L
        var metaAt = toc + 0x30 + packages.size * 0x40L
        val out = ByteBuffer.allocate((metaAt + metas.sumOf { it.size }).toInt()).order(ByteOrder.LITTLE_ENDIAN)
        out.put("NUP".toByteArray()).put(1.toByte()).putShort(0x80.toShort()).putShort(1.toShort()).putLong(toc).putLong(0x30 + packages.size * 0x40L)
        out.position(0x48); out.putInt(packages.size)
        out.position(toc.toInt())
        out.put("TOC".toByteArray()).put(1.toByte()).putInt(packages.size)
        out.position((toc + 0x30).toInt())
        packages.forEachIndexed { i, p ->
            val at = out.position()
            out.putLong(p.id.toULong(16).toLong()).putInt(0).putInt(1).putInt(2).putInt(p.version).put(p.kind.toByte())
            out.position(at + 0x20)
            if (metas[i].isEmpty()) out.putLong(0).putInt(0) else { out.putLong(metaAt).putInt(metas[i].size); metaAt += metas[i].size }
            out.position(at + 0x40)
        }
        metas.forEach { out.put(it) }
        file.parentFile?.mkdirs()
        return file.apply { writeBytes(out.array()) }
    }

    private val name = "The Legend of Zelda: Ocarina of Time"

    private fun ocarina(file: File = tmp.newFile("Ocarina.nup")) = nup(file, listOf(
        Pkg(oot, 0, 65536, listOf(1 to ByteArray(16), 5 to name.toByteArray(), 3 to jpeg, 8 to "base".toByteArray())),
        Pkg(ootUpdate, 1, 131072, listOf(5 to name.toByteArray())),
    ))

    @Test fun packagesComeWithTheirIdKindVersionAndName() {
        val packages = NupFile.packages(ocarina())
        assertEquals(listOf(oot, ootUpdate), packages.map { it.titleId })
        assertEquals(listOf(Kind.BASE, Kind.UPDATE), packages.map { it.kind })
        assertEquals(listOf(65536L, 131072L), packages.map { it.version })
        assertEquals(name, NupFile.base(packages)?.name)
        assertTrue(packages[0].hasIcon)
        assertFalse(packages[1].hasIcon)
    }

    @Test fun theIconIsTheBasePackagesImage() {
        assertArrayEquals(jpeg, NupFile.icon(ocarina()))
        val bare = nup(tmp.newFile("Bare.nup"), listOf(Pkg(oot, 0, 0, listOf(5 to name.toByteArray()))))
        assertNull(NupFile.icon(bare))
    }

    @Test fun localizedNamesAndIconsStandInForTheDefaultOnes() {
        val file = nup(tmp.newFile("Local.nup"), listOf(
            Pkg(oot, 0, 0, listOf(9 to localized("en-US", name.toByteArray()), 10 to localized("en-US", jpeg))),
        ))
        assertEquals(name, NupFile.base(NupFile.packages(file))?.name)
        assertArrayEquals(jpeg, NupFile.icon(file))
    }

    @Test fun somethingElseOrACutOffFileIsNoNup() {
        assertTrue(NupFile.packages(tmp.newFile("Empty.nup")).isEmpty())
        assertTrue(NupFile.packages(tmp.newFile("Other.nup").apply { writeBytes(ByteArray(0x200) { 7 }) }).isEmpty())
        val whole = ocarina().readBytes()
        assertTrue(NupFile.packages(tmp.newFile("Cut.nup").apply { writeBytes(whole.copyOf(0xC0)) }).isEmpty())
    }

    @Test fun theTitleIdOfANupComesFromItsTableOfContents() {
        assertEquals(oot, SwitchTitles.titleId(ocarina(File(tmp.root, "Ocarina of Time.nup"))))
        assertEquals("0400486024DEC000", SwitchTitles.idFromName("Game 0400486024DEC000.nup"))
    }

    @Test fun theTitleIdTellsSwitch2GamesFromSwitchOnes() {
        assertTrue(SwitchTitles.isSwitch2(oot))
        assertFalse(SwitchTitles.isSwitch2("0100000000010000"))
        assertEquals("switch2", SwitchTitles.platformOf(oot, "switch"))
        assertEquals("switch", SwitchTitles.platformOf("0100000000010000", "switch2"))
        assertEquals("switch2", SwitchTitles.platformOf(null, "switch2"))
    }

    @Test fun aScannedNupIsASwitch2GameWithTheUpdateItCarries() {
        val root = tmp.newFolder("ROMs")
        ocarina(File(root, "The Legend of Zelda - Ocarina of Time [0400486024DEC000][v131072].nup"))
        File(root, "switch2/Super Mario Odyssey [0100000000010000][v0].nsp").apply { parentFile!!.mkdirs(); writeText("x") }
        val roms = Library.scanRoms(RuntimeEnvironment.getApplication(), listOf(RomFolders.Folder(root.path, RomFolders.FIRST_GUEST, true)))
            .associateBy { it.titleId }
        val zelda = roms.getValue(oot)
        assertEquals("switch2", zelda.platform)
        assertEquals(name, zelda.name)
        assertEquals(listOf(ootUpdate to 131072L), zelda.addons.map { it.titleId to it.version })
        assertEquals("switch", roms.getValue("0100000000010000").platform)
    }
}
