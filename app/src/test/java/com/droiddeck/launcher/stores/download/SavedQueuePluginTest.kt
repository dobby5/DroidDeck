package com.droiddeck.launcher.stores.download

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.launcher.R
import com.droiddeck.launcher.plugins.PluginRegistry
import com.droiddeck.plugin.DownloadProvider
import com.droiddeck.plugin.DroidDeckPlugin
import com.droiddeck.plugin.PluginDescriptor
import com.droiddeck.plugin.PluginGate
import com.droiddeck.plugin.PluginHost
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SavedQueuePluginTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val resumed = mutableListOf<String>()
    private val key = "steam:jobs-1"

    private val descriptor = PluginDescriptor(
        "jobs", R.string.plugins_group, R.string.plugins_hint, enabledByDefault = false, downloads = listOf("jobs"),
    ) {
        object : DroidDeckPlugin {
            override fun register(host: PluginHost) {
                host.downloads.provider("jobs", object : DownloadProvider {
                    override val label = R.string.plugins_group
                    override fun route(origin: String) = "setup"
                    override fun resume(job: String): Boolean { resumed += job; return true }
                })
            }
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun saved(): List<String> {
        assertTrue(SavedQueue.save(emptyList())!!.get())
        val rows = JSONArray(File(app.filesDir, "store-queue.json").readText())
        return (0 until rows.length()).map { rows.getJSONObject(it).getString("key") }
    }

    @After fun tearDown() {
        PluginRegistry.uninstall()
        SavedQueue.settle(key)
        DownloadQueue.dropHeld(key)
        app.getSharedPreferences(PluginGate.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun aSavedJobWaitsForItsPluginAndIsRestoredOnce() {
        PluginRegistry.install(app, listOf(descriptor))
        idle()
        val row = JSONObject().put("paused", true).put("key", key).put("origin", "jobs:1").put("job", JSONObject().put("n", 1))
        SavedQueue.restoreRows(app, listOf(row to SavedQueue.rowOf(row)))
        idle()
        assertTrue(resumed.isEmpty())
        assertEquals(listOf(key), saved())

        PluginRegistry.setEnabled("jobs", true)
        idle()
        assertEquals(1, resumed.size)
        assertEquals(1, JSONObject(resumed.single()).getInt("n"))
        assertTrue(saved().isEmpty())

        PluginRegistry.setEnabled("jobs", false)
        idle()
        PluginRegistry.setEnabled("jobs", true)
        idle()
        assertEquals(1, resumed.size)
    }

    @Test fun aJobSavedBeforeRowsKeptTheirOriginBelongsToItsIdPrefix() {
        val row = JSONObject().put("key", "steam:recomps-store-pvz").put("job", JSONObject())
        assertEquals("recomps:", SavedQueue.rowOf(row).origin)
        val current = JSONObject().put("key", "steam:recomps-store-pvz").put("origin", "recomps:pvz").put("job", JSONObject())
        assertEquals("recomps:pvz", SavedQueue.rowOf(current).origin)
    }
}
