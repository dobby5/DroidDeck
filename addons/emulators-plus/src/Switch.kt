// Switch title IDs and the eShop art for them, without console keys: the ID comes from the file name, from an NSP's
// file table or a NUP's table of contents, or from the game's name, and maps to eShop images through the bundled
// index built from titledb.
import com.droiddeck.addon.Slices
import com.droiddeck.addon.app
import com.droiddeck.addon.await

class Title(val id: String, val name: String, val icon: String?, val banner: String?) {
    val iconUrl: String? get() = Switch.imageUrl(icon)
    val bannerUrl: String? get() = Switch.imageUrl(banner)
}

enum class TitleKind { BASE, UPDATE, DLC }

/** A package in a NUP container. */
class NupPackage(val titleId: String, val kind: TitleKind, val version: Double, val name: String?, val iconAt: Double = 0.0, val iconSize: Int = 0)

/** A Switch update or DLC file, put with the game it belongs to. */
class SwitchAddon(val path: String, val titleId: String, val kind: TitleKind, val version: Double?, val name: String)

class SwitchSplit<T>(val games: List<T>, val addons: Map<T, List<SwitchAddon>>, val orphans: List<SwitchAddon>)

object Switch {
    const val INDEX = "assets/switch-titles.tsv"
    const val ESHOP = "https://img-eshop.cdn.nintendo.net/i/"

    private var index: Map<String, Title>? = null
    private var names: Map<String, String>? = null
    var header: String? = null
        private set

    fun imageUrl(value: String?): String? = when {
        value.isNullOrEmpty() -> null
        value.startsWith("http") -> value
        else -> "$ESHOP$value.jpg"
    }

    private val MARKS = Regex("[\u2122\u00ae\u00a9]")
    private val SPACES = Regex("\\s{2,}")

    suspend fun parse(text: String): Map<String, Title> {
        val out = HashMap<String, Title>(32768)
        val slices = Slices()
        val lines = text.asDynamic().split("\n").unsafeCast<Array<String>>()
        for ((i, raw) in lines.withIndex()) {
            val line = raw.trimEnd('\r')
            if (i == 0 && line.startsWith("#")) header = line
            if (line.isEmpty() || line.startsWith("#")) continue
            val f = line.asDynamic().split("\t").unsafeCast<Array<String>>()
            if (f.size < 2 || f[0].length != 16) continue
            val id = f[0].uppercase()
            val name = f[1].replace(MARKS, "").replace(SPACES, " ").trim().ifEmpty { f[1] }
            out[id] = Title(id, name, f.getOrNull(2)?.ifEmpty { null }, f.getOrNull(3)?.ifEmpty { null })
            if (i % 2000 == 0) slices.next()
        }
        return out
    }

    /** The bundled index, read once. */
    suspend fun index(): Map<String, Title> {
        index?.let { return it }
        val text = app.files.asset(INDEX) ?: return emptyMap<String, Title>().also { index = it }
        return parse(text).also { index = it }
    }

    suspend fun title(titleId: String?): Title? = titleId?.let { index()[baseOf(it)] }

    private val ID_IN_NAME = Regex("[\\[(]([0-9A-Fa-f]{16})[\\])]")
    private val BARE_ID = Regex("(^|[^0-9A-Fa-f])(0[14][0-9A-Fa-f]{14})(?![0-9A-Fa-f])")
    private val VERSION_IN_NAME = Regex("[\\[(]v(\\d+)[\\])]", RegexOption.IGNORE_CASE)

    fun idFromName(name: String): String? =
        ID_IN_NAME.find(name)?.groupValues?.get(1)?.uppercase() ?: BARE_ID.find(name)?.groupValues?.get(2)?.uppercase()

    fun versionFromName(name: String): Double? = VERSION_IN_NAME.find(name)?.groupValues?.get(1)?.toDoubleOrNull()

    private val TICKET = Regex("^([0-9A-Fa-f]{32})\\.(tik|cert)$")
    private val META = Regex("^[0-9A-Fa-f]{32}\\.cnmt\\.xml$")
    private val META_ID = Regex("<Id>0x([0-9A-Fa-f]{16})</Id>")

    /**
     * The title ID from the start of an NSP (or NSZ), [head]: a ticket is named after the rights ID, whose first half
     * is the title ID. Null with [meta] set to the content meta's place when only its plain XML can tell.
     */
    class NspTable(val id: String?, val metaAt: Double = 0.0, val metaSize: Int = 0)

