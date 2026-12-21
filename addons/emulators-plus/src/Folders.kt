// The ROM folders: DroidDeck's own first, then the ones the player added, each shared with other apps so Android
// emulators can open its games and mounted at /mnt/roms/<name> in every session.
import com.droiddeck.addon.app

class RomFolder(
    val path: String,
    /** Where the folder appears in DroidDeck's Linux session, or null when no session reaches it. */
    val guest: String?,
    val reachable: Boolean,
    /** DroidDeck's own ROM folder, which its settings choose. */
    val core: Boolean,
) {
    val name: String get() = fileName(path).ifEmpty { path }
}

object Folders {
    const val MOUNTS = "/mnt/roms"
    const val MAX = 8
    private const val KEY = "folders"
    private val NOT_NAME = Regex("[^A-Za-z0-9._-]+")

    fun added(): List<String> = app.storage.get<Array<String>>(KEY)?.toList().orEmpty()

    private fun save(paths: List<String>) = app.storage.set(KEY, paths.distinct())

    /** Mount points for [paths] in order, each /mnt/roms/<its name>, kept unique without regard to case. */
    fun guests(paths: List<String>): List<String> {
        val used = HashSet<String>()
        return paths.map { path ->
            val base = fileName(path).replace(NOT_NAME, "_").trim('_', '.').ifEmpty { "roms" }.take(48)
            var name = base
            var n = 2
            while (!used.add(name.lowercase())) name = "$base-${n++}"
            "$MOUNTS/$name"
        }
    }

    /** DroidDeck's ROM folder, granted to the add-on, or null when none is set. */
    fun core(): String? = try { app.emulators.romsFolder() } catch (e: Throwable) { null }

    fun list(): List<RomFolder> {
        val core = core()
        val out = ArrayList<RomFolder>()
        if (core != null) out += RomFolder(core, guestOf(core), reachable(core), core = true)
        val mounts = app.session.mounts().associate { it.path to it.guest }
        for (path in added()) {
            if (core != null && inside(core, path)) continue
            out += RomFolder(path, mounts[path], reachable(path), core = false)
        }
        return out
    }

    private fun guestOf(path: String): String? = try { app.session.guestPath(path) } catch (e: Throwable) { null }

    private fun reachable(path: String): Boolean = try { app.folders.stat(path)?.kind == "folder" } catch (e: Throwable) { false }

    /**
     * Brings the shares and mounts in line with the folders: each folder is shared under its name, and each added one
     * is mounted where [guests] puts it. Mounts and shares of folders no longer listed go.
     */
    fun sync() {
        val core = core()
        val added = added().filter { core == null || !inside(core, it) }
        val wanted = added.zip(guests(added)).toMap()
        for (m in app.session.mounts()) if (wanted[m.path] != m.guest) app.session.unmount(m.guest)
        val mounted = app.session.mounts().map { it.path }.toSet()
        for ((path, guest) in wanted) if (path !in mounted) {
            try { app.session.mount(path, guest) } catch (e: Throwable) { app.log.warn("mount $path: ${message(e)}") }
        }
        val shared = app.folders.shared().map { it.path }.toSet()
        val all = listOfNotNull(core) + added
        for (path in all) if (path !in shared) {
            try { app.folders.share(path, fileName(path)) } catch (e: Throwable) { app.log.warn("share $path: ${message(e)}") }
        }
        for (path in shared) if (path !in all) app.folders.unshare(path)
    }

    /** Adds a folder the player picked; false when it is listed already or the list is full. */
    fun add(path: String): Boolean {
        val current = added()
        val core = core()
        if (current.any { inside(it, path) || inside(path, it) } || (core != null && inside(core, path)) || current.size >= MAX) return false
        save(current + path.trimEnd('/'))
        sync()
        return true
    }

    fun remove(path: String) {
        save(added().filterNot { it == path })
        sync()
        app.folders.release(path)
    }

    fun move(path: String, by: Int) {
        val list = added().toMutableList()
        val at = list.indexOf(path)
        val to = (at + by).coerceIn(0, list.lastIndex)
        if (at < 0 || at == to) return
        list.add(to, list.removeAt(at))
        save(list)
        sync()
    }

    /** The folder [path] lies in. */
    fun owner(folders: List<RomFolder>, path: String): RomFolder? = folders.firstOrNull { inside(it.path, path) }
}
