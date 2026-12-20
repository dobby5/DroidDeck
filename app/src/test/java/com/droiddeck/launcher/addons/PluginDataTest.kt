package com.droiddeck.launcher.addons

import com.droiddeck.addons.storage.KeyValueStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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

    @Test fun theSyncthingPluginsHomeAndChoicesMoveIntoTheAddonsData() {
        val files = tmp.newFolder("files")
        val data = tmp.newFolder("data")
        val home = File(files, "syncthing").apply { mkdirs() }
        File(home, "config.xml").writeText("<configuration/>")
        File(home, "cert.pem").writeText("cert")
        File(home, "key.pem").writeText("key")
        File(home, "index-v2").mkdirs()
        File(home, "index-v2/main.db").writeText("db")
        File(home, "syncthing.log").writeText("log")
        File(home, "gui.sock").writeText("")
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("syncthing-test", 0)
        prefs.edit().putBoolean("enabled", true).putBoolean("pause-applied", true).putString("gui-password", "secret")
            .putString("run", "background").putBoolean("wifi-only", true).commit()
        KeyValueStore(File(data, "settings.json")).set("wifiOnly", false)

        assertTrue(PluginData.syncthing(files, prefs, data))

        assertEquals("<configuration/>", File(data, "files/syncthing/config.xml").readText())
        assertEquals("key", File(data, "files/syncthing/key.pem").readText())
        assertEquals("db", File(data, "process/syncthing/index-v2/main.db").readText())
        assertFalse(File(data, "process/syncthing/syncthing.log").exists())
        assertFalse(File(data, "process/syncthing/gui.sock").exists())
        assertFalse(home.exists())
        val kv = KeyValueStore(File(data, "kv.json"))
        assertEquals(true, kv.get("enabled"))
        assertEquals(true, kv.get("pauseApplied"))
        assertEquals("secret", kv.get("guiPassword"))
        assertEquals(null, kv.get("paused"))
        val settings = KeyValueStore(File(data, "settings.json"))
        assertEquals("background", settings.get("run"))
        assertEquals(false, settings.get("wifiOnly"))
        assertTrue(prefs.all.isEmpty())
        assertFalse(PluginData.syncthing(files, prefs, data))
    }
}
