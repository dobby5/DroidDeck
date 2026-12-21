package com.droiddeck.launcher.addons

import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.droiddeck.addons.format.Json
import com.droiddeck.addons.install.Installation
import com.droiddeck.addons.storage.KeyValueStore
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.runtime.DesktopCatalog
import java.io.File

/**
 * What the compiled plugins saved, moved once into the data of the add-ons that replaced them, so nothing they knew is
 * lost: the Recomps plugin's installs, imported game data and unfinished copies, the Syncthing plugin's identity,
 * database and choices, and what the launcher's own emulator extensions kept before Emulators+ took them over (the added
 * ROM folders, the emulator choices, update state, covers and AppImages). The old files are removed after.
 */
internal object PluginData {
    private const val TAG = "PluginData"
    private const val RECOMPS = "recomps"
    private const val SYNCTHING = "syncthing"
    private const val EMULATORS = "emulators-plus"
    /** The AppImages the launcher installed for emulators it no longer ships itself. */
    private val EMU_APPIMAGES = setOf("eden", "flycast", "azahar")
    private val EMU_RELEASES = Regex("^(latest|installed)\\..+")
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
        if (installation.get(EMULATORS) != null) {
            runCatching {
                val prefs = listOf("session", "emulator_choices", "emulator_updates").map { context.getSharedPreferences(it, Context.MODE_PRIVATE) }
                val own = Library.emulatorInfo(context).map { it.id }.toSet()
                emulators(context.filesDir, prefs[0], prefs[1], prefs[2], installation.dataDir(EMULATORS), own) { DesktopCatalog.installed(context, it) }
            }.onFailure { Log.w(TAG, "emulator data was not moved", it) }
        }
    }

    /**
     * Moves the emulator data into Emulators+: the ROM folders after the first (the launcher's own), granted and listed;
     * the choices and update state under the same keys, `container` becoming `linux`; the covers of every folder that
     * is not one of [ownEmulators]' (the launcher's own cache); and the AppImages it installed. Returns the storage keys
     * it wrote; keys the add-on already has are left alone.
     */
    internal fun emulators(
        filesDir: File, session: SharedPreferences, choices: SharedPreferences, updates: SharedPreferences, dataDir: File,
        ownEmulators: Set<String>, installed: (String) -> String?,
    ): Set<String> {
        val found = linkedMapOf<String, Any?>()
        session.getString("romFolders", null)?.let { text ->
            val added = (Json.parse(text) as? List<*>).orEmpty().filterIsInstance<String>().filter { it.isNotBlank() }.drop(1)
            val grants = FolderGrants(File(dataDir, FolderGrants.FILE))
            added.forEach { grants.allow(File(it), keep = true) }
            if (added.isNotEmpty()) found["folders"] = added
            session.edit().remove("romFolders").commit()
        }
        for ((key, value) in choices.all) {
            if (value !is String || !(key.startsWith("platform.") || key.startsWith("launch."))) continue
            found[key] = if (key.startsWith("launch.") && value == "container") "linux" else value
        }
        for ((key, value) in updates.all) {
            val name = when {
                key.startsWith("container.pinned.") -> "linux.pinned." + key.removePrefix("container.pinned.")
                key.startsWith("container.latest.") -> "linux.latest." + key.removePrefix("container.latest.")
                else -> key
            }
            found[name] = when {
                name.startsWith("linux.latest.") || EMU_RELEASES.matches(name) -> (value as? String)?.let { runCatching { Json.parseObject(it) }.getOrNull() } ?: continue
                else -> value
            }
        }
        val store = KeyValueStore(File(dataDir, "kv.json"))
        val wrote = found.filterKeys { store.get(it) == null }
        wrote.forEach { (k, v) -> store.set(k, v) }
        choices.edit().clear().commit()
        updates.edit().clear().commit()
        covers(File(filesDir, "covers"), File(dataDir, "files/covers"), ownEmulators)
        val record = File(dataDir, DesktopCapability.FILE)
        val appImages = EMU_APPIMAGES.filter { installed(it) != null }.toSet()
        if (appImages.isNotEmpty()) DesktopCapability.save(record, DesktopCapability.owned(record) + appImages)
        return wrote.keys
    }

    /** Covers by platform; a game an app ships itself was kept as `droidplay-<title ID>`, the add-on's `port-<title ID>`. */
    private fun covers(from: File, to: File, own: Set<String>) {
        for (dir in from.listFiles().orEmpty()) {
            when {
                dir.isFile && dir.name.startsWith("index-") -> File(to, dir.name).takeIf { !it.exists() }?.let { dir.copyTo(it) }
                dir.isDirectory && dir.name !in own -> {
                    for (f in dir.listFiles().orEmpty()) {
                        if (!f.isFile || !f.name.endsWith(".img")) continue
                        move(f, File(to, "${dir.name}/${f.name.replaceFirst(Regex("^droidplay-"), "port-")}"))
                    }
                    dir.deleteRecursively()
                }
            }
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
