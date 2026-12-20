import kotlin.js.Date
import kotlin.math.floor

class Folder(
    val id: String, val label: String, val path: String, val paused: Boolean, val blocked: Boolean,
    val state: String, val globalBytes: Double, val needBytes: Double, val errors: Int, val sharedWith: List<String>,
) {
    val syncing get() = !paused && !blocked && state in ACTIVE && needBytes > 0
    val outOfSync get() = !paused && !blocked && (errors > 0 || state == "error" || (state == "idle" && needBytes > 0))
    val percent get() = percentOf(globalBytes, needBytes)

    companion object {
        private val ACTIVE = setOf("syncing", "sync-preparing", "sync-waiting")
    }
}

class Device(val id: String, val name: String, val connected: Boolean, val address: String?, val lastSeen: Double?)

class PendingFolder(val id: String, val label: String, val offeredBy: String, val deviceId: String)

class Snapshot(
    val myId: String,
    val folders: List<Folder>,
    val devices: List<Device>,
    val pendingFolders: List<PendingFolder>,
    val pendingDevices: List<String>,
    val inBytesPerSecond: Double,
    val outBytesPerSecond: Double,
) {
    val blocked get() = folders.filter { it.blocked }
    val needsAttention get() = blocked.isNotEmpty() || pendingFolders.isNotEmpty() || pendingDevices.isNotEmpty() || folders.any { it.outOfSync }
    val syncing get() = folders.any { it.syncing }
    val needBytes get() = folders.filter { it.syncing }.sumOf { it.needBytes }

    val percent: Int get() {
        val active = folders.filter { it.syncing }
        return percentOf(active.sumOf { it.globalBytes }, active.sumOf { it.needBytes })
    }
}

/** How much of [global] is in place, 0 to 99: a folder that still needs bytes is never shown as done. */
fun percentOf(global: Double, need: Double): Int {
    if (global <= 0) return 0
    return floor((global - need).coerceAtLeast(0.0) * 100 / global).toInt().coerceIn(0, 99)
}

/** Syncthing's REST answers, read field by field. */
object Parse {
    fun unreadableStatus(): dynamic {
        val o: dynamic = js("({})")
        o.state = "error"
        o.errors = 1
        return o
    }

    fun folder(config: dynamic, status: dynamic, blocked: Boolean, names: Map<String, String>): Folder {
        val id = text(config, "id")
        val shared = records(record(config)?.devices).mapNotNull { names[text(it, "deviceID")] }
        return Folder(
            id, str(config, "label")?.ifEmpty { null } ?: id, text(config, "path"), blocked || flag(config, "paused"), blocked,
            text(status, "state"), num(status, "globalBytes"), num(status, "needBytes"),
            (num(status, "errors") + num(status, "pullErrors")).toInt(), shared,
        )
    }

    /** The other devices' names by ID; a device without a name shows the start of its ID. */
    fun deviceNames(devices: List<dynamic>, myId: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (d in devices) {
            val id = text(d, "deviceID")
            if (id.isEmpty() || id == myId) continue
            out[id] = str(d, "name")?.ifEmpty { null } ?: id.take(7)
        }
        return out
    }

    fun pendingDevices(json: dynamic): List<String> =
        fields(json).map { id -> str(record(json)[id], "name")?.ifEmpty { null } ?: id.take(7) }

    fun pendingFolders(json: dynamic, names: Map<String, String>): List<PendingFolder> {
        val out = ArrayList<PendingFolder>()
        for (folderId in fields(json)) {
            val offeredBy = record(record(record(json)[folderId])?.offeredBy)
            for (device in fields(offeredBy)) {
                val label = str(offeredBy[device], "label")?.ifEmpty { null } ?: folderId
                out.add(PendingFolder(folderId, label, names[device] ?: device.take(7), device))
            }
        }
        return out
    }

    /** A time Syncthing reports, or null for its zero time. */
    fun time(s: String?): Double? {
        if (s.isNullOrEmpty()) return null
        val ms = Date.parse(milliseconds(s))
        return if (ms.isNaN() || ms <= 86_400_000.0) null else ms
    }

    /** Go writes up to nine digits of a second; the engine's Date reads three. */
    private fun milliseconds(s: String): String {
        val dot = s.indexOf('.', s.indexOf('T').coerceAtLeast(0))
        if (dot < 0) return s
        var end = dot + 1
        while (end < s.length && s[end] in '0'..'9') end++
        return s.substring(0, dot + 1) + s.substring(dot + 1, end).padEnd(3, '0').take(3) + s.substring(end)
    }
}
