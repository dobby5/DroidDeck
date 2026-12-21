// The emulators the add-on knows besides DroidDeck's own: Android apps from assets/android-emulators.json, and Linux
// AppImages from assets/desktop-emulators.json that it installs into DroidDeck's runtime.
import com.droiddeck.addon.app
import kotlin.js.JSON

class Extra(val key: String, val type: String, val value: String, val values: List<String>, val optional: Boolean)

class Launch(
    val component: String?,
    val action: String?,
    val categories: List<String>,
    val data: String?,
    val flags: List<String>,
    val extras: List<Extra>,
)

class AndroidApp(
    val id: String,
    val name: String,
    val icon: String?,
    val platforms: Set<String>,
    val exts: Set<String>?,
    val packages: List<String>,
    val play: String?,
    val signers: Set<String>,
    val download: Source?,
    val launch: Launch?,
    val notes: String,
    val manual: String?,
    /** The prefix of the native libraries that hold the games the app ships itself, such as DroidPlay's. */
    val bundled: String?,
    /** A front end that starts games in other emulators, offered after the emulators themselves. */
    val frontend: Boolean,
) {
    fun supports(platform: String?): Boolean = platform != null && ("*" in platforms || platform in platforms)

    fun accepts(platform: String?, ext: String): Boolean = supports(platform) && (exts == null || ext.lowercase() in exts)

    val canDownload: Boolean get() = download != null && signers.isNotEmpty()
}

/** An AppImage the add-on installs into the Linux runtime, and how it starts a game. */
class LinuxApp(
    val id: String,
    val name: String,
    val platforms: Set<String>,
    /** The arguments that start a game, with `{path}` for the game's path in the session. */
    val args: List<String>,
    val atPanel: Boolean,
    /** A build the catalog names, when it does not follow [release]. */
    val build: Release?,
    val release: Source?,
    val icon: String,
    val category: String,
    val notes: String,
)

object Catalog {
    const val ANDROID = "assets/android-emulators.json"
    const val LINUX = "assets/desktop-emulators.json"

    private var android: List<AndroidApp>? = null
    private var linux: List<LinuxApp>? = null

    private fun strings(a: dynamic): List<String> = a.unsafeCast<Array<String>?>()?.toList().orEmpty()

    private fun text(o: dynamic, key: String): String? = (o[key] as? String)?.ifEmpty { null }

    fun parseAndroid(json: String): List<AndroidApp> {
        val apps = JSON.parse<dynamic>(json).apps.unsafeCast<Array<dynamic>>()
        return apps.map { o ->
            AndroidApp(
                id = o.id as String,
                name = o.name as String,
                icon = text(o, "icon"),
                platforms = strings(o.platforms).toSet(),
                exts = if (o.exts == null) null else strings(o.exts).map { it.lowercase() }.toSet(),
                packages = strings(o.packages),
                play = text(o, "play"),
                signers = strings(o.signers).map { it.lowercase() }.toSet(),
                download = Releases.source(o.download),
                launch = if (o.launch == null) null else launch(o.launch),
                notes = text(o, "notes").orEmpty(),
                manual = text(o, "manual"),
                bundled = text(o, "bundled"),
                frontend = o.frontend == true,
            )
        }
    }

    private fun launch(o: dynamic): Launch = Launch(
        component = text(o, "component"),
        action = text(o, "action"),
        categories = strings(o.categories),
        data = text(o, "data"),
        flags = strings(o.flags),
        extras = o.extras.unsafeCast<Array<dynamic>?>().orEmpty().map { e ->
            Extra(e.key as String, text(e, "type") ?: "string", text(e, "value").orEmpty(), strings(e.values), e.optional == true)
        },
    )

    fun parseLinux(json: String): List<LinuxApp> {
        val packages = JSON.parse<dynamic>(json).packages.unsafeCast<Array<dynamic>>()
        return packages.map { o ->
            val url = text(o, "url")
            val sha = text(o, "sha256")
            LinuxApp(
                id = o.id as String,
                name = o.name as String,
                platforms = strings(o.platforms).toSet(),
                args = strings(o.args).ifEmpty { listOf("{path}") },
                atPanel = o.atPanel == true,
                build = if (url != null && sha != null) Release(text(o, "version").orEmpty(), url, sha, (o.size as? Double) ?: 0.0) else null,
                release = Releases.source(o.release),
                icon = text(o, "icon") ?: "applications-games",
                category = text(o, "category") ?: "Game;Emulator",
                notes = text(o, "notes").orEmpty(),
            )
        }
    }

    fun android(): List<AndroidApp> = android ?: (app.files.asset(ANDROID)?.let(::parseAndroid).orEmpty()).also { android = it }

    fun linux(): List<LinuxApp> = linux ?: (app.files.asset(LINUX)?.let(::parseLinux).orEmpty()).also { linux = it }

    fun androidApp(id: String): AndroidApp? = android().firstOrNull { it.id == id }

    fun linuxApp(id: String): LinuxApp? = linux().firstOrNull { it.id == id }
}
