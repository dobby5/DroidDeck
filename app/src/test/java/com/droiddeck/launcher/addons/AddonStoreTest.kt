package com.droiddeck.launcher.addons

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.addons.format.Archive
import com.droiddeck.addons.format.SignatureFile
import com.droiddeck.addons.store.Fetcher
import com.droiddeck.launcher.plugins.PluginRegistry
import com.droiddeck.plugin.PluginGate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A repository the user adds, an install from it, update detection and what survives a restart. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AddonStoreTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val index = "https://repo.example/stable/index.json"
    private val served = HashMap<String, ByteArray>()
    private var offline = false

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun <T> run(block: suspend () -> T): T {
        var result: Result<T>? = null
        AddonManager.launch { result = runCatching { block() } }
        val end = System.currentTimeMillis() + 10_000
        while (result == null) {
            check(System.currentTimeMillis() < end) { "timed out" }
            idle()
            Thread.sleep(5)
        }
        idle()
        return result!!.getOrThrow()
    }

    private fun dlc(version: String): ByteArray {
        val files = mapOf(
            "manifest.json" to """{"id":"com.example.counter","name":"Counter","version":"$version","apiVersion":1,"minAppVersion":"0.0.1","entryPoint":"scripts/main.js"}""",
            "scripts/main.js" to "exports.onEnable = function () {};",
        )
        val all = files + ("signature.json" to SignatureFile.encode(files.mapValues { Archive.sha256(it.value.toByteArray()) }))
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z -> all.forEach { (name, text) -> z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() } }
        return out.toByteArray()
    }

    /** Lists [version] at `counter.dlc`, which serves [content]. */
    private fun publish(version: String, content: ByteArray = dlc(version)) {
        served["https://repo.example/stable/counter.dlc"] = content
        served[index] = """
            {"format":1,"name":{"en":"Examples","de":"Beispiele"},"addons":[{"id":"com.example.counter","name":"Counter",
             "releases":[{"version":"$version","url":"counter.dlc","sha256":"${Archive.sha256(content)}","size":${content.size},"changelog":"Counts faster"}]}]}
        """.trimIndent().toByteArray()
    }

    @Before fun setUp() {
        ctx.getSharedPreferences(PluginGate.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        File(ctx.filesDir, "addons/store").deleteRecursively()
        PluginRegistry.install(ctx, AddonManager.init(ctx))
        AddonStore.fetcher = Fetcher { url, _ ->
            if (offline) throw IOException("offline")
            ByteArrayInputStream(served[url] ?: throw IOException("HTTP 404"))
        }
        idle()
    }

    @After fun tearDown() {
        AddonManager.running.values.toList().forEach { runBlocking { it.unload() } }
        AddonManager.running.clear()
        PluginRegistry.uninstall()
    }

    @Test fun addAndInstall() {
        publish("1.0.0")
        assertEquals("A repository needs an https address.", run { AddonStore.add("http://repo.example/stable/index.json") })
        assertTrue(run { AddonStore.add("https://repo.example/missing.json") }.startsWith("The repository cannot be read: HTTP 404"))
        assertEquals("Added Examples.", run { AddonStore.add(index) })
        assertEquals("This repository is already in the list.", run { AddonStore.add(" $index ") })
        assertEquals(listOf(index), AddonStore.sources.map { it.url })

        val offer = AddonStore.offers().single()
        assertFalse(offer.current)
        run { AddonManager.setDeveloperMode(true) }
        val prepared = run { AddonStore.prepare(offer) }
        assertTrue(prepared.problems.toString(), prepared.problems.isEmpty())
        assertNull(run { AddonManager.install(prepared, emptySet()) })
        assertEquals("store:$index", AddonManager.installed.single { it.id == "com.example.counter" }.source)
        assertTrue(AddonStore.offers().single().current)
        assertTrue(ctx.cacheDir.listFiles().orEmpty().none { it.name.startsWith("addon-store-") })

        publish("1.1.0")
        run { AddonStore.refresh(force = false) }
        assertFalse(AddonStore.offers().single().update)
        run { AddonStore.refresh(force = true) }
        val update = AddonStore.offers().single()
        assertTrue(update.update)
        assertEquals("1.0.0", update.installed.toString())
    }

    @Test fun mismatchRefused() {
        publish("1.2.0", dlc("1.1.0"))
        run { AddonStore.add(index) }
        run { AddonManager.setDeveloperMode(true) }
        val error = runCatching { run { AddonStore.prepare(AddonStore.offers().single()) } }.exceptionOrNull()
        assertEquals("The repository sent a different add-on or version than it lists.", error?.message)
        assertFalse(AddonManager.installed.any { it.id == "com.example.counter" })

        served["https://repo.example/stable/counter.dlc"] = "tampered".toByteArray()
        val tampered = runCatching { run { AddonStore.prepare(AddonStore.offers().single()) } }.exceptionOrNull()
        assertEquals("the package is smaller than the index says", tampered?.message)
    }

    @Test fun keepsLastGoodIndex() {
        publish("1.0.0")
        run { AddonStore.add(index) }
        offline = true
        run { AddonStore.refresh(force = true) }
        val source = AddonStore.sources.single()
        assertEquals("offline", source.error)
        assertEquals("com.example.counter", source.repository?.addons?.single()?.id)

        AddonStore.init(ctx, File(ctx.filesDir, "addons"))
        val reloaded = AddonStore.sources.single()
        assertEquals("offline", reloaded.error)
        assertEquals(1, AddonStore.offers().size)

        AddonStore.remove(index)
        assertTrue(AddonStore.sources.isEmpty())
        AddonStore.init(ctx, File(ctx.filesDir, "addons"))
        assertTrue(AddonStore.sources.isEmpty())
        assertTrue(File(ctx.filesDir, "addons/store").listFiles().orEmpty().none { it.name.endsWith(".json") && it.name != "repositories.json" })
    }
}
