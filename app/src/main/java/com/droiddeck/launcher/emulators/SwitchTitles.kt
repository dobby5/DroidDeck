package com.droiddeck.launcher.emulators

import android.content.Context
import android.util.Log
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.zip.GZIPInputStream

/**
 * Switch title IDs and the eShop art for them, without console keys: the ID comes from the file name, from an NSP's
 * file table or a NUP's table of contents, or from the game's name, and maps to eShop images through the bundled index
 * built from titledb.
 */
object SwitchTitles {
    private const val TAG = "SwitchTitles"
    // The repository keeps assets/switch-titles.tsv.gz; the Android Gradle plugin inflates .gz assets and drops the
    // suffix when it merges them, so the APK holds switch-titles.tsv.
    const val ASSET = "switch-titles.tsv"
    const val ESHOP = "https://img-eshop.cdn.nintendo.net/i/"

    class Title(val id: String, val name: String, val icon: String?, val banner: String?) {
        val iconUrl: String? get() = imageUrl(icon)
        val bannerUrl: String? get() = imageUrl(banner)
    }

    enum class Kind { BASE, UPDATE, DLC }

    @Volatile private var index: Map<String, Title>? = null
    @Volatile private var header: String? = null

    fun imageUrl(value: String?): String? = when {
        value.isNullOrEmpty() -> null
        value.startsWith("http") -> value
        else -> "$ESHOP$value.jpg"
    }

    private val MARKS = Regex("[\u2122\u00ae\u00a9]")

    internal fun parse(lines: Sequence<String>): Map<String, Title> {
        val out = HashMap<String, Title>(32_768)
        for (line in lines) {
            if (line.isEmpty() || line.startsWith("#")) continue
            val f = line.split('\t')
            if (f.size < 2 || f[0].length != 16) continue
            val name = f[1].replace(MARKS, "").replace(Regex("\\s{2,}"), " ").trim().ifEmpty { f[1] }
            out[f[0].uppercase()] = Title(f[0].uppercase(), name, f.getOrNull(2)?.takeIf { it.isNotEmpty() }, f.getOrNull(3)?.takeIf { it.isNotEmpty() })
        }
        return out
    }

    fun index(context: Context): Map<String, Title> = index ?: synchronized(this) {
        index ?: runCatching {
            unpacked(runCatching { context.assets.open(ASSET) }.getOrElse { context.assets.open("$ASSET.gz") }).bufferedReader().useLines { lines ->
                var first = true
                parse(lines.onEach { if (first) { first = false; if (it.startsWith("#")) header = it } })
            }
        }.onFailure { Log.w(TAG, "index: $it") }.getOrDefault(emptyMap()).also { index = it }
    }

    /** The index whether it arrives inflated, as from an APK, or still packed. */
    internal fun unpacked(input: InputStream): InputStream {
        val buffered = BufferedInputStream(input)
        buffered.mark(2)
        val gzip = buffered.read() == 0x1f && buffered.read() == 0x8b
        buffered.reset()
        return if (gzip) GZIPInputStream(buffered) else buffered
    }

    fun title(context: Context, titleId: String?): Title? = titleId?.let { index(context)[baseOf(it)] }

    private val ID_IN_NAME = Regex("[\\[(]([0-9A-Fa-f]{16})[\\])]")
    private val BARE_ID = Regex("(?<![0-9A-Fa-f])(0[14][0-9A-Fa-f]{14})(?![0-9A-Fa-f])")
    private val VERSION_IN_NAME = Regex("[\\[(]v(\\d+)[\\])]", RegexOption.IGNORE_CASE)

    fun idFromName(name: String): String? =
        (ID_IN_NAME.find(name) ?: BARE_ID.find(name))?.groupValues?.get(1)?.uppercase()

    fun versionFromName(name: String): Long? = VERSION_IN_NAME.find(name)?.groupValues?.get(1)?.toLongOrNull()

    private val TICKET = Regex("^([0-9A-Fa-f]{32})\\.(tik|cert)$")
    private val META = Regex("^[0-9A-Fa-f]{32}\\.cnmt\\.xml$")
    private val META_ID = Regex("<Id>0x([0-9A-Fa-f]{16})</Id>")

