package com.droiddeck.launcher.runtime

import com.droiddeck.launcher.BuildConfig
import java.io.File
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

@RunWith(RobolectricTestRunner::class)
class DesktopCatalogTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun desktopNeedsTheCompleteCurrentPinnedPackage() {
        val root = temporary.root
        val kwin = File(root, "usr/bin/kwin_wayland").apply {
            parentFile.mkdirs()
            writeText("fixture")
        }
        val marker = File(root, ".droiddeck-pkg-${DesktopCatalog.DESKTOP_ID}")
        assertFalse(DesktopCatalog.desktopInstalled(root))
        marker.writeText("older-package")
        assertFalse(DesktopCatalog.desktopInstalled(root))
        marker.writeText("${BuildConfig.DESKTOP_KDE_TAG}\n")
        assertTrue(DesktopCatalog.desktopInstalled(root))
        val pending = File(root, DesktopRemoval.PENDING).apply { writeText(BuildConfig.DESKTOP_KDE_TAG) }
        assertFalse(DesktopCatalog.desktopInstalled(root))
        pending.delete()
        assertTrue(DesktopCatalog.desktopInstalled(root))
        kwin.delete()
        assertFalse(DesktopCatalog.desktopInstalled(root))
    }

    @Test fun anInterruptedInstallIsFoundAgainWithEverythingNeededToFinishIt() {
        val root = temporary.root
        val entry = DesktopCatalog.Entry(
            DesktopCatalog.DESKTOP_ID, "Desktop", 1, "desktop-kde-r2", "tar",
            "https://example.invalid/desktop-kde.tar.zst", "a".repeat(64), 846933224L, "", "", "",
        )
        assertTrue(DesktopCatalog.interrupted(root).isEmpty())
        File(root, ".droiddeck-pkg-${entry.id}.installing").writeText(DesktopCatalog.entryJson(entry).toString())
        File(root, ".droiddeck-pkg-emulators.installing").writeText("not json")
        File(root, ".droiddeck-pkg-emulators").writeText("1")

        val found = DesktopCatalog.interrupted(root).single()

        assertEquals(entry.id, found.id)
        assertEquals(entry.version, found.version)
        assertEquals(entry.url, found.url)
        assertEquals(entry.sha256, found.sha256)
        assertEquals(entry.size, found.size)
        assertEquals(entry.kind, found.kind)
    }

    @Test fun theBundledEmulatorsFillInWhatTheOnlineCatalogLacks() {
        val bundled = DesktopCatalog.bundled(RuntimeEnvironment.getApplication())
        assertEquals(listOf("eden", "flycast", "azahar"), bundled.map { it.id })
        assertTrue(bundled.single { it.id == "eden" }.let { !it.fromRelease && it.url.isNotEmpty() })
        assertTrue(bundled.filter { it.id != "eden" }.all { it.fromRelease && it.url.isEmpty() })
        val remote = listOf(DesktopCatalog.Entry("eden", "Eden (online)", 1, "v0.3", "appimage", "https://x/e", "a".repeat(64), 1L, "", "", "Game"))
        val merged = DesktopCatalog.withBundled(remote, bundled)!!
        assertEquals(listOf("eden", "flycast", "azahar"), merged.map { it.id })
        assertEquals("Eden (online)", merged.first().name)
        assertNull(DesktopCatalog.withBundled(null, bundled))
    }

    @Test fun aGithubPackageNeedsNoFixedBuildButAPackageWithoutEitherIsDropped() {
        val body = """{"packages":[
            {"id":"fixed","name":"Fixed","version":"1","kind":"appimage","url":"https://x/a","sha256":"${"b".repeat(64)}"},
            {"id":"paged","name":"Paged","pages":{"16384":{"url":"https://x/16k","sha256":"c"}},"url":"https://x/4k"},
            {"id":"release","name":"Release","kind":"appimage","github":"o/r","asset":"AppImage$","prerelease":true},
            {"id":"broken","name":"Broken"}
        ]}"""
        val entries = DesktopCatalog.parse(body)
        assertEquals(listOf("fixed", "paged", "release"), entries.map { it.id })
        assertEquals("https://x/4k", entries[1].url)
        assertEquals("https://x/16k", DesktopCatalog.parse(body, "16384")[1].url)
        val release = entries[2]
        assertTrue(release.fromRelease && release.prerelease)
        val built = release.withRelease(com.droiddeck.launcher.emulators.EmulatorReleases.Release("v2", "https://x/r", "d".repeat(64), 9L))
        assertEquals("v2", built.version)
        assertEquals("https://x/r", built.url)
        assertEquals("o/r", DesktopCatalog.entryFrom(DesktopCatalog.entryJson(built)).github)
        val asked = ArrayList<String>()
        val releases = DesktopCatalog.releases(release) { asked += it; """[{"tag_name":"v3","assets":[{"name":"x.AppImage","browser_download_url":"u"}]},
            {"tag_name":"v2","assets":[{"name":"x.AppImage","browser_download_url":"u","digest":"sha256:${"e".repeat(64)}"}]}]""" }
        assertEquals(listOf("v2"), releases.map { it.version })
        assertEquals("https://api.github.com/repos/o/r/releases?per_page=30", asked.single())
        assertTrue(DesktopCatalog.releases(entries[0]) { error("a fixed build asks no one") }.isEmpty())
    }
}
