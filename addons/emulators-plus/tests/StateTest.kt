import com.droiddeck.addon.obj
import com.droiddeck.addon.promise
import com.droiddeck.addon.testing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StateTest {
    private val roms = "/storage/emulated/0/ROMs"
    private val card = "/storage/1234-5678/Games"

    /** DroidDeck's ROM folder with PPSSPP installed, one added folder, and PPSSPP's Android app installed by DroidDeck. */
    private fun device(): MutableList<String> {
        val started = ArrayList<String>()
        val ppsspp = Catalog.android().single { it.id == "ppsspp" }
        testing.stub("emulators.romsFolder") { roms }
        testing.stub("emulators.list") {
            listOf(
                obj("id" to "ppsspp", "name" to "PPSSPP", "system" to "PSP", "program" to "/usr/bin/ppsspp", "installed" to true,
                    "extensions" to listOf("iso", "cso"), "folders" to listOf("psp"), "atPanel" to false),
                obj("id" to "dolphin", "name" to "Dolphin", "system" to "GameCube", "program" to "/usr/bin/dolphin", "installed" to false,
                    "extensions" to listOf("iso"), "folders" to listOf("gc", "wii"), "atPanel" to false),
            )
        }
        testing.stub("folders.stat") { obj("kind" to "folder", "size" to 0, "modified" to 0) }
        testing.stub("session.guestPath") { args -> (args[0] as String).replace(roms, "/root/ROMs") }
        testing.stub("folders.walk") { args ->
            val entries = if (args[0] == roms) listOf(
                obj("path" to "psp", "kind" to "folder", "size" to 0, "modified" to 0),
                obj("path" to "psp/Patapon.iso", "kind" to "file", "size" to 5000, "modified" to 1),
                obj("path" to "snes/Zelda.sfc", "kind" to "file", "size" to 10, "modified" to 1),
            ) else listOf(obj("path" to "gc/Metroid Prime.iso", "kind" to "file", "size" to 9000, "modified" to 1))
            obj("entries" to entries, "truncated" to false)
        }
        testing.stub("packages.info") { args ->
            val names = args[0].unsafeCast<Array<String>>()
            if ("org.ppsspp.ppsspp" in names) listOf(
                obj("name" to "org.ppsspp.ppsspp", "versionName" to "1.18", "versionCode" to 118, "updatedAt" to 5, "signers" to listOf(ppsspp.signers.first()),
                    "targetSdk" to 34, "permissions" to emptyList<String>(), "granted" to emptyList<String>(), "launchable" to true, "label" to "PPSSPP",
                    "installer" to "launcher"),
            ) else emptyList()
        }
        testing.stub("net.request") { obj("ok" to false, "status" to 404, "headers" to obj(), "body" to "", "url" to "", "json" to null) }
        testing.stub("emulators.start") { args -> started += "linux ${args[0]} ${args[1]}"; true }
        testing.stub("packages.start") { args -> started += "android ${args[0].component} ${args[0].data}"; "started" }
        return started
    }

    @Test
    fun aScanListsTheGamesOfEveryFolderInTheLibrary() = promise {
        device()
        Folders.add(card)
        State.refreshInstalled()
        State.scan()
        assertEquals(listOf("Zelda", "Metroid Prime", "Patapon"), State.roms.map { it.name })
        assertEquals(listOf("snes", "gc", "psp"), State.roms.map { it.platform })
        View.publish(force = true)
        val library = testing.entries("library")
        assertEquals(3, library.size)
        assertEquals("library_tab", testing.entriesTab())
        val patapon = library.single { it.title == "Patapon" }
        assertEquals("ui/rom.json", patapon.screen)
        assertEquals("PlayStation Portable", patapon.group)
        assertEquals("PSP", patapon.badge)
        assertEquals(true, patapon.installed)
        // RetroArch's Android app is not installed and DroidDeck runs no SNES emulator.
        assertEquals(false, library.single { it.title == "Zelda" }.installed)
    }

    @Test
    fun eachEmulatorHasOneCardInPlaceOfTheLaunchersOwn() = promise {
        device()
        State.refreshInstalled()
        View.publish(force = true)
        val cards = testing.entries("desktop").associateBy { it.id as String }
        assertEquals("ppsspp", cards.getValue("ppsspp").emulator)
        assertEquals("package:org.ppsspp.ppsspp", cards.getValue("ppsspp").image)
        assertEquals(false, cards.getValue("ppsspp").available)
        // Neither DroidDeck's Dolphin nor its Android app is installed: the one card offers both.
        assertEquals("dolphin", cards.getValue("dolphin").emulator)
        assertEquals(true, cards.getValue("dolphin").available)
        assertEquals("badge_get", cards.getValue("dolphin").badge)
        assertEquals(true, cards.getValue("eden").available)
        assertNull(cards.getValue("eden").emulator)
    }

    @Test
    fun theLaunchersOwnEmulatorInstallsAndGoesThroughItsPackageList() = promise {
        device()
        val calls = ArrayList<String>()
        testing.stub("emulators.install") { args -> calls += "install ${args[0]}"; true }
        testing.stub("emulators.remove") { args -> calls += "remove ${args[0]}"; true }
        State.refreshInstalled()
        Installs.linux(State.emu("dolphin")!!, null)
        Installs.removeLinux(State.emu("ppsspp")!!)
        assertEquals(listOf("install dolphin", "remove ppsspp"), calls)
        assertTrue(State.progress.isEmpty())
    }

    @Test
    fun aGameStartsTheWayThePlayerChose() = promise {
        val started = device()
        State.refreshInstalled()
        State.scan()
        val patapon = State.roms.single { it.name == "Patapon" }
        val ppsspp = State.emu("ppsspp")!!
        assertEquals(Ways.ANDROID, State.way(ppsspp, patapon))
        assertTrue(Play.start(patapon.id))
        State.setWayChoice("ppsspp", Ways.LINUX)
        assertTrue(Play.start(patapon.id))
        assertEquals(
            listOf("android org.ppsspp.ppsspp/org.ppsspp.ppsspp.PpssppActivity content://launcher.addondocuments$roms/psp/Patapon.iso", "linux ppsspp $roms/psp/Patapon.iso"),
            started,
        )
        val page = View.rom(patapon.id)!!
        assertEquals(true, page["ways"])
        assertEquals(Ways.LINUX, page["way"])
    }
}
