package com.droiddeck.addons.format

import com.droiddeck.addons.TestPackages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class FormatTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun problems(json: String): List<String> = try {
        Manifest.parse(json); emptyList()
    } catch (e: ManifestException) {
        e.problems
    }

    private fun verify(file: File, origin: Origin = Origin.IMPORTED, trust: TrustStore = TrustStore.EMPTY, dev: Boolean = false): VerifiedPackage {
        val contents = Archive.extract(file, tmp.newFolder())
        return PackageVerifier.verify(contents, origin, trust, dev)
    }

    private inline fun <reified T : Throwable> rejects(block: () -> Unit): String {
        try { block() } catch (e: Throwable) { if (e is T) return e.message ?: ""; throw e }
        fail("expected ${T::class.simpleName}")
        error("unreachable")
    }

    @Test fun aCompleteManifestParses() {
        val m = Manifest.parse(TestPackages.manifest(extra = """, "permissions": ["network", "notifications"], "network": {"hosts": ["api.github.com", "*.example.org"]},
            "dependencies": ["other@^1.2.0", {"id": "third", "version": ">=2", "optional": true}], "enabledByDefault": true,
            "settings": [{"key": "name", "type": "text", "title": "@locale:name", "default": "Deck"}, {"key": "mode", "type": "choice", "title": "Mode", "options": [{"value": "a", "label": "A"}], "default": "a"}],
            "navigation": [{"id": "hello", "title": "@locale:title", "screen": "ui/main.json", "placement": "more", "after": "stores"}]"""))
        assertEquals("com.example.hello", m.id)
        assertEquals(Version.of("1.0.0"), m.version)
        assertTrue(m.allowsHost("api.github.com"))
        assertTrue(m.allowsHost("cdn.example.org"))
        assertFalse(m.allowsHost("evil.com"))
        assertTrue(m.dependencies[0].range.matches(Version.of("1.9.0")))
        assertFalse(m.dependencies[0].range.matches(Version.of("2.0.0")))
        assertTrue(m.dependencies[1].optional)
        assertEquals("ui/main.json", m.navigation.single().screen)
    }

    @Test fun manifestProblemsAreAllReported() {
        val p = problems("""{"id": "Bad Id", "name": "", "version": "one", "apiVersion": 99, "entryPoint": "../main.js", "permissions": ["root"], "colour": 1}""")
        listOf("unknown field 'colour'", "id must", "name must", "version must", "apiVersion", "entryPoint", "unknown permission 'root'")
            .forEach { want -> assertTrue("missing '$want' in $p", p.any { it.contains(want) }) }
        assertTrue(problems(TestPackages.manifest(extra = """, "permissions": ["network"]""")).any { "network.hosts" in it })
        assertTrue(problems(TestPackages.manifest(extra = """, "dependencies": ["com.example.hello"]""")).any { "itself" in it })
        assertTrue(problems(TestPackages.manifest(extra = """, "gameActions": "actions"""")).any { "listed under exports" in it })
        assertTrue(problems(TestPackages.manifest(extra = """, "exports": ["actions"], "gameActions": "actions"""")).any { "library.read" in it })
        assertEquals("actions", Manifest.parse(TestPackages.manifest(extra = """, "exports": ["actions"], "permissions": ["library.read"], "gameActions": "actions"""")).gameActions)
    }

    @Test fun versionsCompareNumerically() {
        assertTrue(Version.of("0.8.0085") > Version.of("0.8.9"))
        assertTrue(Version.of("1.0.0-beta") < Version.of("1.0.0"))
        assertEquals(Version.of("1.0"), Version.of("1.0.0"))
        assertTrue(VersionRange.parse("~1.2.0")!!.matches(Version.of("1.2.9")))
        assertFalse(VersionRange.parse("~1.2.0")!!.matches(Version.of("1.3.0")))
        assertTrue(VersionRange.parse(">=1.0 <2")!!.matches(Version.of("1.5")))
    }

    @Test fun aTrustedSignatureIsAccepted() {
        val key = TestPackages.keyPair()
        val pkg = verify(TestPackages.dlc(tmp.root, TestPackages.files(), key), trust = TestPackages.trust(key))
        assertTrue(pkg.trust.trusted)
        assertFalse(pkg.trust.privileged)
        assertEquals(Signatures.keyId(TestPackages.publicKey(key)), pkg.trust.signer)
    }

    /** Produced by tools/addons/dlc.py, whose ECDSA implementation is independent of the JCA. */
    @Test fun signaturesFromTheDeveloperToolVerify() {
        val publicKey = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEYP7UuiVanTHJYet0xjVtaMBJuJI7Yfps5mliLmDyn7Z5A/4QCLi8maQa6elWKLxk8vGyDC1+n1F3o8KU1EYimQ=="
        val signature = "MEUCIHg3TcW6lWM0U2nsYDycnkk/koLnzqBasTAgbEE5VGzyAiEAn9INte/VPZNasbpa27/+XNiksl12JjnV391uiKhTuWw="
        val files = mapOf("manifest.json" to "{}", "scripts/main.js" to "exports.x = 1;").mapValues { Archive.sha256(it.value.toByteArray()) }
        assertTrue(Signatures.verify(Signatures.payload(files), signature, publicKey))
        assertFalse(Signatures.verify(Signatures.payload(files + ("scripts/extra.js" to files.getValue("scripts/main.js"))), signature, publicKey))
        assertEquals("5a7a78cca4a0f420d9bc62bb669c3c2759e39f723d3ae10dcbe0f0815a07ecd4", Signatures.keyId(publicKey))
    }

    @Test fun importsMustBeSignedByATrustedKey() {
        val key = TestPackages.keyPair()
        assertTrue("not signed" in rejects<PackageException> { verify(TestPackages.dlc(tmp.root, TestPackages.files())) })
        assertTrue("unknown key" in rejects<PackageException> { verify(TestPackages.dlc(tmp.root, TestPackages.files(), key)) })
        val dev = verify(TestPackages.dlc(tmp.root, TestPackages.files(), key), dev = true)
        assertFalse(dev.trust.trusted)
        assertEquals(Origin.DEVELOPER, dev.trust.origin)
        assertTrue(verify(TestPackages.dlc(tmp.root, TestPackages.files()), origin = Origin.BUNDLED).trust.privileged)
    }

    @Test fun tamperedOrExtraFilesAreRefused() {
        val key = TestPackages.keyPair()
        val trust = TestPackages.trust(key)
        assertTrue("digest" in rejects<PackageException> { verify(TestPackages.dlc(tmp.root, TestPackages.files(), key, tamper = mapOf("scripts/main.js" to "for (;;) {}")), trust = trust) })
        assertTrue("not listed" in rejects<PackageException> { verify(TestPackages.dlc(tmp.root, TestPackages.files(), key, tamper = mapOf("scripts/extra.js" to "x")), trust = trust) })
        val other = TestPackages.keyPair()
        val forged = TestPackages.dlc(tmp.root, TestPackages.files(), other)
        assertTrue("unknown key" in rejects<PackageException> { verify(forged, trust = trust) })
    }

    @Test fun privilegedPermissionsNeedAPrivilegedSigner() {
        val key = TestPackages.keyPair()
        val files = TestPackages.files(TestPackages.manifest(extra = """, "permissions": ["process.native"]"""))
        assertTrue("privileged" in rejects<PackageException> { verify(TestPackages.dlc(tmp.root, files, key), trust = TestPackages.trust(key)) })
        assertTrue(verify(TestPackages.dlc(tmp.root, files, key), trust = TestPackages.trust(key, privileged = true)).trust.privileged)
        assertTrue("privileged" in rejects<PackageException> { verify(TestPackages.dlc(tmp.root, files, key), dev = true) })
    }

    @Test fun programsAreDeclaredAndShippedPerAbi() {
        assertTrue(problems(TestPackages.manifest(extra = """, "programs": ["tool"]""")).any { "process.native" in it })
        val manifest = TestPackages.manifest(extra = """, "permissions": ["process.native"], "programs": ["tool"]""")
        assertEquals(listOf("tool"), Manifest.parse(manifest).programs)
        val shipped = TestPackages.files(manifest) + ("bin/arm64-v8a/tool" to "ELF")
        assertEquals(setOf("bin/arm64-v8a/tool"), verify(TestPackages.dlc(tmp.root, shipped), origin = Origin.BUNDLED).contents.digests.keys.filter { it.startsWith("bin/") }.toSet())
        for (stray in listOf("bin/arm64-v8a/other", "bin/mips/tool", "bin/tool")) {
            val files = TestPackages.files(manifest) + (stray to "ELF")
            assertTrue(stray, stray in rejects<PackageException> { verify(TestPackages.dlc(tmp.root, files), origin = Origin.BUNDLED) })
        }
    }

    @Test fun filesTheManifestNamesMustExist() {
        val files = TestPackages.files(TestPackages.manifest(extra = """, "icon": "assets/icon.png""""))
        assertTrue("assets/icon.png" in rejects<PackageException> { verify(TestPackages.dlc(tmp.root, files), origin = Origin.BUNDLED) })
    }

    @Test fun archivesCannotEscapeOrCollide() {
        for (name in listOf("../evil.js", "/abs.js", "a/../../b.js", "a\\b.js", ".hidden")) {
            val f = File(tmp.root, "bad-${name.hashCode()}.dlc").also { TestPackages.zip(it, mapOf(name to "x")) }
            rejects<ArchiveException> { Archive.extract(f, tmp.newFolder()) }
        }
        val dup = File(tmp.root, "dup.dlc").also { TestPackages.zip(it, mapOf("Main.js" to "a", "main.js" to "b")) }
        assertTrue("twice" in rejects<ArchiveException> { Archive.extract(dup, tmp.newFolder()) })
        val big = File(tmp.root, "big.dlc").also { TestPackages.zip(it, mapOf("a.txt" to "x".repeat(5000))) }
        rejects<ArchiveException> { Archive.extract(big, tmp.newFolder(), ArchiveLimits(maxTotalBytes = 1000)) }
        val ok = Archive.extract(File(tmp.root, "ok.dlc").also { TestPackages.zip(it, mapOf("ui/main.json" to "{}")) }, tmp.newFolder())
        assertNotNull(ok.file("ui/main.json"))
    }

    @Test fun developerFoldersLeaveOutHiddenEntriesAndSources() {
        val dir = tmp.newFolder("dev")
        File(dir, "scripts").mkdirs()
        File(dir, "scripts/main.js").writeText("exports.x = 1;")
        File(dir, ".git").mkdirs()
        File(dir, ".git/HEAD").writeText("ref")
        File(dir, ".editorconfig").writeText("root = true")
        File(dir, "src").mkdirs()
        File(dir, "src/Main.kt").writeText("fun x() = 1")
        File(dir, "tests").mkdirs()
        File(dir, "tests/MainTest.kt").writeText("class MainTest")
        File(dir, "settings.gradle.kts").writeText("rootProject.name = \"dev\"")
        File(dir, "build.gradle.kts").writeText("plugins { id(\"com.droiddeck.addon\") }")
        File(dir, ".droiddeck/build/a b").mkdirs()
        File(dir, ".droiddeck/build/a b/x.js").writeText("")
        File(dir, "assets/src").mkdirs()
        File(dir, "assets/src/kept.txt").writeText("kept")
        assertEquals(setOf("assets/src/kept.txt", "scripts/main.js"), Archive.scan(dir).digests.keys)
        File(dir, "a b.js").writeText("x")
        assertTrue("a b.js" in rejects<ArchiveException> { Archive.scan(dir) })
    }

    @Test fun updatesKeepTheirSigner() {
        val a = Trust(Origin.IMPORTED, "a", null, trusted = true, privileged = false)
        val b = Trust(Origin.IMPORTED, "b", null, trusted = true, privileged = false)
        val bundled = Trust(Origin.BUNDLED, null, null, trusted = true, privileged = true)
        assertTrue(PackageVerifier.mayUpdate(a, a, developerMode = false))
        assertFalse(PackageVerifier.mayUpdate(a, b, developerMode = false))
        assertTrue(PackageVerifier.mayUpdate(bundled, b, developerMode = false))
        assertTrue(PackageVerifier.mayUpdate(a, bundled, developerMode = false))
    }
}
