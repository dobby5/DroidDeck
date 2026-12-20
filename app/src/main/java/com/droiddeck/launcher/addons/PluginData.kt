package com.droiddeck.launcher.addons

import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.droiddeck.addons.format.Json
import com.droiddeck.addons.install.Installation
import com.droiddeck.addons.storage.KeyValueStore
import java.io.File

/**
 * What the compiled plugins saved, moved once into the data of the add-ons that replaced them, so nothing they knew is
 * lost: the Recomps plugin's installs, imported game data and unfinished copies, and the Syncthing plugin's identity,
 * database and choices. The plugins' files are removed after.
 */
internal object PluginData {
    private const val TAG = "PluginData"
    private const val RECOMPS = "recomps"
    private const val SYNCTHING = "syncthing"
    private val PACKAGE = Regex("[A-Za-z][\\w]*(?:\\.[A-Za-z][\\w]*)+")

    /** Syncthing's `--config` folder holds these; everything else in the old home is its database. */
    private val SYNC_CONFIG = setOf("config.xml", "cert.pem", "key.pem", "https-cert.pem", "https-key.pem")
    private val SYNC_DROPPED = setOf("syncthing.log", "syncthing.old.log", "generate.log", "gui.sock")
    private val SYNC_STORAGE = mapOf("enabled" to "enabled", "paused" to "paused", "pause-applied" to "pauseApplied", "gui-password" to "guiPassword")
    private val SYNC_SETTINGS = mapOf("run" to "run", "wifi-only" to "wifiOnly", "pause-in-games" to "pauseInGames")

    fun migrate(context: Context, installation: Installation) {
        if (installation.get(RECOMPS) != null) {
            runCatching { recomps(context.filesDir, context.cacheDir, installation.dataDir(RECOMPS)) }.onFailure { Log.w(TAG, "recomps data was not moved", it) }
        }
        if (installation.get(SYNCTHING) != null) {
            runCatching {
                if (syncthing(context.filesDir, context.getSharedPreferences(SYNCTHING, Context.MODE_PRIVATE), installation.dataDir(SYNCTHING))) {
                    context.deleteSharedPreferences(SYNCTHING)
                    context.getSystemService(NotificationManager::class.java)?.deleteNotificationChannel(SYNCTHING)
                }
            }.onFailure { Log.w(TAG, "syncthing data was not moved", it) }
        }
    }

    /** Returns the keys it wrote; keys the add-on already has are left alone. */
    internal fun recomps(filesDir: File, cacheDir: File, dataDir: File): Set<String> {
        val ports = File(filesDir, "ports")
        val apks = File(filesDir, "ports-apk")
        if (!ports.exists() && !apks.exists()) return emptySet()
        val found = linkedMapOf<String, Any?>()
        read(File(ports, "delivered.json"))?.let { found["delivered"] = Json.parseObject(it).filterValues { v -> v is String } }
        read(File(ports, "partial.json"))?.let { text -> found["partial"] = (Json.parse(text) as? List<*>).orEmpty().filterIsInstance<String>() }
        val records = linkedMapOf<String, Any?>()
        val portPackages = linkedMapOf<String, Any?>()
        for (f in apks.listFiles().orEmpty().filter { it.isFile }) {
            val lines = f.readLines().map { it.trim() }
            when {
                f.name == "incompatible" -> found["incompatible"] = lines.filter(PACKAGE::matches)
                f.name.startsWith("port.") -> lines.firstOrNull()?.takeIf(PACKAGE::matches)?.let { portPackages[f.name.removePrefix("port.")] = it }
                PACKAGE.matches(f.name) -> {
                    val code = lines.getOrNull(2)?.toLongOrNull()
                    val updated = lines.getOrNull(3)?.toLongOrNull()
                    val tag = lines.getOrNull(0).orEmpty()
                    if (tag.isNotEmpty() && code != null && updated != null) {
                        records[f.name] = mapOf("tag" to tag, "repo" to lines.getOrNull(1).orEmpty(), "versionCode" to code, "updatedAt" to updated)
                    }
                }
            }
        }
        if (records.isNotEmpty()) found["records"] = records
        if (portPackages.isNotEmpty()) found["portPackages"] = portPackages
        val store = KeyValueStore(File(dataDir, "kv.json"))
        val wrote = found.filterKeys { store.get(it) == null }
        wrote.forEach { (k, v) -> store.set(k, v) }
        ports.deleteRecursively()
        apks.deleteRecursively()
        File(cacheDir, "ports").deleteRecursively()
        return wrote.keys
    }

    /**
     * Moves the old home's configuration and keys into the add-on's files and its database into the programs' home, and
     * the plugin's preferences into the add-on's storage and settings. Returns whether there was anything to move; what
     * the add-on already has is left alone.
     */
    internal fun syncthing(filesDir: File, prefs: SharedPreferences, dataDir: File): Boolean {
        val home = File(filesDir, SYNCTHING)
        val saved = prefs.all
        if (!home.exists() && saved.isEmpty()) return false
        val config = File(dataDir, "files/$SYNCTHING")
        if (home.isDirectory && !File(config, "config.xml").exists()) {
            val database = File(dataDir, "process/$SYNCTHING")
            for (f in home.listFiles().orEmpty()) {
                if (f.name in SYNC_DROPPED) continue
                move(f, File(if (f.name in SYNC_CONFIG) config else database, f.name))
            }
        }
        val storage = KeyValueStore(File(dataDir, "kv.json"))
        val settings = KeyValueStore(File(dataDir, "settings.json"))
        for ((old, key) in SYNC_STORAGE) saved[old]?.takeIf { storage.get(key) == null }?.let { storage.set(key, it) }
        for ((old, key) in SYNC_SETTINGS) saved[old]?.takeIf { settings.get(key) == null }?.let { settings.set(key, it) }
        home.deleteRecursively()
        prefs.edit().clear().commit()
        return true
    }

    private fun move(from: File, to: File) {
        to.parentFile?.mkdirs()
        if (to.exists() || from.renameTo(to)) return
        from.copyRecursively(to, overwrite = false)
    }

    private fun read(f: File): String? = f.takeIf { it.isFile }?.readText()?.takeIf { it.isNotBlank() }
}
