package com.droiddeck.plugin

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/** What the host gives one plugin instance. Every registration belongs to that instance and ends with it. */
interface PluginHost {
    val id: String

    /** The application context. */
    val context: Context

    /** Main-thread scope of this instance, cancelled once [DroidDeckPlugin.stop] has returned. */
    val scope: CoroutineScope

    /** False from the moment the plugin starts turning off; late callbacks should check it before they report. */
    val active: Boolean

    val settings: PluginSettings
    val navigation: PluginNavigation
    val downloads: PluginDownloads
    val events: PluginEvents
    val work: PluginWork

    /** A private directory for this plugin, `files/plugins/<id>`, created on first use. */
    fun dataDir(): File

    /** Runs after [DroidDeckPlugin.stop], newest first; the place to unregister callbacks. */
    fun onStop(cleanup: () -> Unit)

    /**
     * Runs if the app is about to die of an uncaught exception, before Android's handler, while this instance lives;
     * for ending child processes that would otherwise outlive the app.
     */
    fun onCrash(cleanup: () -> Unit)
}

/** A stored value scoped to the plugin. Reading [value] in a composable observes it. */
interface PluginValue<T> {
    var value: T
}

interface PluginSettings {
    fun text(key: String, default: String): PluginValue<String>
    fun integer(key: String, default: Int): PluginValue<Int>
    fun flag(key: String, default: Boolean): PluginValue<Boolean>

    /** A text setting drawn by the host in the plugin's settings. */
    fun field(key: String, @StringRes title: Int, value: PluginValue<String>, @StringRes summary: Int = 0)

    /** A switch drawn by the host in the plugin's settings. */
    fun toggle(key: String, @StringRes title: Int, value: PluginValue<Boolean>, @StringRes summary: Int = 0)

    /** Settings the plugin draws itself, below the host-drawn rows. */
    fun content(content: @Composable () -> Unit)
}

interface PluginNavigation {
    /**
     * Draws a tab the descriptor declares. [content] gets the page's padded, full-size modifier for its root.
     * [badge] marks the tab as needing attention and [count] shows a number on it.
     */
    fun page(
        route: String,
        badge: () -> Boolean = { false },
        count: () -> Int = { 0 },
        padded: Boolean = true,
        content: @Composable (Modifier) -> Unit,
    )

    /**
     * Draws every route under [prefix] (for example `rom:`) while the rail highlights [parent]. Back from a route
     * opens what [back] returns for it. With [padded] false, [content] gets the page's unpadded modifier.
     */
    fun detail(
        prefix: String,
        parent: String,
        back: (route: String) -> String = { parent },
        padded: Boolean = true,
        content: @Composable (route: String, modifier: Modifier) -> Unit,
    )

    /** Acts on a request for an owned route before the host opens it; return true when handled. */
    fun intercept(route: String, handler: (String) -> Boolean)

    /** Opens a route in the launcher, when DroidDeck is in front. */
    fun open(route: String)
}

/** Rows of the shared download queue whose origin is one the descriptor's `downloads` lists. */
interface DownloadProvider {
    @get:StringRes val label: Int get() = 0

    /** The name rows show; [label] unless overridden. */
    val title: PluginText get() = PluginText.Resource(label)

    /** The route a row opens. */
    fun route(origin: String): String

    /** Restores a job the queue saved before a restart, as the JSON it saved. Returns false to drop it. */
    fun resume(job: String): Boolean = false
}

interface PluginDownloads {
    /** [origin] must be one of the descriptor's `downloads`. */
    fun provider(origin: String, provider: DownloadProvider)
}

interface PluginEvents {
    /** Whether a DroidDeck activity is started. */
    val foreground: StateFlow<Boolean>

    /** Whether a Steam, desktop or game session is running. */
    val session: StateFlow<Boolean>
}

/** Work that has to finish before the plugin may turn off, such as an install or a copy that cannot stop halfway. */
interface PluginWork {
    /** Null once the plugin is turning off: the caller must not start the job. */
    fun begin(@StringRes label: Int): WorkTicket?
}

interface WorkTicket {
    /** Ends the work; later calls do nothing. */
    fun end()
}
