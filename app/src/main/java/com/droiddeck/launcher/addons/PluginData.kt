package com.droiddeck.launcher.addons

import android.util.Log
import com.droiddeck.addons.format.Json
import com.droiddeck.addons.install.Installation
import com.droiddeck.addons.storage.KeyValueStore
import java.io.File

/**
 * What the compiled Recomps plugin saved, moved once into the storage of the add-on that replaced it, so installs it
 * made, game data it imported and copies it left unfinished are still known. The plugin's files are removed after.
 */
internal object PluginData {
    private const val TAG = "PluginData"
    private const val RECOMPS = "recomps"
    private val PACKAGE = Regex("[A-Za-z][\\w]*(?:\\.[A-Za-z][\\w]*)+")

    fun migrate(filesDir: File, cacheDir: File, installation: Installation) {
        if (installation.get(RECOMPS) == null) return
        runCatching { recomps(filesDir, cacheDir, installation.dataDir(RECOMPS)) }.onFailure { Log.w(TAG, "recomps data was not moved", it) }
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

    private fun read(f: File): String? = f.takeIf { it.isFile }?.readText()?.takeIf { it.isNotBlank() }
}
