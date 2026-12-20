package com.droiddeck.launcher.addons

import com.droiddeck.addons.storage.KeyValueStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PluginDataTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun theRecompsPluginsFilesMoveIntoTheAddonsStorageOnce() {
        val files = tmp.newFolder("files")
        val cache = tmp.newFolder("cache")
        val data = tmp.newFolder("data")
        File(files, "ports").mkdirs()
        File(files, "ports/delivered.json").writeText("""{"pvz|data":"/storage/emulated/0/Ports/PvZ","bad":3}""")
        File(files, "ports/partial.json").writeText("""["/storage/emulated/0/Ports/Half","folder-ready:/storage/emulated/0/Ports/Half/a"]""")
        File(files, "ports/recompa.json").writeText("{}")
        File(files, "ports-apk").mkdirs()
        File(files, "ports-apk/com.example.pvz").writeText("v1.2\nowner/pvz\n12\n1700000000000\n")
        File(files, "ports-apk/com.example.broken").writeText("")
        File(files, "ports-apk/port.pvz").writeText("com.example.pvz")
        File(files, "ports-apk/incompatible").writeText("com.example.arm32\n\nnot a package\n")
        File(cache, "ports").mkdirs()
        KeyValueStore(File(data, "kv.json")).set("partial", listOf("kept"))

        val wrote = PluginData.recomps(files, cache, data)

        assertEquals(setOf("delivered", "incompatible", "records", "portPackages"), wrote)
        val kv = KeyValueStore(File(data, "kv.json"))
        assertEquals(mapOf("pvz|data" to "/storage/emulated/0/Ports/PvZ"), kv.get("delivered"))
        assertEquals(listOf("kept"), kv.get("partial"))
        assertEquals(listOf("com.example.arm32"), kv.get("incompatible"))
        assertEquals(mapOf("com.example.pvz" to mapOf("tag" to "v1.2", "repo" to "owner/pvz", "versionCode" to 12L, "updatedAt" to 1700000000000L)), kv.get("records"))
        assertEquals(mapOf("pvz" to "com.example.pvz"), kv.get("portPackages"))
        assertFalse(File(files, "ports").exists())
        assertFalse(File(files, "ports-apk").exists())
        assertFalse(File(cache, "ports").exists())
        assertEquals(emptySet<String>(), PluginData.recomps(files, cache, data))
    }
}
