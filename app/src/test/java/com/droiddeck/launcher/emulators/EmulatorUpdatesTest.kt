package com.droiddeck.launcher.emulators

import android.content.Context
import com.droiddeck.launcher.emulators.AndroidEmulatorUpdates.DAILY
import com.droiddeck.launcher.emulators.AndroidEmulatorUpdates.NEVER
import com.droiddeck.launcher.emulators.AndroidEmulatorUpdates.START
import com.droiddeck.launcher.emulators.AndroidEmulatorUpdates.WEEKLY
import com.droiddeck.launcher.emulators.EmulatorReleases.Release
import com.droiddeck.launcher.runtime.DesktopCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class EmulatorUpdatesTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val day = 24 * 3600_000L
    private val sha = "c".repeat(64)

    private val app get() = AndroidEmulators.catalog(context).single { it.id == "ppsspp" }

    private fun installed(version: String = "1.18", updated: Long = 100L, official: Boolean = true,
                          origin: AndroidEmulators.Origin = AndroidEmulators.Origin.DROIDDECK) =
        AndroidEmulators.Installed("org.ppsspp.ppsspp", version, 1, updated, official, null, origin)

    @Before fun clean() {
        context.getSharedPreferences("emulator_updates", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun checksAreDueByTheChosenInterval() {
        val now = 30 * day
        assertTrue(AndroidEmulatorUpdates.due(START, now, now, checkedThisStart = false))
        assertFalse(AndroidEmulatorUpdates.due(START, 0, now, checkedThisStart = true))
        assertTrue(AndroidEmulatorUpdates.due(DAILY, now - day, now, true))
        assertFalse(AndroidEmulatorUpdates.due(DAILY, now - day + 1, now, false))
        assertFalse(AndroidEmulatorUpdates.due(WEEKLY, now - 6 * day, now, false))
        assertTrue(AndroidEmulatorUpdates.due(WEEKLY, now - 7 * day, now, false))
        assertTrue(AndroidEmulatorUpdates.due(WEEKLY, now + day, now, false))
        assertFalse(AndroidEmulatorUpdates.due(NEVER, 0, now, false))
    }

    @Test fun theIntervalDefaultsToDailyAndRefusesUnknownValues() {
        assertEquals(DAILY, AndroidEmulatorUpdates.interval(context))
        AndroidEmulatorUpdates.setInterval(context, WEEKLY)
        assertEquals(WEEKLY, AndroidEmulatorUpdates.interval(context))
        AndroidEmulatorUpdates.setInterval(context, "hourly")
        assertEquals(DAILY, AndroidEmulatorUpdates.interval(context))
    }

    @Test fun aStoredReleaseReadsBackWhole() {
        val release = Release("v1.19", "https://x/a.apk", sha, 42L, "2026-12-01", prerelease = true)
        val back = AndroidEmulatorUpdates.fromJson(AndroidEmulatorUpdates.toJson(release))!!
        assertEquals(release.identity, back.identity)
        assertEquals(42L, back.size)
        assertTrue(back.prerelease)
        assertNull(AndroidEmulatorUpdates.fromJson(AndroidEmulatorUpdates.toJson(Release("v", "u")))!!.sha256)
        assertNull(AndroidEmulatorUpdates.fromJson("{"))
        assertNull(AndroidEmulatorUpdates.fromJson(null))
    }

    @Test fun newerComparesWithWhatDroidDeckInstalledWhileThatInstallIsInPlace() {
        val latest = Release("continuous", "u", sha)
        val record = AndroidEmulatorUpdates.Record(latest.identity, "continuous", 100L)
        assertFalse(AndroidEmulatorUpdates.newer(latest, installed("abc", 100L), record))
        assertTrue(AndroidEmulatorUpdates.newer(Release("continuous", "u", "d".repeat(64)), installed("abc", 100L), record))
        assertFalse(AndroidEmulatorUpdates.newer(Release("1.0", "u"), installed("1.1", 100L), AndroidEmulatorUpdates.Record("x", "1.1", 100L)))
        assertTrue(AndroidEmulatorUpdates.newer(Release("1.19", "u"), installed("1.18", 999L), record))
        assertFalse(AndroidEmulatorUpdates.newer(Release("continuous", "u", sha), installed("abc", 999L), record))
    }

    @Test fun anUpdateIsOfferedOnlyForDroidDecksOwnUnpinnedInstalls() {
        AndroidEmulatorUpdates.setLatest(context, app.id, Release("v1.19", "u", sha))
        assertEquals("v1.19", AndroidEmulatorUpdates.available(context, app, installed())?.version)
        assertNull(AndroidEmulatorUpdates.available(context, app, null))
        assertNull(AndroidEmulatorUpdates.available(context, app, installed(official = false)))
        assertNull(AndroidEmulatorUpdates.available(context, app, installed(origin = AndroidEmulators.Origin.PLAY)))
        assertNull(AndroidEmulatorUpdates.available(context, app, installed(version = "1.19")))
        AndroidEmulatorUpdates.setPinned(context, app.id, "1.18")
        assertNull(AndroidEmulatorUpdates.available(context, app, installed()))
        AndroidEmulatorUpdates.setPinned(context, app.id, null)
        assertEquals("v1.19", AndroidEmulatorUpdates.available(context, app, installed())?.version)
    }

    @Test fun skippingAVersionOrRemindingLaterSilencesThePrompt() {
        val update = Release("v1.19", "u", sha)
        AndroidEmulatorUpdates.setLatest(context, app.id, update)
        val now = 10 * day
        assertEquals("v1.19", AndroidEmulatorUpdates.toAsk(context, app, installed(), now)?.version)
        AndroidEmulatorUpdates.remindLater(context, app.id, now)
        assertNull(AndroidEmulatorUpdates.toAsk(context, app, installed(), now + day - 1))
        assertEquals("v1.19", AndroidEmulatorUpdates.toAsk(context, app, installed(), now + day)?.version)
        AndroidEmulatorUpdates.skip(context, app.id, update)
        assertNull(AndroidEmulatorUpdates.toAsk(context, app, installed(), now + 2 * day))
        AndroidEmulatorUpdates.setLatest(context, app.id, Release("v1.20", "u", "e".repeat(64)))
        assertEquals("v1.20", AndroidEmulatorUpdates.toAsk(context, app, installed(), now + 2 * day)?.version)
    }

    private fun entry(version: String = "v0.2.1", github: String = "", asset: String = "") = DesktopCatalog.Entry(
        "eden", "Eden", 1, version, "appimage", if (github.isEmpty()) "https://x/eden.AppImage" else "", "", 0L, "", "", "Game",
        github, asset,
    )

    @Test fun aContainerPackageUpdatesWhenTheCatalogPinsAnotherBuild() {
        assertEquals("v0.2.1", ContainerEmulatorUpdates.available(entry(), "v0.2.0", null, null))
        assertNull(ContainerEmulatorUpdates.available(entry(), "v0.2.1", null, null))
        assertNull(ContainerEmulatorUpdates.available(entry(), null, null, null))
        assertNull(ContainerEmulatorUpdates.available(entry(), "v0.2.0", "v0.2.0", null))
        assertNull(ContainerEmulatorUpdates.available(entry(version = ""), "v0.2.0", null, null))
    }

    @Test fun aGithubPackageUpdatesToANewerReleaseThatPublishesItsHash() {
        val github = entry(version = "", github = "flyinghead/flycast", asset = "AppImage$")
        assertTrue(github.fromRelease)
        assertEquals("v2.5", ContainerEmulatorUpdates.available(github, "v2.4", null, Release("v2.5", "u", sha)))
        assertNull(ContainerEmulatorUpdates.available(github, "v2.4", null, Release("v2.5", "u")))
        assertNull(ContainerEmulatorUpdates.available(github, "v2.5", null, Release("v2.5", "u", sha)))
        assertNull(ContainerEmulatorUpdates.available(github, "v2.6", null, Release("v2.5", "u", sha)))
        assertNull(ContainerEmulatorUpdates.available(github, "v2.4", "v2.4", Release("v2.5", "u", sha)))
        assertNull(ContainerEmulatorUpdates.available(github, "v2.4", null, null))
    }

    @Test fun pinsAndLatestReleasesAreKeptPerPackage() {
        ContainerEmulatorUpdates.setPinned(context, "eden", "v0.2.0")
        assertEquals("v0.2.0", ContainerEmulatorUpdates.pinned(context, "eden"))
        assertNull(ContainerEmulatorUpdates.pinned(context, "flycast"))
        ContainerEmulatorUpdates.setPinned(context, "eden", null)
        assertNull(ContainerEmulatorUpdates.pinned(context, "eden"))
        ContainerEmulatorUpdates.setLatest(context, "flycast", Release("v2.5", "u", sha))
        assertEquals("v2.5", ContainerEmulatorUpdates.latest(context, "flycast")?.version)
        assertNull(AndroidEmulatorUpdates.latest(context, "flycast"))
    }

    @Test fun whereAGameStarts() {
        assertEquals(EmulatorChoices.ANDROID, EmulatorChoices.resolve(EmulatorChoices.ANDROID, container = true, android = true))
        assertEquals(EmulatorChoices.CONTAINER, EmulatorChoices.resolve(EmulatorChoices.CONTAINER, container = true, android = true))
        assertEquals(EmulatorChoices.CONTAINER, EmulatorChoices.resolve(EmulatorChoices.ANDROID, container = true, android = false))
        assertEquals(EmulatorChoices.ANDROID, EmulatorChoices.resolve(EmulatorChoices.CONTAINER, container = false, android = true))
        assertEquals(EmulatorChoices.ANDROID, EmulatorChoices.resolve(null, container = true, android = true))
        assertEquals(EmulatorChoices.CONTAINER, EmulatorChoices.resolve(null, container = true, android = false))
        assertNull(EmulatorChoices.resolve(EmulatorChoices.ANDROID, container = false, android = false))
    }

    @Test fun choicesAreSavedPerPlatformAndPerEmulator() {
        EmulatorChoices.setPlatformEmulator(context, "switch", "eden")
        EmulatorChoices.setLaunchWith(context, "eden", EmulatorChoices.ANDROID)
        assertEquals("eden", EmulatorChoices.platformEmulator(context, "switch"))
        assertNull(EmulatorChoices.platformEmulator(context, "ps2"))
        assertEquals(EmulatorChoices.ANDROID, EmulatorChoices.launchWith(context, "eden"))
        EmulatorChoices.setPlatformEmulator(context, "switch", null)
        assertNull(EmulatorChoices.platformEmulator(context, "switch"))
    }
}
