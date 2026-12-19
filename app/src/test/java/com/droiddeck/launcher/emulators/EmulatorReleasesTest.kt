package com.droiddeck.launcher.emulators

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EmulatorReleasesTest {
    private val sha = "a".repeat(64)

    private val releases = """[
        {"tag_name":"v2.1","draft":true,"assets":[{"name":"app-release.apk","browser_download_url":"https://x/draft.apk"}]},
        {"tag_name":"v2.0-rc1","prerelease":true,"published_at":"2026-12-01","assets":[{"name":"app-release.apk","browser_download_url":"https://x/rc.apk"}]},
        {"tag_name":"v1.9","published_at":"2026-11-01","assets":[
            {"name":"app-debug.apk","browser_download_url":"https://x/debug.apk"},
            {"name":"app-release.apk","browser_download_url":"https://x/1.9.apk","size":1234,"digest":"sha256:$sha","updated_at":"2026-11-02"}]},
        {"tag_name":"v1.8","assets":[{"name":"source.zip","browser_download_url":"https://x/src.zip"}]},
        {"tag_name":"nightly-7","assets":[{"name":"app-release.apk","browser_download_url":"https://x/n7.apk","digest":"md5:abc"}]}
    ]"""

    @Test fun githubReleasesSkipDraftsPrereleasesAndReleasesWithoutTheAsset() {
        val source = EmulatorReleases.github("owner/app", "release\\.apk$")
        val found = EmulatorReleases.parseReleases(releases, source)
        assertEquals(listOf("v1.9", "nightly-7"), found.map { it.version })
        val first = found.first()
        assertEquals("https://x/1.9.apk", first.url)
        assertEquals(sha, first.sha256)
        assertEquals(1234L, first.size)
        assertEquals("2026-11-02", first.published)
        assertNull(found[1].sha256)
    }

    @Test fun prereleasesAndTagFiltersWhenTheSourceAsksForThem() {
        val pre = EmulatorReleases.github("owner/app", "release\\.apk$", prerelease = true)
        assertEquals(listOf("v2.0-rc1", "v1.9", "nightly-7"), EmulatorReleases.parseReleases(releases, pre).map { it.version })
        val tagged = EmulatorReleases.source(JSONObject("""{"kind":"github","repo":"o/a","asset":"release\\.apk$","tag":"^v"}"""))!!
        assertEquals(listOf("v1.9"), EmulatorReleases.parseReleases(releases, tagged).map { it.version })
    }

    @Test fun sourcesFromTheCatalog() {
        assertNull(EmulatorReleases.source(null))
        assertNull(EmulatorReleases.source(JSONObject("""{"repo":"o/a"}""")))
        val url = EmulatorReleases.source(JSONObject("""{"kind":"url","url":"https://x/a.apk","version":"1.0","sha256":"$sha"}"""))!!
        val release = EmulatorReleases.versions(url) { error("no network for a fixed URL") }.single()
        assertEquals("1.0", release.version)
        assertEquals(sha, release.sha256)
        assertNull(EmulatorReleases.source(JSONObject("""{"kind":"url","sha256":"short"}"""))!!.sha256)
    }

    @Test fun versionsAskTheRightEndpointAndSurviveBadAnswers() {
        val asked = ArrayList<String>()
        val github = EmulatorReleases.github("owner/app", "release\\.apk$")
        assertEquals("v1.9", EmulatorReleases.latest(github) { asked += it; releases }?.version)
        assertEquals("https://api.github.com/repos/owner/app/releases?per_page=30", asked.single())
        assertTrue(EmulatorReleases.versions(github) { "not json" }.isEmpty())
        assertTrue(EmulatorReleases.versions(github) { null }.isEmpty())
        val forgejo = EmulatorReleases.Source("forgejo", api = "https://git.example/api/v1/repos/o/a", asset = Regex("apk$"))
        EmulatorReleases.versions(forgejo) { asked += it; "[]" }
        assertEquals("https://git.example/api/v1/repos/o/a/releases?limit=20", asked.last())
        assertTrue(EmulatorReleases.versions(EmulatorReleases.Source("unknown")) { "[]" }.isEmpty())
    }

    @Test fun dolphinsDevelopmentBuildIsItsAndroidArtifact() {
        val body = """{"shortrev":"2512-123","date":"2026-12-10","artifacts":[
            {"system":"Windows x64","url":"https://dl/win.7z"},{"system":"Android","url":"https://dl/dolphin.apk"}]}"""
        val release = EmulatorReleases.parseDolphin(body)!!
        assertEquals("2512-123", release.version)
        assertEquals("https://dl/dolphin.apk", release.url)
        assertNull(EmulatorReleases.parseDolphin("""{"shortrev":"1","artifacts":[{"system":"Windows","url":"u"}]}"""))
    }

    @Test fun aDirectoryListingGivesTheNewestVersionsFirst() {
        val source = EmulatorReleases.Source("listing", index = "https://buildbot/stable/",
            pattern = Regex("href=\"(\\d+\\.\\d+\\.\\d+)/\""), url = "https://buildbot/stable/{version}/RetroArch.apk")
        val body = """<a href="1.19.1/"> <a href="1.20.0/"> <a href="1.9.0/"> <a href="1.20.0/"> <a href="latest/">"""
        val found = EmulatorReleases.parseListing(body, source)
        assertEquals(listOf("1.20.0", "1.19.1", "1.9.0"), found.map { it.version })
        assertEquals("https://buildbot/stable/1.20.0/RetroArch.apk", found.first().url)
    }

    @Test fun versionsCompareByNumberThenLetters() {
        assertTrue(EmulatorReleases.compare("v1.10", "1.9") > 0)
        assertTrue(EmulatorReleases.compare("2609b", "2609") > 0)
        assertTrue(EmulatorReleases.compare("2609", "2609b") < 0)
        assertEquals(0, EmulatorReleases.compare("V2.0", "v2.0"))
        assertTrue(EmulatorReleases.compare("1.0", "1.0.1") < 0)
    }

    @Test fun onlyAComparableLaterBuildIsNewer() {
        assertTrue(EmulatorReleases.newer("v1.20.0", "1.19.1"))
        assertTrue(EmulatorReleases.newer("1.0.1", "1.0"))
        assertFalse(EmulatorReleases.newer("1.0", "1.0"))
        assertFalse(EmulatorReleases.newer("1.0", "1.0.1"))
        assertFalse(EmulatorReleases.newer("nightly", "1.0"))
        assertFalse(EmulatorReleases.newer("1.0", null))
        assertFalse(EmulatorReleases.newer("1.0", ""))
        assertTrue(EmulatorReleases.newer("2609b", "2609"))
    }

    @Test fun aReusedTagIsTellingApartByItsHash() {
        val a = EmulatorReleases.Release("continuous", "u", sha256 = sha)
        val b = EmulatorReleases.Release("continuous", "u", sha256 = "b".repeat(64))
        val c = EmulatorReleases.Release("continuous", "u", published = "2026-12-01")
        assertFalse(a.identity == b.identity)
        assertEquals("continuous|2026-12-01", c.identity)
    }
}
