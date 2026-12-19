package com.droiddeck.launcher.emulators

import com.droiddeck.launcher.emulators.SwitchTitles.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
class SwitchTitlesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val base = "0100000000010000"
    private val update = "0100000000010800"
    private val dlc = "0100000000011001"

    @Test fun titleIdsTellGamesUpdatesAndDlcApart() {
        assertEquals(Kind.BASE, SwitchTitles.kind(base))
        assertEquals(Kind.UPDATE, SwitchTitles.kind(update))
        assertEquals(Kind.DLC, SwitchTitles.kind(dlc))
        assertEquals(Kind.DLC, SwitchTitles.kind("01007EF00011F002"))
        assertEquals(Kind.BASE, SwitchTitles.kind("01007EF00011E000"))
        assertNull(SwitchTitles.kind("0100000000010001"))
        assertNull(SwitchTitles.kind("not hex"))
    }

    @Test fun updatesAndDlcPointAtTheirGame() {
        assertEquals(base, SwitchTitles.baseOf(update))
        assertEquals(base, SwitchTitles.baseOf(dlc))
        assertEquals(base, SwitchTitles.baseOf(base.lowercase()))
        assertEquals("01007EF00011E000", SwitchTitles.baseOf("01007EF00011F002"))
        assertEquals("01007EF00011E000", SwitchTitles.baseOf("01007EF00011E800"))
    }

    @Test fun theTitleIdAndVersionFromAFileName() {
        assertEquals(base, SwitchTitles.idFromName("Super Mario Odyssey [0100000000010000][v0].nsp"))
        assertEquals(update, SwitchTitles.idFromName("Super Mario Odyssey (0100000000010800) (v786432).nsp"))
        assertEquals("01007EF00011E000", SwitchTitles.idFromName("01007ef00011e000.xci"))
        assertNull(SwitchTitles.idFromName("Super Mario Odyssey.nsp"))
        assertNull(SwitchTitles.idFromName("123401007EF00011E0005678.nsp"))
        assertEquals(786432L, SwitchTitles.versionFromName("Game [0100000000010800][v786432].nsp"))
        assertNull(SwitchTitles.versionFromName("Game.nsp"))
    }

    private fun nsp(name: String, entries: List<String>, contents: Map<String, String> = emptyMap()): File {
        val table = entries.joinToString("\u0000", postfix = "\u0000").toByteArray(Charsets.US_ASCII)
        val data = entries.map { contents[it].orEmpty().toByteArray() }
        val buffer = ByteBuffer.allocate(16 + entries.size * 0x18 + table.size + data.sumOf { it.size }).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("PFS0".toByteArray()).putInt(entries.size).putInt(table.size).putInt(0)
        var offset = 0L
        var nameOffset = 0
        entries.forEachIndexed { i, entry ->
            buffer.putLong(offset).putLong(data[i].size.toLong()).putInt(nameOffset).putInt(0)
            offset += data[i].size
            nameOffset += entry.length + 1
        }
        buffer.put(table)
        data.forEach { buffer.put(it) }
        return tmp.newFile(name).apply { writeBytes(buffer.array()) }
    }

    @Test fun anNspWithoutTheIdInItsNameIsReadFromItsTicket() {
        val file = nsp("Odyssey.nsp", listOf("abc.nca", "0100000000010000000000000000000a.tik", "x.cert"))
        assertEquals(base, SwitchTitles.idFromNsp(file))
        assertEquals(base, SwitchTitles.titleId(file))
        assertNull(SwitchTitles.idFromNsp(nsp("NoTicket.nsp", listOf("abc.nca"))))
        assertNull(SwitchTitles.idFromNsp(tmp.newFile("broken.nsp").apply { writeText("PFS") }))
        assertNull(SwitchTitles.titleId(tmp.newFile("Odyssey.xci").apply { writeText("x") }))
    }

    @Test fun anNspWithoutATicketIsReadFromItsContentMeta() {
        val meta = "a50dc5bf96748c7dbbd6df2e80b564d0.cnmt.xml"
        val xml = "<ContentMeta>\n  <Type>Application</Type>\n  <Id>0x0100abf008968000</Id>\n  <Content>\n" +
            "    <Id>d6cf348b8477a843c8be19b7e8f9b8ca</Id>\n  </Content>\n</ContentMeta>"
        val file = nsp("Pedang [v0].nsp", listOf("d6cf348b8477a843c8be19b7e8f9b8ca.nca", meta), mapOf(
            "d6cf348b8477a843c8be19b7e8f9b8ca.nca" to "program", meta to xml))
        assertEquals("0100ABF008968000", SwitchTitles.titleId(file))
        assertNull(SwitchTitles.idFromNsp(nsp("Empty meta.nsp", listOf(meta))))
    }

    @Test fun aFileWithoutAnIdIsMatchedByItsGamesName() {
        val index = SwitchTitles.parse(sequenceOf(
            "010015100B514000\tSuper Mario Bros.\u2122 Wonder\ticon\t",
            "0100ABF008968000\tPok\u00e9mon\u2122 Sword\ticon\t",
            "0100ABF008968800\tPok\u00e9mon\u2122 Sword\t\t",
            "0100000000020000\tTwin Release\t\t",
            "0100000000010000\tTwin Release\t\t",
            "0100000000030000\tTwin Release\ticon\t",
        ))
        val names = SwitchTitles.byName(index)
        assertEquals("010015100B514000", SwitchTitles.idForName(names, "[ROMsNS] Super Mario Bros. Wonder"))
        assertEquals("0100ABF008968000", SwitchTitles.idForName(names, "Pokemon Sword [US][v0] ROMSNS.COM"))
        assertEquals("0100000000030000", SwitchTitles.idForName(names, "Twin Release"))
        assertNull(SwitchTitles.idForName(names, "Pokemon Sword v1.3.2[UPD] ROMSNS.COM"))
        assertNull(SwitchTitles.idForName(names, "Pokemon Sword DLC Expansion Pass"))
        assertNull(SwitchTitles.idForName(names, "Pokemon Swords"))
        assertNull(SwitchTitles.idForName(names, "[ROMsNS]"))
    }

    @Test fun theIndexMapsIdsToNamesAndEshopArt() {
        val index = SwitchTitles.parse(sequenceOf(
            "# titledb abc 2026-12-16",
            "$base\tSuper Mario Odyssey\tad4d\thttps://other/banner.png",
            "0100000000020000\tNo\u2122 Art\u00ae\t\t",
            "short\tBroken",
            "",
        ))
        assertEquals(2, index.size)
        val odyssey = index.getValue(base)
        assertEquals("Super Mario Odyssey", odyssey.name)
        assertEquals("https://img-eshop.cdn.nintendo.net/i/ad4d.jpg", odyssey.iconUrl)
        assertEquals("https://other/banner.png", odyssey.bannerUrl)
        assertNull(index.getValue("0100000000020000").iconUrl)
        assertEquals("No Art", index.getValue("0100000000020000").name)
    }

    @Test fun theIndexReadsWhetherOrNotTheAssetArrivesInflated() {
        val text = "# titledb abc 2026-12-16\n$base\tSuper Mario Odyssey\t\t\n"
        val packed = java.io.ByteArrayOutputStream().also { out -> java.util.zip.GZIPOutputStream(out).use { it.write(text.toByteArray()) } }
        for (bytes in listOf(packed.toByteArray(), text.toByteArray())) {
            assertEquals(text, SwitchTitles.unpacked(bytes.inputStream()).readBytes().decodeToString())
        }
        assertEquals("", SwitchTitles.unpacked(ByteArray(0).inputStream()).readBytes().decodeToString())
    }

    @Test fun theBundledIndexHasItsHeaderAndFindsAGameByAnyOfItsIds() {
        val context = RuntimeEnvironment.getApplication()
        assertTrue(SwitchTitles.index(context).size > 1000)
        val header = SwitchTitles.indexHeader(context)
        assertTrue("header: $header", header.orEmpty().matches(Regex("# titledb \\S+ \\d{4}-\\d{2}-\\d{2}")))
        assertEquals(SwitchTitles.title(context, base)?.name, SwitchTitles.title(context, update)?.name)
        assertTrue(SwitchTitles.title(context, dlc) != null)
    }
}

