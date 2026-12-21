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

    @Test fun theEmulatorExtensionsFoldersChoicesUpdatesCoversAndAppImagesMoveIntoTheAddon() {
        val app = RuntimeEnvironment.getApplication()
        val files = tmp.newFolder("files")
        val data = tmp.newFolder("data")
        val more = tmp.newFolder("More ROMs")
        val session = app.getSharedPreferences("session-test", 0)
        session.edit().putString("romsDir", "/storage/emulated/0/ROMs")
            .putString("romFolders", """["/storage/emulated/0/ROMs","${more.path.replace('\\', '/')}"]""").commit()
        val choices = app.getSharedPreferences("choices-test", 0)
        choices.edit().putString("platform.psp", "ppsspp").putString("launch.ppsspp", "container").putString("launch.dolphin", "android").commit()
        val updates = app.getSharedPreferences("updates-test", 0)
        updates.edit().putString("interval", "weekly").putLong("lastCheck", 1700000000000L)
            .putString("latest.ppsspp", """{"version":"1.19","url":"https://x/1.19.apk","sha256":"","size":0,"published":"","prerelease":false}""")
            .putString("installed.org.ppsspp.ppsspp", """{"identity":"1.18|","version":"1.18","updated":5}""")
            .putString("pinned.dolphin", "2509").putLong("remind.ppsspp", 9L)
            .putString("container.pinned.eden", "v0.2.0").putString("latest.broken", "not json").commit()
        File(files, "covers/psp").mkdirs()
        File(files, "covers/psp/Patapon.iso.img").writeText("png")
        File(files, "covers/psp/Patapon.iso.miss").writeText("")
        File(files, "covers/switch/droidplay-0100000000010000.img").apply { parentFile?.mkdirs(); writeText("jpg") }
        File(files, "covers/ppsspp/Kept.iso.img").apply { parentFile?.mkdirs(); writeText("own") }
        File(files, "covers/index-Sony_-_PlayStation_Portable.txt").writeText("Patapon (USA)")
        KeyValueStore(File(data, "kv.json")).set("platform.psp", "retroarch")

        val wrote = PluginData.emulators(files, session, choices, updates, data, setOf("ppsspp")) { id -> "v0.2.0".takeIf { id == "eden" } }

        val kv = KeyValueStore(File(data, "kv.json"))
        assertEquals(listOf(more.path.replace('\\', '/')), kv.get("folders"))
        assertEquals(listOf(more.canonicalPath), FolderGrants(File(data, FolderGrants.FILE)).kept())
        assertFalse("platform.psp" in wrote)
        assertEquals("retroarch", kv.get("platform.psp"))
        assertEquals("linux", kv.get("launch.ppsspp"))
        assertEquals("android", kv.get("launch.dolphin"))
        assertEquals("weekly", kv.get("interval"))
        assertEquals(1700000000000L, kv.get("lastCheck"))
        assertEquals("1.19", (kv.get("latest.ppsspp") as Map<*, *>)["version"])
        assertEquals("1.18", (kv.get("installed.org.ppsspp.ppsspp") as Map<*, *>)["version"])
        assertEquals("v0.2.0", kv.get("linux.pinned.eden"))
        assertEquals(null, kv.get("latest.broken"))
        assertEquals("png", File(data, "files/covers/psp/Patapon.iso.img").readText())
        assertFalse(File(data, "files/covers/psp/Patapon.iso.miss").exists())
        assertEquals("jpg", File(data, "files/covers/switch/port-0100000000010000.img").readText())
        assertEquals("Patapon (USA)", File(data, "files/covers/index-Sony_-_PlayStation_Portable.txt").readText())
        assertTrue(File(files, "covers/ppsspp/Kept.iso.img").exists())
        assertTrue(File(files, "covers/index-Sony_-_PlayStation_Portable.txt").exists())
        assertFalse(File(files, "covers/psp").exists())
        assertEquals(setOf("eden"), DesktopCapability.owned(File(data, DesktopCapability.FILE)))
        assertEquals(null, session.getString("romFolders", null))
        assertEquals("/storage/emulated/0/ROMs", session.getString("romsDir", null))
        assertTrue(choices.all.isEmpty() && updates.all.isEmpty())
        assertEquals(emptySet<String>(), PluginData.emulators(files, session, choices, updates, data, setOf("ppsspp")) { null })
    }
}
