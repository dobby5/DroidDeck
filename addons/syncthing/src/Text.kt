import com.droiddeck.addon.LocaleKey
import com.droiddeck.addon.app
import kotlin.js.Date
import kotlin.math.floor

fun t(key: LocaleKey, vararg args: Any?): String = app.locale.get(key, *args)

/** A size as Android writes it short: powers of 1000, one decimal below 10. */
fun size(bytes: Double): String {
    val units = listOf(Strings.size_b, Strings.size_kb, Strings.size_mb, Strings.size_gb, Strings.size_tb)
    var value = bytes.coerceAtLeast(0.0)
    var unit = 0
    while (value >= 999.5 && unit < units.size - 1) {
        value /= 1000
        unit++
    }
    return t(units[unit], app.locale.number(value, if (unit > 0 && value < 9.95) 1 else 0))
}

fun rate(bytesPerSecond: Double): String = t(Strings.rate, size(bytesPerSecond))

/** How long ago [ms] was, in whole minutes, hours or days. */
fun ago(ms: Double, now: Double = Date.now()): String {
    val minutes = floor((now - ms) / 60_000).toInt()
    return when {
        minutes < 1 -> t(Strings.ago_now)
        minutes < 60 -> t(Strings.ago_minutes, minutes)
        minutes < 24 * 60 -> t(Strings.ago_hours, minutes / 60)
        else -> t(Strings.ago_days, minutes / (24 * 60))
    }
}

/** A device ID as `ABCDEFG-…-UVWXYZ0`. */
fun shortId(id: String) = if (id.length > 16) "${id.take(7)}-…-${id.takeLast(7)}" else id

private const val BASE64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

/** Base64 of [text]'s UTF-8 bytes. */
fun base64(text: String): String {
    val bytes = text.encodeToByteArray()
    val out = StringBuilder()
    var i = 0
    while (i < bytes.size) {
        val b0 = bytes[i].toInt() and 0xFF
        val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
        val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
        out.append(BASE64[b0 shr 2])
        out.append(BASE64[((b0 and 3) shl 4) or (b1 shr 4)])
        out.append(if (i + 1 < bytes.size) BASE64[((b1 and 15) shl 2) or (b2 shr 6)] else '=')
        out.append(if (i + 2 < bytes.size) BASE64[b2 and 63] else '=')
        i += 3
    }
    return out.toString()
}
