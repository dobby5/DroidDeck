package com.droiddeck.launcher.addons

import com.droiddeck.addons.runtime.AddonContext
import com.droiddeck.addons.script.ScriptError
import org.json.JSONArray
import java.io.File
import java.util.Collections
import java.util.WeakHashMap

/**
 * The folders an add-on may use outside its own files: game folders `app.library` reported while it runs, and folders
 * the user confirmed, kept in `folders.json` beside (not inside) the add-on's files. Every path an add-on passes is
 * resolved, links included, and must lie in one of them.
 */
internal class FolderGrants(private val file: File) {
    private val session = LinkedHashSet<String>()
    private val kept = LinkedHashSet<String>().apply {
        runCatching { JSONArray(file.readText()).let { a -> (0 until a.length()).forEach { add(a.getString(it)) } } }
    }

    @Synchronized fun roots(): List<String> = (kept + session).toList()

    /** The folders the user confirmed, which outlast a restart of the add-on. */
    @Synchronized fun kept(): List<String> = kept.toList()

    @Synchronized fun allow(dir: File, keep: Boolean) {
        val path = canonical(dir)
        if (keep) { if (kept.add(path)) save() } else if (path !in kept) session += path
    }

    @Synchronized fun release(raw: String): Boolean {
        val path = canonical(File(raw))
        val removed = session.remove(path) or kept.remove(path)
        if (removed) save()
        return removed
    }

    /** [raw] as a canonical file inside a granted folder, or a [ScriptError] naming [call]. */
    @Synchronized fun resolve(raw: String, call: String): File {
        if (!File(raw).isAbsolute) throw ScriptError("$call: '$raw' is not an absolute path")
        val path = canonical(File(raw))
        if (roots().none { path == it || path.startsWith(it + File.separator) }) throw ScriptError("$call: the add-on may not use $raw; ask with app.folders.pick")
        return File(path)
    }

    private fun save() {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(JSONArray(kept.toList()).toString())
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }

    companion object {
        private val all = Collections.synchronizedMap(WeakHashMap<AddonContext, FolderGrants>())

        /** The grants of this run of the add-on: a restart forgets what `app.library` reported, not what the user confirmed. */
        const val FILE = "folders.json"

        fun of(addon: AddonContext): FolderGrants = synchronized(all) { all.getOrPut(addon) { FolderGrants(File(addon.dataDir, FILE)) } }

        fun canonical(f: File): String = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath).let { if (it.length > 1) it.trimEnd(File.separatorChar) else it }
    }
}
