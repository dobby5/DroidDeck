// Text the pages show: translations, sizes and how long ago something happened.
import com.droiddeck.addon.LocaleKey
import com.droiddeck.addon.app
import kotlin.js.Date
import kotlin.math.floor

fun t(key: LocaleKey, vararg args: Any?): String = app.locale.get(key, *args)

private fun rounded(x: Double): Int = floor(x + 0.5).toInt()

fun formatBytes(bytes: Double): String = when {
    bytes >= 1073741824 -> app.locale.number(bytes / 1073741824, 1) + " GB"
    bytes >= 1048576 -> app.locale.number(bytes / 1048576, 1) + " MB"
    bytes >= 1024 -> "${rounded(bytes / 1024)} KB"
    bytes >= 0 -> "${bytes.toInt()} B"
    else -> ""
}

/** How long ago [at] was, in whole minutes, hours or days. */
fun ago(at: Double, now: Double = Date.now()): String {
    val minutes = floor((now - at) / 60_000).toInt().coerceAtLeast(0)
    return when {
        minutes < 1 -> t(Strings.time_now)
        minutes < 60 -> t(Strings.time_minutes, minutes)
        minutes < 48 * 60 -> t(Strings.time_hours, minutes / 60)
        else -> t(Strings.time_days, minutes / (24 * 60))
    }
}

/** A Switch update's version as the eShop counts it: v65536 is update 1. */
fun switchVersion(version: Double): String = (version / 65536).toInt().toString()
