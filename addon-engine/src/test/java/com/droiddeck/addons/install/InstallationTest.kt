package com.droiddeck.addons.install

import com.droiddeck.addons.TestPackages
import com.droiddeck.addons.format.Origin
import com.droiddeck.addons.format.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InstallationTest {
    @get:Rule val tmp = TemporaryFolder()

    private val key = TestPackages.keyPair()
    private var developer = false
    private val installation by lazy { Installation(tmp.newFolder("addons"), { TestPackages.trust(key) }, Version.of("2.0.0"), { developer }) }

    private fun pkg(version: String = "1.0.0", extra: String = "", signer: java.security.KeyPair? = key, id: String = "com.example.hello") =
        TestPackages.dlc(tmp.root, TestPackages.files(TestPackages.manifest(id, extra).replace("\"1.0.0\"", "\"$version\"")), signer)

    @Test fun anImportedPackageInstallsUpdatesAndRollsBack() {
        val first = installation.prepare(pkg(extra = ", \"permissions\": [\"notifications\", \"downloads\"]"), Origin.IMPORTED, "file")
        assertTrue(first.problems.isEmpty())
        val e = first.commit(granted = setOf("downloads"))
        assertEquals(setOf("notifications", "downloads"), e.granted)
        assertEquals(Installation.PENDING_INSTALL, e.pending)
        installation.confirm(e.id)
        assertEquals("1.0.0", installation.open(e.id).manifest.version.toString())

        val update = installation.prepare(pkg("1.1.0"), Origin.IMPORTED, "file").commit()
        assertEquals(Installation.PENDING_UPDATE, update.pending)
        assertEquals("1.0.0", update.previous)
        assertTrue(installation.rollback(update.id))
        assertEquals("1.0.0", installation.get(update.id)!!.version)
        assertEquals("1.0.0", installation.open(update.id).manifest.version.toString())
    }

    @Test fun foreignSignersDowngradesAndUnsignedPackagesAreRefused() {
        installation.prepare(pkg("1.2.0"), Origin.IMPORTED, "file").commit()
        val foreign = TestPackages.keyPair()
        try { installation.prepare(pkg("1.3.0", signer = foreign), Origin.IMPORTED, "file"); fail("accepted an unknown signer") } catch (e: InstallException) { }
        assertTrue(installation.prepare(pkg("1.1.0"), Origin.IMPORTED, "file").problems.any { "older" in it })
        try { installation.prepare(pkg("2.0.0", signer = null, id = "com.example.other"), Origin.IMPORTED, "file"); fail("accepted an unsigned package") } catch (e: InstallException) { }
        developer = true
        val unsigned = installation.prepare(pkg("2.0.0", signer = null, id = "com.example.other"), Origin.DEVELOPER, "file")
        assertFalse(unsigned.pkg.trust.trusted)
        unsigned.commit()
        developer = false
        try { installation.open("com.example.other"); fail("opened an untrusted package outside developer mode") } catch (e: Exception) { }
    }

    @Test fun compatibilityAndDependenciesAreChecked() {
        val p = installation.prepare(pkg(extra = ", \"minAppVersion\": \"3.0.0\", \"dependencies\": [\"com.example.base@^1.0.0\"]"), Origin.IMPORTED, "file")
        assertTrue(p.problems.any { "DroidDeck 3.0.0" in it })
        assertTrue(p.problems.any { "com.example.base" in it })
        try { p.commit(); fail() } catch (e: InstallException) { }
    }

    @Test fun uninstallingKeepsOrDeletesDataAndBundledStaysRemoved() {
        val bundled = pkg(signer = null)
        assertEquals(listOf("com.example.hello"), installation.syncBundled(mapOf("com.example.hello" to bundled)).first)
        val data = File(installation.dataDir("com.example.hello"), "kv.json").apply { parentFile!!.mkdirs(); writeText("{}") }
        installation.uninstall("com.example.hello", keepData = true)
        assertTrue(data.isFile)
        assertNull(installation.get("com.example.hello"))
        assertTrue(installation.syncBundled(mapOf("com.example.hello" to bundled)).first.isEmpty())
        installation.restoreBundled(listOf("com.example.hello"))
        assertEquals(listOf("com.example.hello"), installation.syncBundled(mapOf("com.example.hello" to bundled)).first)
        assertTrue(installation.syncBundled(mapOf("com.example.hello" to bundled)).first.isEmpty())
        installation.uninstall("com.example.hello", keepData = false)
        assertFalse(data.exists())
    }

    @Test fun aBundledPackageOfTheSameVersionReplacesTheInstalledOneOnlyWhenItsFilesDiffer() {
        val id = "com.example.hello"
        assertEquals(listOf(id), installation.syncBundled(mapOf(id to pkg(signer = null))).first)
        installation.confirm(id)
        val digest = installation.signatureDigest(id)
        assertTrue(installation.syncBundled(mapOf(id to pkg(signer = null))).first.isEmpty())
        assertEquals(digest, installation.signatureDigest(id))

        val changed = TestPackages.dlc(tmp.root, TestPackages.files(main = "function onEnable() app.log.info('new') end"))
        assertEquals(listOf(id), installation.syncBundled(mapOf(id to changed)).first)
        assertTrue(digest != installation.signatureDigest(id))
        assertEquals(Installation.PENDING_UPDATE, installation.get(id)!!.pending)
        assertEquals("1.0.0", installation.get(id)!!.version)
    }

    @Test fun aDeveloperFolderRunsInPlaceOnlyInDeveloperMode() {
        val folder = tmp.newFolder("dev").also { dir -> TestPackages.files().forEach { (p, t) -> File(dir, p).apply { parentFile!!.mkdirs() }.writeText(t) } }
        try { installation.prepareFolder(folder); fail() } catch (e: InstallException) { }
        developer = true
        val e = installation.prepareFolder(folder).commit()
        assertEquals(folder.absolutePath, e.folder)
        File(folder, "scripts/main.js").writeText("exports.onLoad = function () {};")
        assertTrue(installation.open(e.id).contents.digests.containsKey("scripts/main.js"))
    }

    @Test fun stateSurvivesANewInstance() {
        installation.prepare(pkg(), Origin.IMPORTED, "store:test").commit()
        val again = Installation(installation.root, { TestPackages.trust(key) }, Version.of("2.0.0"), { false })
        assertEquals("store:test", again.get("com.example.hello")!!.source)
    }
}