    fun nspTable(head: String): NspTable? {
        if (head.length < 16 || ascii(head, 0, 4) != "PFS0") return null
        val count = le32(head, 4).toInt()
        val tableSize = le32(head, 8).toInt()
        if (count !in 1..4096 || tableSize !in 1..1_048_576) return null
        val entriesAt = 16
        val tableAt = entriesAt + count * 0x18
        if (head.length < tableAt + tableSize) return null
        val table = head.substring(tableAt, tableAt + tableSize)
        table.split('\u0000').firstNotNullOfOrNull { TICKET.find(it)?.groupValues?.get(1)?.take(16)?.uppercase() }?.let { return NspTable(it) }
        fun nameAt(i: Int): String {
            val start = le32(head, entriesAt + i * 0x18 + 16).toInt()
            if (start !in table.indices) return ""
            return zeroEnded(table.substring(start))
        }
        val meta = (0 until count).firstOrNull { META.matches(nameAt(it)) } ?: return NspTable(null)
        val offset = le64(head, entriesAt + meta * 0x18)
        val size = le64(head, entriesAt + meta * 0x18 + 8)
        if (offset < 0 || size < 1 || size > 65536) return NspTable(null)
        return NspTable(null, 16.0 + count * 0x18 + tableSize + offset, size.toInt())
    }

    fun nspHeadSize(first: String): Int? {
        if (first.length < 16 || ascii(first, 0, 4) != "PFS0") return null
        val count = le32(first, 4).toInt()
        val tableSize = le32(first, 8).toInt()
        if (count !in 1..4096 || tableSize !in 1..1_048_576) return null
        return 16 + count * 0x18 + tableSize
    }

    fun idFromMeta(xml: String): String? = META_ID.find(xml)?.groupValues?.get(1)?.uppercase()

    suspend fun idFromNsp(path: String): String? = try {
        val first = app.folders.bytes(path, 0.0, 16).await()
        nspHeadSize(first)?.let { size ->
            val head = app.folders.bytes(path, 0.0, size).await()
            val table = nspTable(head)
            when {
                table == null -> null
                table.id != null -> table.id
                table.metaSize > 0 -> idFromMeta(utf8(app.folders.bytes(path, table.metaAt, table.metaSize).await()))
                else -> null
            }
        }
    } catch (e: Throwable) {
        null
    }

    suspend fun titleId(path: String, size: Double): String? = when (extension(path)) {
        "nup" -> Nup.base(Nup.packages(path, size))?.titleId ?: idFromName(fileName(path))
        "nsp", "nsz" -> idFromName(fileName(path)) ?: idFromNsp(path)
        else -> idFromName(fileName(path))
    }

    /** Switch 2 programs have IDs starting 04, Switch ones 01 (switchbrew, "Switch 2: Title list"). */
    fun isSwitch2(titleId: String?): Boolean = titleId != null && titleId.length == 16 && titleId.startsWith("04")

    /** The platform a Switch game with [titleId] belongs to; the ID decides over the folder it was found in. */
    fun platformOf(titleId: String?, found: String): String = when {
        titleId == null || titleId.length != 16 -> found
        titleId.startsWith("04") -> "switch2"
        titleId.startsWith("01") -> "switch"
        else -> found
    }

    private val TAGS = Regex("[(\\[][^)\\]]*[)\\]]")
    private val SITE = Regex("\\b[a-z0-9-]+\\.(com|net|org)\\b", RegexOption.IGNORE_CASE)
    private val ADDON_MARK = Regex("\\b(upd|update|dlc|patch)\\b", RegexOption.IGNORE_CASE)
    private val COMBINING = Regex("[\u0300-\u036f]+")
    private val NOT_KEY = Regex("[^a-z0-9]")

    fun nameKey(name: String): String {
        val lower = name.lowercase()
        val plain = try { lower.asDynamic().normalize("NFD").unsafeCast<String>() } catch (e: Throwable) { lower }
        return plain.replace(COMBINING, "").replace(NOT_KEY, "")
    }

    /** Base titles by [nameKey]; of several regional releases with one name, the lowest ID that has art. */
    fun byName(index: Map<String, Title>): Map<String, String> {
        val out = HashMap<String, String>(index.size)
        for (t in index.values) {
            if (kind(t.id) != TitleKind.BASE) continue
            val key = nameKey(t.name)
            if (key.isEmpty()) continue
            val had = out[key]?.let(index::get)
            if (had == null || (had.icon == null && t.icon != null) || ((had.icon == null) == (t.icon == null) && t.id < had.id)) out[key] = t.id
        }
        return out
    }

