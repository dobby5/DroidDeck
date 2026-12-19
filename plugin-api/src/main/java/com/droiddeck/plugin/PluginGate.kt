package com.droiddeck.plugin

import android.content.Context

enum class PluginPhase { OFF, STARTING, ACTIVE, STOPPING, ERROR }

/** [waiting] holds the labels of [PluginWork] tickets a turn-off waits for. */
data class PluginStatus(
    val phase: PluginPhase,
    val error: String? = null,
    val waiting: List<Int> = emptyList(),
)

/**
 * The saved on/off choice of each plugin, readable before any UI or registry exists. Services, receivers and
 * providers check it on a cold start, so a disabled plugin's Android components start no work.
 */
object PluginGate {
    const val PREFS = "plugins"

    private fun key(id: String) = "enabled.$id"

    fun enabled(context: Context, id: String, default: Boolean): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(key(id), default)

    fun saved(context: Context, id: String): Boolean? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return if (prefs.contains(key(id))) prefs.getBoolean(key(id), false) else null
    }

    /** Drops the saved choice of a plugin that was removed, so installing it again starts from its default. */
    fun forget(context: Context, id: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(key(id)).commit()
    }

    fun save(context: Context, id: String, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(key(id), enabled).commit()
    }
}
