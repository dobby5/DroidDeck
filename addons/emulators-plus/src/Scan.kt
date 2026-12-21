// Finds the games in the ROM folders and the platform of each, from one listing of each folder.
import com.droiddeck.addon.WalkEntry
import com.droiddeck.addon.app
import com.droiddeck.addon.await

/** A game file, or a PS3 game folder, found in a ROM folder. */
class Found(
    /** Its path below the ROM folder, with `/`. */
    val rel: String,
    val platform: Platform,
    val size: Double,
    val modified: Double,
    val directory: Boolean = false,
)

/** An entry of a listing, as [Scan.found] takes it. */
class Listed(val rel: String, val folder: Boolean, val size: Double, val modified: Double, val sealed: Boolean = false)

object Scan {
    val SKIPPED = listOf("bios", "firmware", "saves", "states", "screenshots", "cheats", "patches", "textures", "shaders")
    const val PS3_GAME = "PS3_GAME"
    private val SHEETS = setOf("cue", "gdi", "m3u", "ccd")
    private const val MAX_DEPTH = 6
    private const val MAX_SHEET = 64 * 1024

    /**
     * The games among [entries] of one ROM folder. [parts] gives the files a sheet (CUE, GDI, M3U) names, by lower-case
     * file name, so they are not listed again; a BIN beside a CUE of its name and an IMG or SUB beside a CCD are parts too.
     */
    fun found(entries: List<Listed>, parts: (Listed) -> List<String>): List<Found> {
        val out = ArrayList<Found>()
        val byDir = LinkedHashMap<String, MutableList<Listed>>()
        for (e in entries) {
            if (e.folder) {
                if (e.sealed) Platforms.byId("ps3")?.let { out += Found(e.rel, it, 0.0, e.modified, directory = true) }
                continue
            }
            byDir.getOrPut(parentOf(e.rel)) { ArrayList() } += e
        }
        for ((dir, files) in byDir) {
            val segments = dir.split('/').filter { it.isNotEmpty() }
            val names = files.map { fileName(it.rel).lowercase() }.toSet()
            val skip = files.filter { extension(it.rel) in SHEETS }.flatMap(parts).toSet()
            for (f in files) {
                val name = fileName(f.rel)
                if (name.startsWith(".")) continue
                val lower = name.lowercase()
                if (lower in skip) continue
                val ext = extension(name)
                val stem = withoutExtension(name).lowercase()
                if (ext == "bin" && "$stem.cue" in names) continue
                if ((ext == "img" || ext == "sub") && "$stem.ccd" in names) continue
                val platform = Platforms.detect(name, segments) ?: continue
                out += Found(f.rel, platform, f.size, f.modified)
            }
        }
        return out
    }

    private val CUE_QUOTED = Regex("^FILE\\s+\"([^\"]+)\"", RegexOption.IGNORE_CASE)
    private val CUE_BARE = Regex("^FILE\\s+(\\S+)", RegexOption.IGNORE_CASE)
    private val QUOTED = Regex("\"([^\"]+)\"")
    private val SPACE = Regex("\\s+")

    /** The lower-case names of the files a CUE, GDI or M3U sheet [text] names. */
    fun sheetParts(ext: String, text: String): List<String> = text.lines().mapNotNull { line ->
        val t = line.trim()
        when (ext) {
            "cue" -> CUE_QUOTED.find(t)?.groupValues?.get(1) ?: CUE_BARE.find(t)?.groupValues?.get(1)
            "gdi" -> QUOTED.find(t)?.groupValues?.get(1) ?: t.split(SPACE).getOrNull(4)
            "ccd" -> null
            else -> t.takeIf { it.isNotEmpty() && !it.startsWith("#") }
        }
    }.map { fileName(it.replace('\\', '/')).lowercase() }

    private val TAG = Regex("\\s*[(\\[][^)\\]]*[)\\]]")

    fun displayTitle(name: String): String = name.replace(TAG, "").replace('_', ' ').trim().ifEmpty { name }

    /** Lists [folder] and finds its games, reading each sheet's first 64 KiB. */
    suspend fun scan(folder: String): List<Found> {
        val walk = app.folders.walk(folder, depth = MAX_DEPTH, skip = SKIPPED, skipInside = listOf(PS3_GAME)).await()
        if (walk.truncated) app.log.warn("$folder: more than ${walk.entries.size} entries, the rest is left out")
        val entries = walk.entries.map { e: WalkEntry -> Listed(e.path, e.kind == "folder", e.size, e.modified, e.sealed == true) }
        val sheets = HashMap<String, List<String>>()
        for (e in entries) {
            val ext = extension(e.rel)
            if (e.folder || ext !in SHEETS || ext == "ccd" || e.size > MAX_SHEET) continue
            sheets[e.rel] = try {
                sheetParts(ext, app.folders.bytes(joinPath(folder, e.rel), 0.0, e.size.toInt()).await())
            } catch (x: Throwable) {
                emptyList()
            }
        }
        return found(entries) { sheets[it.rel].orEmpty() }
    }
}
