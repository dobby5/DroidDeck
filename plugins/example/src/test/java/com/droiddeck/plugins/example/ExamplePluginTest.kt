package com.droiddeck.plugins.example

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.plugin.DownloadProvider
import com.droiddeck.plugin.PluginDownloads
import com.droiddeck.plugin.PluginEvents
import com.droiddeck.plugin.PluginHost
import com.droiddeck.plugin.PluginNavigation
import com.droiddeck.plugin.PluginSettings
import com.droiddeck.plugin.PluginValue
import com.droiddeck.plugin.PluginWork
import com.droiddeck.plugin.WorkTicket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Records what a plugin registers, with values kept in a map the way the host keeps them in its storage. */
class RecordingHost(override val id: String, private val stored: MutableMap<String, Any> = mutableMapOf()) : PluginHost {
    override val context: Context = ApplicationProvider.getApplicationContext()
    override val scope: CoroutineScope = TestScope()
    override val active = true
    val pages = mutableMapOf<String, @Composable (Modifier) -> Unit>()
    val fields = mutableListOf<String>()

    private inner class Stored<T : Any>(private val key: String, default: T) : PluginValue<T> {
        @Suppress("UNCHECKED_CAST")
        private val state = mutableStateOf((stored[key] as T?) ?: default)
        override var value: T
            get() = state.value
            set(v) { state.value = v; stored[key] = v }
    }

    override val settings = object : PluginSettings {
        override fun text(key: String, default: String): PluginValue<String> = Stored(key, default)
        override fun integer(key: String, default: Int): PluginValue<Int> = Stored(key, default)
        override fun flag(key: String, default: Boolean): PluginValue<Boolean> = Stored(key, default)
        override fun field(key: String, title: Int, value: PluginValue<String>, summary: Int) { fields += key }
        override fun toggle(key: String, title: Int, value: PluginValue<Boolean>, summary: Int) { fields += key }
        override fun content(content: @Composable () -> Unit) {}
    }

    override val navigation = object : PluginNavigation {
        override fun page(route: String, badge: () -> Boolean, count: () -> Int, padded: Boolean, content: @Composable (Modifier) -> Unit) {
            pages[route] = content
        }
        override fun detail(prefix: String, parent: String, back: (String) -> String, padded: Boolean, content: @Composable (String, Modifier) -> Unit) {}
        override fun intercept(route: String, handler: (String) -> Boolean) {}
        override fun open(route: String) {}
    }

    override val downloads = object : PluginDownloads {
        override fun provider(prefix: String, provider: DownloadProvider) {}
    }

    override val events = object : PluginEvents {
        override val foreground: StateFlow<Boolean> = MutableStateFlow(true)
        override val session: StateFlow<Boolean> = MutableStateFlow(false)
        override val launches: SharedFlow<String> = MutableSharedFlow()
    }

    override val work = object : PluginWork {
        override fun begin(label: Int): WorkTicket? = null
    }

    override fun dataDir(): File = File(context.filesDir, "plugins/$id")
    override fun onStop(cleanup: () -> Unit) {}
    override fun onCrash(cleanup: () -> Unit) {}
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExamplePluginTest {
    @Test fun registersItsDeclaredPageAndTheNameSetting() {
        val host = RecordingHost(EXAMPLE_ID)
        ExampleDescriptor.create().register(host)
        assertEquals(setOf(HELLO_ROUTE), host.pages.keys)
        assertEquals(listOf("name"), host.fields)
        assertTrue(ExampleDescriptor.owns(HELLO_ROUTE))
        assertFalse(ExampleDescriptor.enabledByDefault)
    }

    @Test fun theNameAndCountComeBackForTheNextInstance() {
        val stored = mutableMapOf<String, Any>()
        val first = RecordingHost(EXAMPLE_ID, stored)
        ExamplePlugin().register(first)
        first.settings.integer("count", 0).value = 3
        first.settings.text("name", "DroidDeck").value = "Deck"
        val next = RecordingHost(EXAMPLE_ID, stored)
        ExamplePlugin().register(next)
        assertEquals(3, next.settings.integer("count", 0).value)
        assertEquals("Deck", next.settings.text("name", "DroidDeck").value)
    }
}
