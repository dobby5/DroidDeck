import com.droiddeck.addon.app
import com.droiddeck.addon.obj

/** What the screens show, as `state.sync`, built from [Sync]'s state. */
object View {
    fun phase(): String = when {
        Sync.phase == Sync.Phase.FAILED -> "failed"
        !Prefs.enabled() -> "off"
        Sync.phase != Sync.Phase.RUNNING || Sync.snapshot == null -> "starting"
        else -> "running"
    }

    fun main(): dynamic {
        val snap = Sync.snapshot
        val phase = phase()
        val missing = phase == "off" && Sync.missing
        val runtime = phase != "off" || app.launcher.runtime()
        return obj(
            "phase" to phase,
            "hint" to t(
                when {
                    missing -> Strings.missing
                    !runtime -> Strings.needs_runtime
                    else -> Strings.enable_hint
                },
            ),
            "canEnable" to (!missing && runtime),
            "failure" to failure(),
            "status" to if (snap == null) null else status(snap),
            "myId" to (snap?.myId ?: ""),
            "shortId" to shortId(snap?.myId ?: ""),
            "idLines" to (snap?.myId ?: "").chunked(32).joinToString("\n"),
            "folders" to (snap?.folders.orEmpty().sortedByDescending { it.blocked }.map(::folder)),
            "devices" to snap?.devices.orEmpty().map(::device),
            "waiting" to waiting(snap),
        )
    }

    private fun failure(): String {
        val f = Sync.failure ?: return ""
        return if (f == Sync.MISSING) t(Strings.missing) else f
    }

    /** The headline of the status: the same words the notification's title uses. */
    private fun headline(snap: Snapshot?): String = t(
        when {
            Sync.phase == Sync.Phase.FAILED -> Strings.status_failed
            Sync.phase != Sync.Phase.RUNNING || snap == null -> Strings.status_starting
            Sync.pauseRequested && Sync.devicesPaused -> Strings.status_paused
            Sync.pauseRequested -> Strings.status_pausing
            Sync.devicesPaused -> Strings.status_resuming
            snap.needsAttention -> Strings.status_attention
            snap.syncing -> Strings.status_syncing
            else -> Strings.status_up_to_date
        },
    )

    private fun summary(snap: Snapshot): String =
        t(Strings.summary, snap.folders.size, snap.devices.count { it.connected }, snap.devices.size)

    private fun status(snap: Snapshot): dynamic {
        val paused = Sync.pauseRequested || Sync.devicesPaused
        val active = snap.syncing && !paused
        val detail = when (Sync.autoPause) {
            "wifi" -> t(Strings.paused_wifi)
            "game" -> t(Strings.paused_game)
            else -> if (active) t(Strings.left, size(snap.needBytes)) else summary(snap)
        }
        return obj(
            "headline" to headline(snap),
            "detail" to detail,
            "active" to active,
            "attention" to (snap.needsAttention && !paused),
            "settled" to (!paused && !snap.syncing && !snap.needsAttention),
            "paused" to paused,
            "percent" to "${snap.percent}%",
            "progress" to snap.percent / 100.0,
            "down" to "↓ " + rate(snap.inBytesPerSecond),
            "up" to "↑ " + rate(snap.outBytesPerSecond),
            "pause" to t(if (Sync.userPaused) Strings.resume else Strings.pause),
        )
    }

    private fun folder(f: Folder): dynamic {
        val (state, tone) = when {
            f.paused -> t(Strings.folder_paused) to "plain"
            f.syncing -> t(Strings.folder_syncing, f.percent) to "busy"
            f.outOfSync -> t(Strings.folder_out_of_sync) to "warn"
            f.state == "scanning" || f.state == "scan-waiting" -> t(Strings.folder_scanning) to "plain"
            else -> t(Strings.folder_up_to_date) to "ok"
        }
        val detail = when {
            f.errors > 0 -> t(Strings.folder_errors, f.errors)
            f.sharedWith.isEmpty() -> size(f.globalBytes)
            else -> t(Strings.folder_detail, size(f.globalBytes), f.sharedWith.joinToString(", "))
        }
        return obj("id" to f.id, "label" to f.label, "path" to f.path, "blocked" to f.blocked, "state" to state, "tone" to tone, "detail" to detail)
    }

    private fun device(d: Device): dynamic {
        val detail = when {
            d.connected -> d.address?.substringAfter("://") ?: ""
            d.lastSeen != null -> t(Strings.last_seen, ago(d.lastSeen))
            else -> ""
        }
        return obj(
            "name" to d.name, "detail" to detail, "state" to t(if (d.connected) Strings.connected else Strings.offline),
            "tone" to if (d.connected) "ok" else "plain",
        )
    }

    private fun waiting(snap: Snapshot?): dynamic {
        val devices = snap?.pendingDevices.orEmpty().map { name -> obj("text" to t(Strings.pending_device, name)) }
        val folders = snap?.pendingFolders.orEmpty().mapIndexed { i, f -> obj("text" to t(Strings.pending_folder, f.offeredBy, f.label), "index" to i) }
        return obj("has" to (devices.isNotEmpty() || folders.isNotEmpty()), "devices" to devices, "folders" to folders)
    }

    /** `state.advanced`: the ports in use and the end of the API key. */
    fun advanced(): dynamic {
        val ports = Sync.ports
        return obj(
            "sync" to (ports?.sync?.toString() ?: "—"),
            "discovery" to (ports?.discovery?.toString() ?: "—"),
            "apiKey" to (Sync.apiKeyTail?.let { "••••••••••••••••••••$it" } ?: "—"),
            "running" to (Sync.phase == Sync.Phase.RUNNING),
            "auto" to t(Strings.auto).uppercase(),
        )
    }

    class Notice(val title: String, val text: String, val pause: String)

    fun notice(): Notice {
        val snap = Sync.snapshot
        return Notice(headline(snap), snap?.let(::summary) ?: "", t(if (Sync.userPaused) Strings.resume else Strings.pause))
    }
}
