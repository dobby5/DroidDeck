package com.droiddeck.addons.format

/** The API versions this engine runs. An add-on asks for one in `apiVersion`. */
object AddonApi {
    const val VERSION = 1
    val SUPPORTED = 1..VERSION
}

class ManifestException(val problems: List<String>) : IllegalArgumentException(problems.joinToString("; "))

/**
 * `manifest.json` of an add-on. Text fields hold plain text or `@locale:<key>`; the host resolves them with the
 * add-on's translations.
 */
class Manifest(
    val id: String,
    val name: String,
    val description: String,
    val version: Version,
    val author: String,
    val apiVersion: Int,
    val minAppVersion: Version?,
    val entryPoint: String,
    val icon: String?,
    val permissions: List<String>,
    val dependencies: List<Dependency>,
    val enabledByDefault: Boolean,
    val networkHosts: List<String>,
    val exports: List<String>,
    val events: List<String>,
    val settings: List<SettingSpec>,
    val navigation: List<NavSpec>,
    val defaultLocale: String,
    val storage: String?,
    /** A screen the host draws in the add-on's settings, below the declared settings. */
    val settingsScreen: String?,
    /** An export the game page calls with the game it shows; it answers with buttons (see `docs/addons`). */
    val gameActions: String? = null,
    /** Native programs the package ships as `bin/<abi>/<name>`, which `app.process` starts. */
    val programs: List<String> = emptyList(),
) {
    class Dependency(val id: String, val range: VersionRange, val optional: Boolean)

    class Option(val value: Any, val label: String)

    /** A setting the host draws in the add-on's settings page and keeps under the add-on's ID. */
    class SettingSpec(
        val key: String,
        val type: String,
        val title: String,
        val summary: String?,
        val default: Any?,
        val options: List<Option>,
        val min: Double?,
        val max: Double?,
    )

    /** A tab the host knows before the add-on runs, so it keeps its place in the tab layout while the add-on is off. */
    class NavSpec(val id: String, val title: String, val icon: String?, val screen: String, val placement: String, val after: String?)

    /** Whether [host] is one of `network.hosts`, where `*.example.com` covers every subdomain. */
    fun allowsHost(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        return networkHosts.any { p -> if (p.startsWith("*.")) h.endsWith(p.substring(1)) else h == p }
    }

    companion object {
        const val FILE = "manifest.json"

        /** The Android ABIs a package may ship programs for, under `bin/<abi>/`. */
        val ABIS = setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
        val PROGRAM = Regex("[a-z][a-z0-9_-]{0,31}")

        val ID = Regex("[a-z][a-z0-9]*([._-][a-z0-9]+)*")
        private val KEY = Regex("[a-z][A-Za-z0-9_]{0,63}")
        private val EXPORT_NAME = Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")
        private val EVENT = Regex("[a-z][a-z0-9_.-]{0,63}")
        private val HOST = Regex("(\\*\\.)?([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)*[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")
        private val LOCALE = Regex("[a-z]{2,3}([-_][A-Za-z0-9]{2,8})?")
        private val SETTING_TYPES = setOf("text", "toggle", "number", "choice")
        private val PLACEMENTS = setOf("bar", "more", "hidden")
        private val TOP = setOf(
            "\$schema", "id", "name", "description", "version", "author", "apiVersion", "minAppVersion", "entryPoint",
            "icon", "permissions", "dependencies", "enabledByDefault", "network", "exports", "events", "settings",
            "navigation", "defaultLocale", "storage", "settingsScreen", "gameActions", "programs",
        )

        fun parse(text: String): Manifest {
            val json = try {
                Json.parseObject(text)
            } catch (e: Exception) {
                throw ManifestException(listOf("manifest.json is not a JSON object: ${e.message}"))
            }
            return parse(json)
        }

        fun parse(json: Map<String, Any?>): Manifest {
            val problems = mutableListOf<String>()
            fun problem(message: String): Nothing? { problems += message; return null }
            (json.keys - TOP).forEach { problem("unknown field '$it'") }

            val id = json.string("id")?.takeIf { it.length in 2..64 && ID.matches(it) }
                ?: problem("id must be 2–64 lowercase letters and digits, separated by '.', '_' or '-'")
            val name = json.string("name")?.trim()?.takeIf { it.length in 1..80 } ?: problem("name must be 1–80 characters")
            val description = json["description"]?.let { (it as? String)?.takeIf { d -> d.length <= 500 } ?: problem("description must be text of at most 500 characters") }
            val version = json.string("version")?.let(Version::parse) ?: problem("version must look like 1.0.0")
            val author = json["author"]?.let { (it as? String)?.takeIf { a -> a.length <= 80 } ?: problem("author must be text of at most 80 characters") }
            val apiVersion = json.long("apiVersion")?.toInt()?.takeIf { it in AddonApi.SUPPORTED }
                ?: problem("apiVersion must be one of ${AddonApi.SUPPORTED.joinToString()}")
            val minApp = json["minAppVersion"]?.let { (it as? String)?.let(Version::parse) ?: problem("minAppVersion must look like 0.8.0") }
            val entry = json.string("entryPoint")?.takeIf { PackagePaths.valid(it) && it.startsWith("scripts/") && it.endsWith(".js") }
                ?: problem("entryPoint must be a compiled module under scripts/, such as scripts/main.js")
            val icon = json["icon"]?.let { (it as? String)?.takeIf(PackagePaths::valid) ?: problem("icon must be a path inside the package") }

            val permissions = (json["permissions"] ?: emptyList<Any>()).let { p ->
                (p as? List<*>)?.mapNotNull { n ->
                    (n as? String)?.takeIf(Permissions::known) ?: problem("unknown permission '$n'")
                } ?: problem("permissions must be a list").let { emptyList() }
            }
            if (permissions.size != permissions.toSet().size) problem("permissions are listed twice")

            val network = json["network"]?.let { it as? Map<*, *> ?: problem("network must be an object") }
            network?.keys?.filter { it != "hosts" }?.forEach { problem("unknown field 'network.$it'") }
            val hosts = (network?.get("hosts") as? List<*>).orEmpty().mapNotNull { h ->
                (h as? String)?.lowercase()?.takeIf { it.length <= 253 && HOST.matches(it) } ?: problem("network.hosts has an invalid host '$h'")
            }
            if ("network" in permissions && hosts.isEmpty()) problem("the network permission needs network.hosts")
            if ("network" !in permissions && hosts.isNotEmpty()) problem("network.hosts needs the network permission")

            val dependencies = (json["dependencies"] as? List<*> ?: emptyList<Any>().also {
                if (json["dependencies"] != null) problem("dependencies must be a list")
            }).mapNotNull { d -> dependency(d, id, ::problem) }

            val exports = names(json["exports"], "exports", EXPORT_NAME, ::problem)
            val events = names(json["events"], "events", EVENT, ::problem)
            val settings = (json["settings"] as? List<*>).orEmpty().mapNotNull { setting(it, ::problem) }
            if (settings.size != settings.map { it.key }.toSet().size) problem("settings keys must be unique")
            val navigation = (json["navigation"] as? List<*>).orEmpty().mapNotNull { nav(it, ::problem) }
            if (navigation.size != navigation.map { it.id }.toSet().size) problem("navigation ids must be unique")
            val enabled = json["enabledByDefault"]?.let { it as? Boolean ?: problem("enabledByDefault must be true or false") } ?: false
            val locale = json["defaultLocale"]?.let { (it as? String)?.takeIf(LOCALE::matches) ?: problem("defaultLocale must be a language code") } ?: "en"
            val storage = json["storage"]?.let { (it as? String)?.takeIf { s -> PackagePaths.valid(s) && s.endsWith(".json") } ?: problem("storage must be a .json file inside the package") }

            val settingsScreen = json["settingsScreen"]?.let { (it as? String)?.takeIf { s -> PackagePaths.valid(s) && s.endsWith(".json") } ?: problem("settingsScreen must be a .json file inside the package") }

            val gameActions = json["gameActions"]?.let { g ->
                when {
                    g !is String || g !in exports -> problem("gameActions must name a function listed under exports")
                    "library.read" !in permissions -> problem("gameActions needs the library.read permission")
                    else -> g
                }
            }

            val programs = names(json["programs"], "programs", PROGRAM, ::problem)
            if (programs.size != programs.toSet().size) problem("programs are listed twice")
            if (programs.isNotEmpty() && "process.native" !in permissions) problem("programs needs the process.native permission")

            if (problems.isNotEmpty()) throw ManifestException(problems)
            return Manifest(
                id!!, name!!, description.orEmpty(), version!!, author.orEmpty(), apiVersion!!, minApp, entry!!, icon,
                permissions, dependencies, enabled, hosts, exports, events, settings, navigation, locale, storage, settingsScreen, gameActions,
                programs,
            )
        }

        private fun names(value: Any?, field: String, pattern: Regex, problem: (String) -> Nothing?): List<String> {
            if (value == null) return emptyList()
            val list = value as? List<*> ?: return problem("$field must be a list").let { emptyList() }
            return list.mapNotNull { (it as? String)?.takeIf(pattern::matches) ?: problem("$field has an invalid name '$it'") }
        }

        private fun dependency(value: Any?, self: String?, problem: (String) -> Nothing?): Dependency? {
            val (id, range, optional) = when (value) {
                is String -> value.split('@', limit = 2).let { Triple(it[0], it.getOrElse(1) { "*" }, false) }
                is Map<*, *> -> Triple(value["id"] as? String, value["version"] as? String ?: "*", value["optional"] as? Boolean ?: false)
                else -> return problem("a dependency must be \"id@range\" or an object")
            }
            if (id == null || !ID.matches(id)) return problem("dependency has an invalid id '$id'")
            if (id == self) return problem("an add-on cannot depend on itself")
            val r = VersionRange.parse(range) ?: return problem("dependency $id has an invalid version range '$range'")
            return Dependency(id, r, optional)
        }

        private fun setting(value: Any?, problem: (String) -> Nothing?): SettingSpec? {
            val s = value as? Map<*, *> ?: return problem("each setting must be an object")
            val key = (s["key"] as? String)?.takeIf(KEY::matches) ?: return problem("setting key '${s["key"]}' is invalid")
            val type = (s["type"] as? String)?.takeIf { it in SETTING_TYPES } ?: return problem("setting $key needs a type: ${SETTING_TYPES.joinToString()}")
            val title = (s["title"] as? String)?.takeIf { it.isNotBlank() } ?: return problem("setting $key needs a title")
            (s.keys - setOf("key", "type", "title", "summary", "default", "options", "min", "max")).forEach { problem("unknown field '$it' in setting $key") }
            val options = (s["options"] as? List<*>).orEmpty().mapNotNull { o ->
                val m = o as? Map<*, *>
                val v = m?.get("value")
                val label = m?.get("label") as? String
                if (v == null || label == null || (v !is String && v !is Number)) problem("setting $key has an invalid option") else Option(Json.normalize(v)!!, label)
            }
            val default = Json.normalize(s["default"])
            val fits = when (type) {
                "text" -> default == null || default is String
                "toggle" -> default == null || default is Boolean
                "number" -> default == null || default is Number
                else -> options.isNotEmpty() && (default == null || options.any { it.value == default })
            }
            if (!fits) return problem("setting $key has a default or options that do not fit type $type")
            return SettingSpec(key, type, title, s["summary"] as? String, default, options, (s["min"] as? Number)?.toDouble(), (s["max"] as? Number)?.toDouble())
        }

        private fun nav(value: Any?, problem: (String) -> Nothing?): NavSpec? {
            val n = value as? Map<*, *> ?: return problem("each navigation entry must be an object")
            val id = (n["id"] as? String)?.takeIf(KEY::matches) ?: return problem("navigation id '${n["id"]}' is invalid")
            (n.keys - setOf("id", "title", "icon", "screen", "placement", "after")).forEach { problem("unknown field '$it' in navigation $id") }
            val title = (n["title"] as? String)?.takeIf { it.isNotBlank() } ?: return problem("navigation $id needs a title")
            val screen = (n["screen"] as? String)?.takeIf { PackagePaths.valid(it) && it.endsWith(".json") } ?: return problem("navigation $id needs a screen .json file")
            val placement = (n["placement"] as? String ?: "more").takeIf { it in PLACEMENTS } ?: return problem("navigation $id has placement other than ${PLACEMENTS.joinToString()}")
            return NavSpec(id, title, n["icon"] as? String, screen, placement, n["after"] as? String)
        }
    }
}

/** Paths inside a package: relative, ASCII, no `.` or `..` segments, at most 8 levels and 200 characters. */
object PackagePaths {
    private val SEGMENT = Regex("[A-Za-z0-9_@+-][A-Za-z0-9._@+-]{0,99}")

    fun valid(path: String): Boolean {
        if (path.isEmpty() || path.length > 200) return false
        val segments = path.split('/')
        return segments.size <= 8 && segments.all { it != "." && it != ".." && SEGMENT.matches(it) }
    }
}
