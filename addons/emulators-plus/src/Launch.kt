// Builds the intent that starts a game in an Android emulator from the catalog's launch template.
import com.droiddeck.addon.IntentExtra
import com.droiddeck.addon.IntentFlag

/** The values a template's placeholders take; null where the game has none. */
class LaunchValues(
    val path: String? = null,
    val uri: String? = null,
    val provider: String? = null,
    val id: String? = null,
    val titleId: String? = null,
    val pkg: String,
    val core: String? = null,
) {
    fun of(name: String): String? = when (name) {
        "path" -> path
        "uri" -> uri
        "provider" -> provider
        "id" -> id
        "titleid" -> titleId
        "package" -> pkg
        "core" -> core
        else -> null
    }
}

/** The arguments of `app.packages.start`. */
class StartSpec(
    val packageName: String?,
    val component: String?,
    val action: String?,
    val categories: List<String>,
    val data: String?,
    val extras: List<IntentExtra>,
    val flags: List<IntentFlag>,
)

enum class Handover { DOCUMENT_URI, PROVIDER_URI, FILE_PATH, ID_FILE, TITLE_ID, DEEP_LINK, OPEN_APP }

object Launcher {
    private val PLACEHOLDER = Regex("\\{([a-z]+)(:url)?\\}")

    /** How the template hands the game over. */
    fun handover(app: AndroidApp): Handover {
        val launch = app.launch ?: return Handover.OPEN_APP
        val used = (listOfNotNull(launch.data) + launch.extras.flatMap { listOf(it.value) + it.values }).joinToString(" ")
        return when {
            launch.data?.contains("://") == true && !launch.data.startsWith("{") -> Handover.DEEP_LINK
            "{id}" in used -> Handover.ID_FILE
            "{uri}" in used -> Handover.DOCUMENT_URI
            "{provider}" in used -> Handover.PROVIDER_URI
            "{titleid}" in used -> Handover.TITLE_ID
            "{path" in used -> Handover.FILE_PATH
            else -> Handover.OPEN_APP
        }
    }

    /** Which placeholders the template uses, so only those values are worked out. */
    fun uses(app: AndroidApp): Set<String> {
        val launch = app.launch ?: return emptySet()
        val all = listOfNotNull(launch.component, launch.data) + launch.extras.flatMap { listOf(it.value) + it.values }
        return all.flatMap { t -> PLACEHOLDER.findAll(t).map { it.groupValues[1] } }.toSet()
    }

    /** Fills a template; null when it names a value this game does not have. */
    fun expand(template: String, values: LaunchValues): String? {
        var missing = false
        val out = PLACEHOLDER.replace(template) { m ->
            val value = values.of(m.groupValues[1])
            when {
                value == null -> { missing = true; "" }
                m.groupValues[2].isNotEmpty() -> js("encodeURIComponent")(value).unsafeCast<String>()
                else -> value
            }
        }
        return if (missing) null else out
    }

    /** The first non-empty line of an ID file (Game.psvita, Game.ps4): the title ID the emulator should boot. */
    fun idFromFile(text: String): String? = text.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() }

    /** The intent for [values], or null when the template cannot be filled. */
    fun build(app: AndroidApp, values: LaunchValues): StartSpec? {
        val launch = app.launch ?: return null
        var pkg: String? = values.pkg
        var component: String? = null
        launch.component?.let { c ->
            val spec = expand(c, values) ?: return null
            val owner = if ('/' in spec) spec.substringBefore('/') else values.pkg
            val cls = spec.substringAfter('/', spec)
            component = "$owner/$cls"
            pkg = null
        }
        val data = launch.data?.let { expand(it, values) ?: return null }
        val extras = ArrayList<IntentExtra>()
        for (extra in launch.extras) {
            if (extra.type == "string_array") {
                val items = extra.values.map { expand(it, values) }
                if (items.any { it == null }) { if (extra.optional) continue else return null }
                extras += IntentExtra(extra.key, "string_array", values = items.filterNotNull())
                continue
            }
            val value = expand(extra.value, values) ?: if (extra.optional) continue else return null
            extras += when (extra.type) {
                "bool" -> IntentExtra(extra.key, "bool", value.toBoolean())
                "int" -> IntentExtra(extra.key, "int", value.toIntOrNull() ?: return null)
                "long" -> IntentExtra(extra.key, "long", value.toDoubleOrNull() ?: return null)
                else -> IntentExtra(extra.key, "string", value)
            }
        }
        val flags = launch.flags.mapNotNull { f -> IntentFlag.entries.firstOrNull { it.name == f } }
        return StartSpec(pkg, component, launch.action, launch.categories, data, extras, flags)
    }
}