    fun idForName(names: Map<String, String>, fileName: String): String? {
        if (ADDON_MARK.containsMatchIn(fileName)) return null
        val key = nameKey(fileName.replace(TAGS, " ").replace(SITE, " ")).ifEmpty { return null }
        return names[key]
    }

    /** The game a file that names no title ID, such as an XCI, is by its name (without extension), if no update or DLC. */
    suspend fun idForName(fileName: String): String? = idForName(names ?: byName(index()).also { names = it }, fileName)

    fun kind(titleId: String): TitleKind? {
        if (titleId.length != 16) return null
        val low = titleId.takeLast(4).toIntOrNull(16) ?: return null
        return when (low and 0x1FFF) {
            0 -> TitleKind.BASE
            0x800 -> TitleKind.UPDATE
            else -> if ((low and 0x1FFF) > 0x1000) TitleKind.DLC else null
        }
    }

    /** The base game's ID of an update or DLC: the update clears bit 11, a DLC also takes 0x1000 off the program. */
    fun baseOf(titleId: String): String {
        val id = titleId.uppercase()
        if (id.length != 16) return id
        val value = id.toLongOrNull(16) ?: return id
        val base = when (kind(id)) {
            TitleKind.UPDATE -> value and 0xFFFL.inv()
            TitleKind.DLC -> (value and 0xFFFL.inv()) - 0x1000L
            else -> value
        }
        return base.toString(16).uppercase().padStart(16, '0')
    }

    /**
     * Splits Switch files into games and the updates and DLC of each. [idOf] gives a file's title ID; a file without
     * one is a game. Add-ons whose game is not among the files are returned as orphans.
     */
    fun <T> split(items: List<T>, pathOf: (T) -> String, idOf: (T) -> String?, nameOf: (T) -> String): SwitchSplit<T> {
        val games = ArrayList<T>()
        val pending = ArrayList<Pair<String, SwitchAddon>>()
        val byBase = LinkedHashMap<String, T>()
        for (item in items) {
            val id = idOf(item)
            val kind = id?.let(::kind)
            if (id == null || kind == null || kind == TitleKind.BASE) {
                games += item
                if (id != null && !byBase.containsKey(baseOf(id))) byBase[baseOf(id)] = item
                continue
            }
            val path = pathOf(item)
            pending += baseOf(id) to SwitchAddon(path, id, kind, versionFromName(fileName(path)), nameOf(item))
        }
        val addons = LinkedHashMap<T, MutableList<SwitchAddon>>()
        val orphans = ArrayList<SwitchAddon>()
        for ((base, addon) in pending) {
            val game = byBase[base]
            if (game == null) orphans += addon else addons.getOrPut(game) { ArrayList() } += addon
        }
        val sorted = addons.mapValues { (_, list) ->
            list.sortedWith(compareBy<SwitchAddon>({ it.kind != TitleKind.UPDATE }, { -(it.version ?: 0.0) }, { it.titleId }))
        }
        return SwitchSplit(games, sorted, orphans)
    }

    /** The Switch ports bundled in an app such as DroidPlay: one `<prefix><TitleID>.so` per game. */
    fun portIds(libraries: List<String>, prefix: String = "libdmhost_"): List<String> {
        val own = Regex("^${Regex.escape(prefix)}([0-9A-Fa-f]{16})\\.so$")
        val any = Regex("^(?:lib)?dmhost_([0-9A-Fa-f]{16})\\.so$")
        return libraries.mapNotNull { (own.find(it) ?: any.find(it))?.groupValues?.get(1)?.uppercase() }.distinct()
    }
}

/**
 * The packages in a NUP container (github.com/a55uka/nup, SPEC.md): title ID, kind and version from the table of
 * contents, and the name and icon from each package's optional metadata.
 */
object Nup {
    private const val HEADER = 0x80
    private const val TOC_HEADER = 0x30
    private const val RECORD = 0x40
    private const val MAX_PACKAGES = 4096
    private const val MAX_TEXT = 4096
    private const val MAX_ICON = 4 * 1024 * 1024
    private const val MAX_META = 1 shl 20
    private const val TLV_ICON = 0x0003
    private const val TLV_NAME = 0x0005
    private const val TLV_NAMES = 0x0009
    private const val TLV_ICONS = 0x000A

    fun base(packages: List<NupPackage>): NupPackage? = packages.firstOrNull { it.kind == TitleKind.BASE } ?: packages.firstOrNull()

