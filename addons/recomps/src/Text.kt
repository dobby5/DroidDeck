// Text the page shows: the catalogs' Markdown as plain text, sizes, times, and the host's error messages in the
// user's language.
import com.droiddeck.addon.SteamBranch
import com.droiddeck.addon.app
import kotlin.math.floor
import kotlin.math.max

private val BOLD = Regex("\\*\\*([^*]+)\\*\\*")
private val ITALIC = Regex("(^|[^\\w*])\\*([^*\\n]+)\\*")
private val CODE = Regex("`([^`]+)`")
private val LINK = Regex("\\[([^\\]]+)\\]\\(([^)]+)\\)")

/** Recompa writes its notes in Markdown; the page shows them as plain text. */
fun plainText(md: String): String =
    md.replace(BOLD, "$1").replace(ITALIC, "$1$2").replace(CODE, "$1").replace(LINK, "$1 ($2)").trim()

private fun rounded(x: Double): Int = floor(x + 0.5).toInt()

fun formatBytes(bytes: Double): String = when {
    bytes >= 1073741824 -> app.locale.number(bytes / 1073741824, 1) + " GB"
    bytes >= 1048576 -> app.locale.number(bytes / 1048576, 1) + " MB"
    bytes >= 1024 -> "${rounded(bytes / 1024)} KB"
    bytes >= 0 -> "${bytes.toInt()} B"
    else -> ""
}

fun formatSpeed(bps: Double): String = if (bps <= 0) "" else formatBytes(bps) + "/s"

fun formatEta(seconds: Double): String {
    val s = max(0, rounded(seconds))
    val h = s / 3600
    val m = (s % 3600) / 60
    fun pad(n: Int) = (if (n < 10) "0" else "") + n
    return if (h > 0) "$h:${pad(m)}:${pad(s % 60)}" else "$m:${pad(s % 60)}"
}

private val VERSION = Regex("(^|[^\\d.])(\\d+(?:\\.\\d+)+)(?!\\d|\\.\\d)")

/**
 * The Steam branch a port was made for, when its text names a version a branch is named or described by. Every part
 * must match: "1.5.12620" picks 1_5_12620, never 1_5_12459; "2.5" picks 2_5_old.
 */
fun branchFor(text: String, branches: List<SteamBranch>): String? {
    val versions = VERSION.findAll(text).map { it.groupValues[2].split(".") }.toList()
    for (parts in versions.sortedByDescending { it.size }) {
        val pattern = Regex("(?:^|[^0-9._]|(?:^|[^0-9])[._])${parts.joinToString("[._]")}(?![._]?[0-9])")
        val hit = branches.find { it.name != "public" && (pattern.containsMatchIn(it.name) || pattern.containsMatchIn(it.description)) }
        if (hit != null) return hit.name
    }
    return null
}

private val WRONG_APP = Regex("^the app is (\\S+), not (\\S+)$")
private val WRONG_CPU = Regex("no code for this device \\(([^)]*)\\)")

/** The host's English error for a failed install, in the user's language where the page knows it. */
fun installError(message: String): String {
    val wrong = WRONG_APP.find(message)
    if (wrong != null) return app.locale.get(Strings.apk_mismatch, wrong.groupValues[1])
    if ("not signed by a listed key" in message) return app.locale.get(Strings.apk_signer)
    val cpu = WRONG_CPU.find(message)
    if (cpu != null) return app.locale.get(Strings.apk_wrong_cpu, cpu.groupValues[1], app.packages.abis().joinToString(", "))
    if ("not an app Android can read" in message) return app.locale.get(Strings.apk_unreadable)
    if (message == "the download failed") return app.locale.get(Strings.download_failed)
    if (message == "Android did not answer the install") return app.locale.get(Strings.no_answer)
    return message
}

fun cpuError(message: String): Boolean = "no code for this device" in message
