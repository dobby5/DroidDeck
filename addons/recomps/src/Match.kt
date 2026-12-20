// Whether the player has the PC game a port needs: installed (with its folder) or only owned in a store. A Steam app ID
// the catalog mentions is matched by ID alone; everything else by title, with Decomp Buddy's rules.
import com.droiddeck.addon.Game

/** A game the player owns or has installed; [folder] is set when its files are on this device. */
class Copy(val store: String, val id: String?, val title: String, val folder: String?)

enum class How { EXACT, TITLE }

class Found(val copy: Copy, val how: How) {
    val installed: Boolean get() = copy.folder != null
}

object Match {
    fun copies(games: Array<Game>): List<Copy> {
        val seen = HashSet<String>()
        val out = ArrayList<Copy>()
        for (g in games) {
            val folder = g.folder
            if (g.installed && !folder.isNullOrEmpty()) {
                if (!seen.add(folder)) continue
                out += Copy(g.store, g.id, g.title, folder)
            } else if (!g.installed) {
                out += Copy(g.store, g.id, g.title, null)
            }
        }
        return out
    }

    /** Each copy filed under every title a port could ask for it by, so matching is a lookup per port title. */
    class Index(list: List<Copy>) {
        val byTitle = HashMap<String, MutableList<Copy>>()
        val bySteamId = HashMap<String, MutableList<Copy>>()

        init {
            for (c in list) {
                for (k in keys(c.title)) byTitle.getOrPut(k) { ArrayList() }.add(c)
                if (c.store == "steam" && c.id != null) bySteamId.getOrPut(c.id) { ArrayList() }.add(c)
            }
        }
    }

    /** Best first: installed before owned, an ID match before a title match. */
    fun find(port: Port, index: Index): List<Found> {
        val candidates = ArrayList<Copy>()
        for (t in Catalog.titles(port)) {
            val n = norm(t)
            index.byTitle[n]?.let { candidates.addAll(it) }
            index.byTitle[flat(n)]?.let { candidates.addAll(it) }
        }
        for (id in port.steamAppIds) index.bySteamId[id]?.let { candidates.addAll(it) }
        val found = ArrayList<Found>()
        val seenCopies = HashSet<Copy>()
        for (c in candidates) {
            if (!seenCopies.add(c)) continue
            val h = how(port, c) ?: continue
            found += Found(c, h)
        }
        val sorted = found.sortedWith(compareBy<Found> { if (it.installed) 0 else 1 }.thenBy { it.how.ordinal })
        val keysSeen = HashSet<String>()
        return sorted.filter { keysSeen.add("${it.copy.store}:${it.copy.id ?: it.copy.title}:${it.installed}") }
    }

    fun how(port: Port, copy: Copy): How? {
        if (copy.store == "steam" && port.steamAppIds.isNotEmpty()) return if (copy.id != null && copy.id in port.steamAppIds) How.EXACT else null
        // A remake Steam sells under the original's name is another game to a port of the original.
        if (copy.store == "steam" && copy.id != null && copy.id in REMAKES) return null
        val k = keys(copy.title)
        return if (Catalog.titles(port).any { val n = norm(it); n in k || flat(n) in k }) How.TITLE else null
    }

    // Steam apps named like the classic a port was made for: DOOM (2016), Resident Evil 2 (2019) and 3 (2020), Need for Speed
    // Most Wanted (2012), Oblivion Remastered. A port made for one of them names its app ID.
    private val REMAKES = listOf("379720", "883710", "952060", "1262560", "2623190")

    // After Decomp Buddy's rules (src/stores.js): a leading possessive ("Sid Meier's") is dropped and store-edition words may
    // follow the title. A subtitle after a colon or dash counts only when it names an edition ("Game of the Year Edition",
    // "Director's Cut") or is a tagline ("Fallout: A Post Nuclear Role Playing Game"); another subtitle is another game
    // ("Fallout: New Vegas", "Half-Life: Alyx"). "Remastered" is left out: those are often new engines.
    private val EDITION = Regex(" (?:goty|game of the year|gold|complete|deluxe|definitive|anniversary|enhanced|classic|steam|gog)(?: edition)?$")
    private val EDITION_WORDS = setOf(
        "goty", "game", "of", "the", "year", "gold", "complete", "deluxe", "definitive", "anniversary", "enhanced", "classic", "steam", "gog",
        "edition", "director", "directors", "s", "cut", "ultimate", "special", "collector", "collectors", "premium", "platinum", "hd",
        "version", "original",
    )
    private val WORD = Regex("[^a-z0-9]+")
    private val MARKS = Regex("[™®©]")
    private val PARENS = Regex("\\([^)]*\\)")
    private val POSSESSIVE = Regex("^[\\w.]+(?: [\\w.]+)?'s ")
    private val OTHER = Regex("[^a-z0-9:–-]+")
    private val SPACES = Regex("\\s+")
    private val PUNCTUATION = Regex("[:–-]")
    private val SEPARATORS = listOf(":", " -", " –", " :")

    fun norm(title: String): String {
        val lower = title.lowercase().replace(MARKS, "")
        val anded = if ('&' in lower) lower.split("&").joinToString(" and ") else lower
        return anded.replace(PARENS, " ").replace(POSSESSIVE, "").replace(OTHER, " ").replace(SPACES, " ").trim()
    }

    /** The titles a store title answers to: itself, what comes before each subtitle, and itself without an edition. */
    fun keys(store: String): Set<String> {
        val n = norm(store)
        val out = linkedSetOf(n)
        for (sep in SEPARATORS) {
            var i = n.indexOf(sep)
            while (i > 0) {
                if (minor(n.substring(i + sep.length))) out.add(n.substring(0, i))
                i = n.indexOf(sep, i + 1)
            }
        }
        val e = EDITION.find(n)
        if (e != null) out.add(n.substring(0, e.range.first))
        // The same title with or without its punctuation ("The Sims: Legacy Collection", "The Sims™ Legacy Collection").
        for (k in out.toList()) out.add(flat(k))
        return out.filterTo(LinkedHashSet()) { it.length >= 2 }
    }

    // A subtitle that leaves the game the same: an edition's name, or a tagline that starts with "a" or "an".
    private fun minor(rest: String): Boolean {
        val words = rest.split(WORD).filter { it != "" }
        if (words.isEmpty()) return false
        return words[0] == "a" || words[0] == "an" || (words.all { it in EDITION_WORDS } && words.any { it != "the" && it != "of" && it != "s" })
    }

    fun flat(title: String): String = title.replace(PUNCTUATION, " ").replace(SPACES, " ").trim()

    fun sameGame(wanted: String, store: String): Boolean {
        val k = keys(store)
        val n = norm(wanted)
        return n in k || flat(n) in k
    }
}