    /**
     * The title ID from an NSP's (or NSZ's) file table: a ticket is named after the rights ID, whose first half is the
     * title ID, and a package without one may carry its content meta as plain XML.
     */
    fun idFromNsp(file: File): String? = runCatching {
        RandomAccessFile(file, "r").use { f ->
            val head = ByteArray(16)
            f.readFully(head)
            if (String(head, 0, 4, Charsets.US_ASCII) != "PFS0") return null
            val count = le32(head, 4)
            val tableSize = le32(head, 8)
            if (count !in 1..4096 || tableSize !in 1..1_048_576) return null
            val entries = ByteArray(count * 0x18)
            f.readFully(entries)
            val table = ByteArray(tableSize)
            f.readFully(table)
            fun nameAt(i: Int): String {
                val start = le32(entries, i * 0x18 + 16)
                if (start !in table.indices) return ""
                var end = start
                while (end < table.size && table[end] != 0.toByte()) end++
                return String(table, start, end - start, Charsets.US_ASCII)
            }
            String(table, Charsets.US_ASCII).split('\u0000')
                .firstNotNullOfOrNull { TICKET.find(it)?.groupValues?.get(1)?.take(16)?.uppercase() }?.let { return it }
            val meta = (0 until count).firstOrNull { META.matches(nameAt(it)) } ?: return null
            val offset = le64(entries, meta * 0x18)
            val size = le64(entries, meta * 0x18 + 8)
            if (offset < 0 || size !in 1..65_536) return null
            f.seek(16L + entries.size + tableSize + offset)
            val xml = ByteArray(size.toInt()).also { f.readFully(it) }
            META_ID.find(String(xml, Charsets.UTF_8))?.groupValues?.get(1)?.uppercase()
        }
    }.getOrNull()

    private fun le32(b: ByteArray, at: Int) = (b[at].toInt() and 0xff) or ((b[at + 1].toInt() and 0xff) shl 8) or
        ((b[at + 2].toInt() and 0xff) shl 16) or ((b[at + 3].toInt() and 0xff) shl 24)

    private fun le64(b: ByteArray, at: Int) = (le32(b, at).toLong() and 0xffffffffL) or (le32(b, at + 4).toLong() shl 32)

    fun titleId(file: File): String? = when (file.extension.lowercase()) {
        "nup" -> NupFile.base(NupFile.packages(file))?.titleId ?: idFromName(file.name)
        "nsp", "nsz" -> idFromName(file.name) ?: idFromNsp(file)
        else -> idFromName(file.name)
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

    @Volatile private var names: Map<String, String>? = null
    private val TAGS = Regex("[(\\[][^)\\]]*[)\\]]")
    private val SITE = Regex("(?i)\\b[a-z0-9-]+\\.(com|net|org)\\b")
    private val ADDON_MARK = Regex("(?i)\\b(upd|update|dlc|patch)\\b")

    internal fun nameKey(name: String): String =
        java.text.Normalizer.normalize(name.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").replace(Regex("[^a-z0-9]"), "")

    /** Base titles by [nameKey]; of several regional releases with one name, the lowest ID that has art. */
    internal fun byName(index: Map<String, Title>): Map<String, String> {
        val out = HashMap<String, String>(index.size)
        for (t in index.values) {
            if (kind(t.id) != Kind.BASE) continue
            val key = nameKey(t.name)
            if (key.isEmpty()) continue
            val had = out[key]?.let(index::get)
            if (had == null || (had.icon == null && t.icon != null) || ((had.icon == null) == (t.icon == null) && t.id < had.id)) out[key] = t.id
        }
        return out
    }

    internal fun idForName(names: Map<String, String>, fileName: String): String? {
        if (ADDON_MARK.containsMatchIn(fileName)) return null
        return names[nameKey(fileName.replace(TAGS, " ").replace(SITE, " ")).ifEmpty { return null }]
    }

    /** The game a file that names no title ID, such as an XCI, is by its name (without extension), if no update or DLC. */
    fun idForName(context: Context, fileName: String): String? =
        idForName(names ?: synchronized(this) { names ?: byName(index(context)).also { names = it } }, fileName)

    fun kind(titleId: String): Kind? {
        val value = titleId.toLongOrNull(16) ?: return null
        return when (val low = value and 0x1FFF) {
            0L -> Kind.BASE
            0x800L -> Kind.UPDATE
            else -> if (low > 0x1000) Kind.DLC else null
        }
    }

    fun baseOf(titleId: String): String {
        val value = titleId.toLongOrNull(16) ?: return titleId.uppercase()
        val base = when (kind(titleId)) {
            Kind.UPDATE -> value and 0xFFF.toLong().inv()
            Kind.DLC -> (value and 0xFFF.toLong().inv()) - 0x1000
            else -> value
        }
        return "%016X".format(base)
    }

    /** The first line of the bundled index: "# titledb <commit> <date>". */
    fun indexHeader(context: Context): String? { index(context); return header }
}
