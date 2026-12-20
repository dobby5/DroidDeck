// Where a port's game files go, and how the page tells that they are there. Paths are absolute, below `root`, shared
// storage's top folder.

/**
 * PUBLIC: anywhere else on shared storage; written with all-files access, kept if the port is uninstalled.
 * APP_MEDIA: Android/media/<package>; also written with all-files access, and Android hands files there to the package.
 * APP_PRIVATE: Android/data or Android/obb/<package>; from Android 11 only the package itself may write there.
 */
enum class Kind { PUBLIC, APP_MEDIA, APP_PRIVATE }

/** A file in a ZIP archive. */
class Entry(val name: String, val size: Double)

object GameData {
    const val STAGING = "Download/DroidDeckPorts"

    private val TRAILING = Regex("/+$")
    private val EDGES = Regex("^/+|/+$")

    fun join(vararg parts: String): String =
        parts.filter { it != "" }.mapIndexed { i, p -> if (i == 0) p.replace(TRAILING, "") else p.replace(EDGES, "") }.joinToString("/")

    fun parent(path: String): String {
        val i = path.replace(TRAILING, "").lastIndexOf("/")
        return if (i > 0) path.substring(0, i) else path
    }

    fun baseName(path: String): String {
        val p = path.replace(TRAILING, "")
        return p.substring(p.lastIndexOf("/") + 1)
    }

    /** Whether [path] is [folder] or lies inside it. */
    fun within(path: String, folder: String): Boolean {
        val f = folder.replace(TRAILING, "")
        return path == f || path.startsWith("$f/")
    }