class SwitchAddonsTest {
    private class Rom(val name: String) {
        val file = File(name)
    }

    @Test fun updatesAndDlcGoWithTheirGameNewestUpdateFirst() {
        val game = Rom("Odyssey [0100000000010000].nsp")
        val other = Rom("Zelda [01007EF00011E000].nsp")
        val plain = Rom("Homebrew.nro")
        val old = Rom("Odyssey [0100000000010800][v65536].nsp")
        val new = Rom("Odyssey [0100000000010800][v786432].nsp")
        val dlc = Rom("Odyssey DLC [0100000000011001].nsp")
        val orphan = Rom("Other DLC [0100000000031001].nsp")
        val split = SwitchAddons.split(listOf(dlc, old, game, plain, new, orphan, other),
            fileOf = { it.file }, idOf = { SwitchTitles.idFromName(it.name) }, nameOf = { it.name })
        assertEquals(listOf(game, plain, other), split.games)
        val addons = split.addons.getValue(game)
        assertEquals(listOf(786432L, 65536L, null), addons.map { it.version })
        assertEquals(listOf(Kind.UPDATE, Kind.UPDATE, Kind.DLC), addons.map { it.kind })
        assertNull(split.addons[other])
        assertEquals(listOf("0100000000031001"), split.orphans.map { it.titleId })
    }
}

class DroidPlayPortsTest {
    @Test fun portsAreTheTitleIdsOfTheBundledHostLibraries() {
        val names = sequenceOf(
            "AndroidManifest.xml",
            "lib/arm64-v8a/libdmhost_0100000000010000.so",
            "lib/arm64-v8a/libdmhost_01007ef00011e000.so",
            "lib/armeabi-v7a/libdmhost_0100000000010000.so",
            "lib/arm64-v8a/libdmhost_short.so",
            "assets/libdmhost_0100000000020000.so",
            "lib/arm64-v8a/libc++_shared.so",
        )
        assertEquals(listOf("0100000000010000", "01007EF00011E000"), DroidPlayPorts.fromEntries(names))
        assertEquals(listOf("0100000000030000"), DroidPlayPorts.fromEntries(sequenceOf("lib/arm64-v8a/libport_0100000000030000.so"), "libport_"))
    }
}