    /** The place of the table of contents, from the file's first [HEADER] bytes, or null when it is no NUP. */
    fun toc(head: String, length: Double): Double? {
        if (head.length < HEADER || ascii(head, 0, 3) != "NUP" || byteAt(head, 3) != 1) return null
        val toc = le64(head, 0x08)
        return toc.takeIf { it >= HEADER && it <= length - TOC_HEADER }
    }

    /** How many records follow the table's header, or null. */
    fun count(tocHead: String, toc: Double, length: Double): Int? {
        if (tocHead.length < TOC_HEADER || ascii(tocHead, 0, 3) != "TOC" || byteAt(tocHead, 3) != 1) return null
        val count = le32(tocHead, 4).toInt()
        return count.takeIf { it in 1..MAX_PACKAGES && toc + TOC_HEADER + count.toDouble() * RECORD <= length }
    }

    class Record(val titleId: String, val kind: TitleKind, val version: Double, val metaAt: Double, val metaSize: Double)

    fun records(bytes: String, count: Int): List<Record> = (0 until count).mapNotNull { i ->
        val at = i * RECORD
        val kind = when (byteAt(bytes, at + 0x18)) {
            0 -> TitleKind.BASE
            1 -> TitleKind.UPDATE
            2 -> TitleKind.DLC
            else -> return@mapNotNull null
        }
        Record(hex64(bytes, at), kind, le32(bytes, at + 0x14), le64(bytes, at + 0x20), le32(bytes, at + 0x28))
    }

    class Meta(val name: String?, val iconAt: Double, val iconSize: Int)

    /** A package's metadata TLVs, read from [b], which starts at [start] in the file. */
    fun meta(b: String, start: Double): Meta {
        var name: String? = null
        var localName: String? = null
        var icon: Pair<Double, Int>? = null
        var localIcon: Pair<Double, Int>? = null
        var at = 0
        while (at <= b.length - 8) {
            val type = le16(b, at)
            val len = le32(b, at + 4)
            val body = at + 8
            if (len > b.length - body) break
            val size = len.toInt()
            when (type) {
                TLV_NAME -> if (size in 1..MAX_TEXT) name = text(b.substring(body, body + size))
                TLV_ICON -> if (size in 9..MAX_ICON) icon = (start + body) to size
                TLV_NAMES -> if (localName == null) record(b, body, size)?.let { (dataAt, dataSize) ->
                    if (dataSize in 1..MAX_TEXT) localName = text(b.substring(dataAt, dataAt + dataSize))
                }
                TLV_ICONS -> if (localIcon == null) record(b, body, size)?.let { (dataAt, dataSize) ->
                    if (dataSize in 9..MAX_ICON) localIcon = (start + dataAt) to dataSize
                }
            }
            at = body + size
        }
        val image = icon ?: localIcon
        return Meta(name ?: localName, image?.first ?: 0.0, image?.second ?: 0)
    }

    /** The data of the first LocalizedRecord (u8 language length, language, u32 data length, data) in a TLV. */
    private fun record(b: String, at: Int, size: Int): Pair<Int, Int>? {
        if (size < 5) return null
        val langLength = byteAt(b, at)
        if (size < 1 + langLength + 4) return null
        val dataSize = le32(b, at + 1 + langLength)
        val dataAt = at + 1 + langLength + 4
        if (dataSize > at + size - dataAt) return null
        return dataAt to dataSize.toInt()
    }

    private fun text(b: String): String? = utf8(b).trimEnd('\u0000').trim().ifEmpty { null }

    suspend fun packages(path: String, length: Double): List<NupPackage> = try {
        val head = app.folders.bytes(path, 0.0, HEADER).await()
        val toc = toc(head, length)
        if (toc == null) emptyList() else {
            val count = count(app.folders.bytes(path, toc, TOC_HEADER).await(), toc, length)
            if (count == null) emptyList() else {
                records(app.folders.bytes(path, toc + TOC_HEADER, count * RECORD).await(), count).map { r ->
                    val meta = if (r.metaAt >= HEADER && r.metaSize > 0 && r.metaSize <= MAX_META && r.metaAt <= length - r.metaSize) {
                        meta(app.folders.bytes(path, r.metaAt, r.metaSize.toInt()).await(), r.metaAt)
                    } else null
                    NupPackage(r.titleId, r.kind, r.version, meta?.name, meta?.iconAt ?: 0.0, meta?.iconSize ?: 0)
                }
            }
        }
    } catch (e: Throwable) {
        emptyList()
    }
}
