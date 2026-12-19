package com.droiddeck.launcher.emulators

import android.content.Context
import com.droiddeck.launcher.session.SessionPrefs
import org.json.JSONArray
import java.io.File

/** The ROM folders every emulator and the library share. The first is /root/ROMs in the Linux session. */
object RomFolders {
    const val FIRST_GUEST = "/root/ROMs"
    const val MORE_GUEST = "/mnt/roms"
    private const val KEY = "romFolders"

    class Folder(val path: String, val guest: String, val reachable: Boolean) {
        val file: File get() = File(path)
        val name: String get() = file.name.ifEmpty { path }
    }

    private fun prefs(context: Context) = context.getSharedPreferences("session", Context.MODE_PRIVATE)

    fun paths(context: Context): List<String> {
        val stored = prefs(context).getString(KEY, null)
        if (stored == null) return listOfNotNull(SessionPrefs.romsDir(context).takeIf { it.isNotEmpty() })
        return runCatching {
            val arr = JSONArray(stored)
            (0 until arr.length()).map { arr.getString(it) }.filter { it.isNotBlank() }
        }.getOrDefault(emptyList()).distinct()
    }

    fun setPaths(context: Context, paths: List<String>) {
        val clean = paths.map { it.trimEnd('/').ifEmpty { "/" } }.filter { it.isNotBlank() }.distinct()
        prefs(context).edit().putString(KEY, JSONArray(clean).toString()).apply()
        SessionPrefs.setRomsDir(context, clean.firstOrNull().orEmpty())
    }

    fun add(context: Context, path: String): Boolean {
        val current = paths(context)
        if (current.any { same(it, path) }) return false
        setPaths(context, current + path)
        return true
    }

    fun remove(context: Context, path: String) = setPaths(context, paths(context).filterNot { it == path })

    fun move(context: Context, path: String, by: Int) {
        val list = paths(context).toMutableList()
        val at = list.indexOf(path)
        val to = (at + by).coerceIn(0, list.lastIndex)
        if (at < 0 || at == to) return
        list.add(to, list.removeAt(at))
        setPaths(context, list)
    }

    fun list(context: Context): List<Folder> = folders(paths(context))

    fun folders(paths: List<String>, reachable: (File) -> Boolean = { it.isDirectory && it.canRead() }): List<Folder> =
        paths.zip(guests(paths)).map { (path, guest) -> Folder(path, guest, reachable(File(path))) }

    /** Guest paths in order: the first folder is /root/ROMs, each other one /mnt/roms/<its name>, kept unique. */
    fun guests(paths: List<String>): List<String> {
        val used = HashSet<String>()
        return paths.mapIndexed { i, path ->
            if (i == 0) return@mapIndexed FIRST_GUEST
            val base = File(path).name.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_', '.').ifEmpty { "roms" }
            var name = base
            var n = 2
            while (!used.add(name.lowercase())) name = "$base-${n++}"
            "$MORE_GUEST/$name"
        }
    }

    fun owner(folders: List<Folder>, file: File): Folder? {
        val path = file.absolutePath
        return folders.firstOrNull { path == it.path || path.startsWith(it.path.trimEnd('/') + "/") }
    }

    fun guestPath(folders: List<Folder>, file: File): String? {
        val folder = owner(folders, file) ?: return null
        val rel = file.absolutePath.removePrefix(folder.path.trimEnd('/')).trimStart('/')
        return if (rel.isEmpty()) folder.guest else "${folder.guest}/$rel"
    }

    fun inside(context: Context, file: File): Boolean {
        val canonical = runCatching { file.canonicalPath }.getOrNull() ?: return false
        return paths(context).any { root ->
            val r = runCatching { File(root).canonicalPath }.getOrNull() ?: return@any false
            canonical == r || canonical.startsWith(r.trimEnd('/') + "/")
        }
    }

    private fun same(a: String, b: String) = a.trimEnd('/') == b.trimEnd('/')
}
