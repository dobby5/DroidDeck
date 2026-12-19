package com.droiddeck.launcher.plugins

import android.content.Context
import com.droiddeck.launcher.stores.StoresState
import com.droiddeck.launcher.stores.download.DownloadEntry
import com.droiddeck.launcher.stores.download.DownloadQueue
import com.droiddeck.launcher.stores.download.DownloadState
import com.droiddeck.launcher.stores.download.SavedQueue

/** The shared download queue's side of a plugin turning off and on, for the rows whose origin the plugin declares. */
internal interface PluginQueue {
    /** Pauses every row of [origins] that may stop; a step that may not stop halfway keeps running. */
    fun pause(origins: List<String>)

    /** Whether a row of [origins] is running a step that may not stop halfway. */
    fun busy(origins: List<String>): Boolean

    /** Resumes what [pause] paused and restores the saved jobs held while the plugin was off. */
    fun activated(context: Context, origins: List<String>)
}

internal object AppQueue : PluginQueue {
    private val paused = mutableSetOf<String>()

    private fun owned(e: DownloadEntry, origins: List<String>) = e.origin?.substringBefore(':') in origins

    override fun pause(origins: List<String>) {
        val rows = StoresState.latestDownloads.filter { owned(it, origins) && it.interruptible &&
            (it.state == DownloadState.QUEUED || it.state == DownloadState.RUNNING) }
        synchronized(paused) { rows.mapTo(paused) { it.key } }
        rows.forEach { DownloadQueue.pause(it.key) }
    }

    override fun busy(origins: List<String>): Boolean =
        StoresState.latestDownloads.any { owned(it, origins) && it.state == DownloadState.RUNNING && !it.interruptible }

    override fun activated(context: Context, origins: List<String>) {
        val app = context.applicationContext
        val again = synchronized(paused) {
            val keys = StoresState.latestDownloads.filter { it.key in paused && owned(it, origins) }.map { it.key }
            paused.removeAll(keys.toSet())
            keys
        }
        again.forEach { DownloadQueue.resume(app, it) }
        SavedQueue.resumeHeld(app, origins)
    }
}