    private val UNSAFE = Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]")
    private val SPACES = Regex("\\s+")

    fun safeName(name: String): String {
        val s = name.replace(UNSAFE, " ").replace(SPACES, " ").trim()
        return if (s != "" && s.any { it != '.' }) s else "Game"
    }

    /** Download/DroidDeckPorts/<game>: a folder of the add-on's own that a port's file picker can open. */
    fun staging(port: Port, root: String): String = join(root, STAGING, safeName(port.game.trim().ifEmpty { port.name }))

    /** The folder the catalog names for [need], else the staging folder. */
    fun defaultTarget(port: Port, need: DataNeed?, root: String): String {
        val p = if (need?.path != null) Catalog.safePath(need.path) else null
        return if (p != null) join(root, p) else staging(port, root)
    }

    private fun relative(path: String): String = path.replace(EDGES, "").lowercase()

    fun isPrivateAppFolder(path: String?): Boolean {
        if (path == null) return false
        val p = relative(path)
        return p.startsWith("android/data/") || p.startsWith("android/obb/") || p == "android/data" || p == "android/obb"
    }

    fun kindOf(path: String?): Kind {
        if (path == null) return Kind.PUBLIC
        val p = relative(path)
        if (isPrivateAppFolder(p)) return Kind.APP_PRIVATE
        return if (p.startsWith("android/media/")) Kind.APP_MEDIA else Kind.PUBLIC
    }

    fun packageOfFolder(path: String?): String? {
        if (path == null) return null
        val parts = path.replace(EDGES, "").split("/")
        return if (parts.size >= 3 && parts[0].lowercase() == "android" && kindOf(path) != Kind.PUBLIC) parts[2] else null
    }

    /** Whether DroidDeck may make and fill [rel], a folder below the storage root, as far as Android's rules go. */
    fun mayWrite(rel: String?, sdk: Int, ownerInstalled: Boolean): Boolean = !(kindOf(rel) == Kind.APP_PRIVATE && (sdk >= 30 || !ownerInstalled))

    /** The need's folder with the package of the build it names swapped for [pkg]: another build reads its own folder. */
    fun forBuild(need: DataNeed, packages: List<String>, pkg: String?): DataNeed {
        if (pkg == null || need.path == null) return need
        val parts = need.path.split("/")
        val other = packages.find { it != pkg && it in parts } ?: return need
        return need.copy(path = parts.joinToString("/") { if (it == other) pkg else it })
    }

    // OpenSA2 imports a ZIP of the whole Sonic Adventure 2 folder through its own picker, whatever the catalog says.
    fun openSa2UsesZip(apk: Apk?): Boolean = apk != null && apk.pkg == "com.sa2recomp.app" && apk.repo.lowercase() == "kittycache9/opensa2"

    /** A ZIP OpenSA2 takes: the game's executable at its root and something under resource/. */
    fun openSa2Zip(entries: List<Entry>): Boolean =
        entries.any { it.name == "sonic2app.exe" && it.size > 0 } && entries.any { it.size > 0 && it.name.startsWith("resource/") }

    /** Whether a ZIP DroidDeck made holds what [need] asks for; its entries are matched by their last path parts. */
    fun zipHoldsGame(entries: List<Entry>, need: DataNeed?): Boolean {
        val files = entries.map { "/" + it.name.lowercase() }
        fun norm(name: String) = "/" + name.replace('\\', '/').replace(EDGES, "").lowercase()
        fun hasFile(name: String) = files.any { it.endsWith(norm(name)) }
        fun has(name: String) = files.any { it.endsWith(norm(name)) || it.indexOf(norm(name) + "/") >= 0 }
        if (need != null && need.fileName != null) return hasFile(need.fileName)
        if (need != null && need.names.isNotEmpty()) return need.names.all { has(it) }
        return files.isNotEmpty()
    }

    // Copies that started and have not finished, so a folder half written never reads as set up. A finished copy inside or
    // around an unfinished one is marked ready on its own, without declaring the rest ready.
    private const val FILE_READY = "file-ready:"
    private const val FOLDER_READY = "folder-ready:"

    private fun readyPath(mark: String): String? = when {
        mark.startsWith(FILE_READY) -> mark.substring(FILE_READY.length)
        mark.startsWith(FOLDER_READY) -> mark.substring(FOLDER_READY.length)
        else -> null
    }

    private fun ancestors(path: String): List<String> {
        val out = ArrayList<String>()
        var p = path.replace(TRAILING, "")
        while (p != "") {
            out += p
            val i = p.lastIndexOf("/")
            if (i <= 0) break
            p = p.substring(0, i)
        }
        return out
    }

    fun isPartial(marks: List<String>, path: String): Boolean {
        val set = marks.toHashSet()
        for ((i, a) in ancestors(path).withIndex()) {
            if (a in set) return true
            if ("$FOLDER_READY$a" in set || (i == 0 && "$FILE_READY$a" in set)) return false
        }
        return false
    }

    /** For a ZIP of a whole folder: nothing below it may be unfinished, even when the folder itself is ready. */
    fun isTreePartial(marks: List<String>, path: String): Boolean = isPartial(marks, path) || marks.any { readyPath(it) == null && within(it, path) }

    fun begin(marks: List<String>, path: String): List<String> {
        val kept = marks.filter { m ->
            val ready = readyPath(m)
            ready == null || !(within(ready, path) || within(path, ready))
        }
        return if (path in kept) kept else kept + path
    }

    fun finish(marks: List<String>, path: String, folder: Boolean): List<String> {
        val cleared = marks.filter { it != path && it != "$FILE_READY$path" && it != "$FOLDER_READY$path" }
        return if (isPartial(cleared, path)) cleared + ((if (folder) FOLDER_READY else FILE_READY) + path) else cleared
    }

    /** Drops marks of what is gone, unless [keep] says otherwise, and ready marks that no longer sit under an unfinished one. */
    fun prune(marks: List<String>, keep: (String) -> Boolean): List<String> {
        val pending = marks.filter { readyPath(it) == null && keep(it) }
        return pending + marks.filter { m ->
            val ready = readyPath(m)
            ready != null && keep(ready) && isPartial(pending, ready)
        }
    }
}
