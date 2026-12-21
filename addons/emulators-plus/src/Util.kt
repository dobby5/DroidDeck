// Small helpers: file names, little-endian numbers in binary strings, and starting work without waiting for it.
import com.droiddeck.addon.app
import com.droiddeck.addon.promise

/** Starts [block] without waiting for it; a failure is logged. */
fun launch(block: suspend () -> Unit) {
    promise {
        try {
            block()
        } catch (e: Throwable) {
            app.log.error(message(e))
        }
    }
}

fun message(e: Throwable): String = e.message ?: e.toString()

fun fileName(path: String): String = path.trimEnd('/').substringAfterLast('/')

fun extension(name: String): String = fileName(name).substringAfterLast('.', "").lowercase()

fun withoutExtension(name: String): String = fileName(name).let { n -> if ('.' in n) n.substringBeforeLast('.') else n }

fun parentOf(path: String): String = path.trimEnd('/').substringBeforeLast('/', "")

fun joinPath(folder: String, rel: String): String = if (rel.isEmpty()) folder else folder.trimEnd('/') + "/" + rel.trimStart('/')

/** Whether [path] is [folder] or lies in it. */
fun inside(folder: String, path: String): Boolean = path == folder || path.startsWith(folder.trimEnd('/') + "/")

/** A byte of a binary string, as `app.folders.bytes` returns one: a character from 0 to 255 per byte. */
fun byteAt(b: String, at: Int): Int = b[at].code and 0xff

fun le16(b: String, at: Int): Int = byteAt(b, at) or (byteAt(b, at + 1) shl 8)

/** Unsigned, as a Double, since a Kotlin Int would turn the top bit into a sign. */
fun le32(b: String, at: Int): Double = byteAt(b, at) + byteAt(b, at + 1) * 256.0 + byteAt(b, at + 2) * 65536.0 + byteAt(b, at + 3) * 16777216.0

fun le64(b: String, at: Int): Double = le32(b, at) + le32(b, at + 4) * 4294967296.0

/** Bytes [at] to [at] + 8 as a 16-digit upper-case hex number, the way title IDs are written. */
fun hex64(b: String, at: Int): String = (7 downTo 0).joinToString("") { i -> byteAt(b, at + i).toString(16).padStart(2, '0') }.uppercase()

fun ascii(b: String, at: Int, length: Int): String = b.substring(at, minOf(b.length, at + length))

/** UTF-8 bytes in a binary string, decoded. */
fun utf8(b: String): String {
    val out = StringBuilder()
    var i = 0
    while (i < b.length) {
        val c = byteAt(b, i)
        val (code, size) = when {
            c < 0x80 -> c to 1
            c < 0xE0 && i + 1 < b.length -> (((c and 0x1F) shl 6) or (byteAt(b, i + 1) and 0x3F)) to 2
            c < 0xF0 && i + 2 < b.length -> (((c and 0x0F) shl 12) or ((byteAt(b, i + 1) and 0x3F) shl 6) or (byteAt(b, i + 2) and 0x3F)) to 3
            i + 3 < b.length -> (((c and 0x07) shl 18) or ((byteAt(b, i + 1) and 0x3F) shl 12) or ((byteAt(b, i + 2) and 0x3F) shl 6) or (byteAt(b, i + 3) and 0x3F)) to 4
            else -> 0xFFFD to 1
        }
        if (code >= 0x10000) {
            val v = code - 0x10000
            out.append((0xD800 + (v shr 10)).toChar()).append((0xDC00 + (v and 0x3FF)).toChar())
        } else out.append(code.toChar())
        i += size
    }
    return out.toString()
}

/** The text up to the first NUL byte. */
fun zeroEnded(b: String): String = b.substringBefore('\u0000')
