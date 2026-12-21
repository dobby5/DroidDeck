package com.droiddeck.launcher.ui

import com.droiddeck.launcher.addons.AddonEntries
import com.droiddeck.launcher.frontend.Library
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Entries add-ons put into the Library: their tab, its place among the Library's own tabs, and platform groups. */
class LibraryAddonEntriesTest {
    private fun item(id: String, group: String?) =
        AddonEntries.Item("test.retro", id, id, null, null, group, null, installed = true, screen = "ui/game.json", params = emptyMap())

    private fun entry(id: String, group: String?) = item(id, group).let { LibraryEntry(addonKey(it), it.source, it.title, null, null, true, addon = it) }

    private val steam = LibraryEntry("app:440", Library.SOURCE_STEAM, "Team Fortress 2", Library.SteamGame(440, "Team Fortress 2", null, "Steam library"), null, true)

    @Test fun anAddonsEntriesOpenLikeGamesAndGetATabOfTheirOwn() {
        val e = entry("a", "PS1")
        assertEquals("app:addon:test.retro:a", e.key)
        assertEquals("addon:test.retro", e.source)
        assertEquals(listOf(Library.SOURCE_STEAM, "addon:test.retro"), librarySources(listOf(steam, e), emptyList()))
        assertTrue(inLibrarySource(LIBRARY_ALL, e, emptySet()))
        assertTrue(inLibrarySource(LIBRARY_FAVORITES, e, setOf(e.favoriteKey)))
    }

    @Test fun anAddonsTabFirstFollowsCustomGamesAndKeepsWhereTheUserMovesIt() {
        val tab = "addon:test.retro"
        assertEquals(
            listOf(LIBRARY_FAVORITES, Library.SOURCE_STEAM, "epic", Library.ADDED, tab, LIBRARY_HIDDEN),
            placeLibraryTabs(listOf("epic"), DEFAULT_LIBRARY_PLACES, listOf(tab)),
        )
        val moved = libraryPlacesOf(listOf(tab, LIBRARY_FAVORITES, Library.SOURCE_STEAM, "epic"), listOf(tab))
        assertEquals(tab, placeLibraryTabs(listOf("epic"), moved, listOf(tab)).first())
        assertTrue(libraryTabHideable(tab))
        assertEquals(listOf(Library.SOURCE_STEAM), librarySources(listOf(steam, entry("a", null)), emptyList(), offTabs = setOf(tab, LIBRARY_HIDDEN)))
    }

    @Test fun groupsFollowPcGamesInTheOrderTheAddonListsThem() {
        val list = listOf(entry("snes", "SNES"), steam, entry("ps1", "PS1"), entry("snes2", "SNES"))
        assertEquals(
            listOf("app:440", "app:addon:test.retro:ps1", "app:addon:test.retro:snes", "app:addon:test.retro:snes2"),
            byPlatform(list, groups = listOf("PS1", "SNES")).map { it.key },
        )
        assertEquals(PLATFORM_PC, platformOf(steam))
    }
}
