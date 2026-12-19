package com.droiddeck.addons.runtime

import androidx.compose.runtime.mutableIntStateOf

/** The recent log of one add-on, kept across its instances so the manager can show why it failed. */
class AddonLog(private val capacity: Int = 500) {
    enum class Level { DEBUG, INFO, WARN, ERROR }

    class Entry(val time: Long, val level: Level, val message: String)

    private val entries = ArrayDeque<Entry>()
    private val changes = mutableIntStateOf(0)

    /** Changes with every entry; reading it in composition observes the log. */
    val version: Int get() = changes.intValue

    fun add(level: Level, message: String) {
        synchronized(entries) {
            entries.addLast(Entry(System.currentTimeMillis(), level, message.take(MAX_MESSAGE)))
            while (entries.size > capacity) entries.removeFirst()
        }
        changes.intValue++
    }

    fun entries(): List<Entry> = synchronized(entries) { entries.toList() }

    fun clear() {
        synchronized(entries) { entries.clear() }
        changes.intValue++
    }

    companion object {
        const val MAX_MESSAGE = 2000
    }
}
