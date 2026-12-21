// Updates of the emulators the add-on downloads itself: Android apps from their projects' releases, and the Linux
// AppImages it installs. Apps from Google Play update through Play. A version the player picked by hand is pinned: no
// update is offered for it until they turn updates back on.
import com.droiddeck.addon.PackageInfo
import com.droiddeck.addon.app
import com.droiddeck.addon.obj
import kotlin.js.Date

enum class Origin { LAUNCHER, PLAY, OTHER }

/** An Android emulator as installed: which package, and whether DroidDeck may update it. */
class Installed(
    val pkg: String,
    val versionName: String,
    val versionCode: Double,
    val updated: Double,
    /** Signed with a key the catalog lists, so the project's downloads can update it. */
    val official: Boolean,
    val installer: String?,
    val origin: Origin,
    val label: String?,
)

/** What the add-on installed for a package: the release and the install it made, so a reinstall from elsewhere shows. */
class InstallRecord(val identity: String, val version: String, val updated: Double)

object Updates {
    const val START = "start"
    const val DAILY = "daily"
    const val WEEKLY = "weekly"
    const val NEVER = "never"
    val INTERVALS = listOf(START, DAILY, WEEKLY, NEVER)
    const val REMIND_MS = 24 * 3600_000.0
    private const val DAY_MS = 24 * 3600_000.0
    const val PLAY_STORE = "com.android.vending"

    var checkedThisStart = false

    fun installed(app: AndroidApp, info: Map<String, PackageInfo>): Installed? {
        for (pkg in app.packages) {
            val p = info[pkg] ?: continue
            val installer = p.installer
            return Installed(
                pkg = pkg,
                versionName = p.versionName.orEmpty(),
                versionCode = p.versionCode,
                updated = p.updatedAt,
                official = app.signers.isNotEmpty() && p.signers.any { it.lowercase() in app.signers },
                installer = installer,
                origin = when (installer) {
                    "launcher" -> Origin.LAUNCHER
                    PLAY_STORE -> Origin.PLAY
                    else -> Origin.OTHER
                },
                label = p.label,
            )
        }
        return null
    }

    /** Installed from somewhere DroidDeck cannot update, or signed with a key the catalog does not list. */
    fun foreign(installed: Installed): Boolean = installed.origin != Origin.LAUNCHER && (!installed.official || installed.origin == Origin.PLAY)

    fun interval(): String = app.storage.get<String>("interval")?.takeIf { it in INTERVALS } ?: DAILY

    fun setInterval(value: String) = app.storage.set("interval", value.takeIf { it in INTERVALS } ?: DAILY)

    fun lastCheck(): Double = app.storage.get<Double>("lastCheck") ?: 0.0

    fun due(interval: String, last: Double, now: Double, checkedThisStart: Boolean): Boolean = when (interval) {
        START -> !checkedThisStart
        DAILY -> now - last >= DAY_MS || now < last
        WEEKLY -> now - last >= 7 * DAY_MS || now < last
        else -> false
    }

    fun due(now: Double = Date.now()): Boolean = due(interval(), lastCheck(), now, checkedThisStart)

    fun checked(now: Double = Date.now()) {
        checkedThisStart = true
        app.storage.set("lastCheck", now)
    }

    private fun release(key: String): Release? = Release.of(app.storage.get<dynamic>(key))

    private fun setRelease(key: String, release: Release?) = if (release == null) app.storage.remove(key) else app.storage.set(key, release.toJson())

    fun latest(id: String): Release? = release("latest.$id")

    fun setLatest(id: String, release: Release?) = setRelease("latest.$id", release)

    fun record(pkg: String): InstallRecord? {
        val o: dynamic = app.storage.get<Any>("installed.$pkg") ?: return null
        if (o.identity == null) return null
        return InstallRecord(o.identity as String, o.version as String, o.updated as Double)
    }

    fun setRecord(pkg: String, release: Release, updated: Double) =
        app.storage.set("installed.$pkg", obj("identity" to release.identity, "version" to release.version, "updated" to updated))

    fun pinned(id: String): String? = app.storage.get("pinned.$id")

    fun setPinned(id: String, version: String?) = if (version == null) app.storage.remove("pinned.$id") else app.storage.set("pinned.$id", version)

    fun skipped(id: String): String? = app.storage.get("skipped.$id")

    fun skip(id: String, release: Release) = app.storage.set("skipped.$id", release.identity)

    fun remindLater(id: String, now: Double = Date.now()) = app.storage.set("remind.$id", now + REMIND_MS)

    private fun remindAt(id: String): Double = app.storage.get("remind.$id") ?: 0.0

    /** Whether [latest] is a newer build than the one installed. */
    fun newer(latest: Release, installed: Installed, record: InstallRecord?): Boolean {
        if (record != null && record.updated == installed.updated) {
            if (record.identity == latest.identity) return false
            return Releases.compare(latest.version, record.version) >= 0
        }
        return Releases.newer(latest.version, installed.versionName)
    }

    /** The update to offer for [app], or null: none found, Play's to update, pinned, or another key signed it. */
    fun available(app: AndroidApp, installed: Installed?): Release? {
        installed ?: return null
        if (!app.canDownload || !installed.official || installed.origin == Origin.PLAY) return null
        if (pinned(app.id) != null) return null
        val latest = latest(app.id) ?: return null
        return latest.takeIf { newer(it, installed, record(installed.pkg)) }
    }

    /** The update to ask about before a game starts: not skipped and not put off. */
    fun toAsk(app: AndroidApp, installed: Installed?, now: Double = Date.now()): Release? {
        val update = available(app, installed) ?: return null
        if (skipped(app.id) == update.identity) return null
        if (remindAt(app.id) > now) return null
        return update
    }

    fun linuxPinned(id: String): String? = app.storage.get("linux.pinned.$id")

    fun setLinuxPinned(id: String, version: String?) =
        if (version == null) app.storage.remove("linux.pinned.$id") else app.storage.set("linux.pinned.$id", version)

    fun linuxLatest(id: String): Release? = release("linux.latest.$id")

    fun setLinuxLatest(id: String, release: Release?) = setRelease("linux.latest.$id", release)

    /**
     * The version to update a Linux package to, or null. One that follows its project's releases has an update when a
     * newer release publishes its asset's SHA-256; one the catalog names a build of, when that build differs.
     */
    fun linuxAvailable(app: LinuxApp, installed: String?, pinned: String?, latest: Release?): String? {
        if (installed.isNullOrEmpty() || pinned != null) return null
        if (app.release != null) {
            val release = latest?.takeIf { it.sha256 != null } ?: return null
            return release.version.takeIf { it != installed && Releases.compare(it, installed) > 0 }
        }
        return app.build?.version?.takeIf { it.isNotEmpty() && it != installed }
    }
}
