// Android ports of PC games, read from the catalogs Recompa and Decomp Buddy publish for their own apps. The add-on keeps
// no list of its own: entries are merged by GitHub repo with Recompa first, since it names the package, signer and data
// folder of each APK.
import com.droiddeck.addon.keys
import com.droiddeck.addon.obj
import kotlin.math.max

data class Feed(val id: String, val name: String, val url: String, val site: String)

/** A package and signer a fork published under before its author changed keys. */
data class FormerLine(val pkg: String?, val signer: String?)

/**
 * An APK one fork of a port published, picked for this device's CPU when the release has several. [knownTags] maps the
 * sha256 of every APK or zip the fork ever released to its tag, so an install the add-on did not make can be placed.
 */
data class Apk(
    val repo: String,
    val label: String?,
    val url: String,
    val fileName: String,
    val size: Double,
    val sha256: String?,
    val tag: String,
    val published: String,
    val pkg: String?,
    val signers: List<String>,
    /** A Java regular expression the host matches APK names in a release ZIP against. */
    val zipEntry: String?,
    val beta: Boolean,
    val dualScreen: Boolean,
    val downloads: Double,
    val rating: Double,
    val entryPath: String?,
    val entrySha256: String?,
    val knownTags: Map<String, String>,
    val tags: List<String>,
    val formerLines: List<FormerLine>,
)

enum class Delivery(val wire: String) { SHARED_FOLDER("shared_folder"), IN_APP_PICKER("in_app_picker") }

/** Where a need's path came from: the catalog's own field, a path in its instructions, or Decomp Buddy's plan. */
enum class PathSource(val wire: String) { CATALOG("catalog"), INSTRUCTIONS("instructions"), DECOMP_BUDDY("decomp_buddy") }

/**
 * What a port needs from the PC game and where it reads it: a folder on shared storage ([path], relative to the storage
 * root), or anywhere the player points the port's own file picker at. [fileName] is the one file it asks for, when it
 * needs only that; [names] are the files and folders its instructions mention; [hint] is another catalog's words for it.
 */
data class DataNeed(
    val id: String,
    val label: String,
    val instructions: String,
    val delivery: Delivery,
    val path: String?,
    val fileName: String?,
    val zipOk: Boolean,
    val pathSource: PathSource,
    val wantsZip: Boolean,
    val names: List<String>,
    /** The build of the PC game it needs when that is not the Windows one: `macos` or `linux`. */
    val os: String?,
    val hint: String,
)

data class Port(
    val id: String,
    val name: String,
    val game: String,
    val aliases: List<String>,
    val origin: String,
    val type: String,
    val description: String,
    val cover: String?,
    val screenshots: List<String>,
    val apks: List<Apk>,
    val needs: List<DataNeed>,
    val abis: List<String>,
    val minSdk: Double,
    val vulkan: Boolean,
    val steamAppIds: List<String>,
    val sources: List<String>,
    val downloads: Double,
    val added: String,
    val homepage: String,
)

data class PlanFile(val label: String, val description: String, val fileName: String?, val how: String?, val pushTo: String?)

data class AndroidPlan(val title: String?, val asset: String, val tag: String?, val sha256: String?, val pkg: String?, val files: List<PlanFile>)

object Catalog {
    val RECOMPA = Feed("recompa", "Recompa", "https://recompa.app/index.json", "https://recompa.app")
    val DECOMP_BUDDY = Feed("decomp-buddy", "Decomp Buddy", "https://tanookistudios.com/decomp-buddy/catalog.json", "https://decompbuddy.com")
    val DECOMP_BUDDY_PLANS =
        Feed("decomp-buddy-plans", "Decomp Buddy", "https://tanookistudios.com/decomp-buddy/plans.json", "https://decompbuddy.com")
    val FEEDS = listOf(RECOMPA, DECOMP_BUDDY)

    fun repos(p: Port): List<String> = p.apks.map { it.repo }.distinct()
    fun packages(p: Port): List<String> = p.apks.mapNotNull { a -> a.pkg?.takeIf { it != "" } }.distinct()
    fun titles(p: Port): List<String> = (listOf(p.game, p.name) + p.aliases).filter { it.trim() != "" }.distinct()
    fun updated(p: Port): String = p.apks.fold("") { m, a -> if (a.published > m) a.published else m }
    fun needText(n: DataNeed): String = listOf(n.label, n.instructions, n.hint).joinToString("\n")

    private val PC_ORIGINS = listOf("pc", "dos", "mac")
    private val DB_PC = listOf("PC (Windows)", "IBM PC (MS-DOS)", "Mac")

    // What each feed is read for, so the host keeps only these parts of documents of 10 MB and more.
    private const val T = true
    private val ASSET = mapOf("url" to T, "name" to T, "size" to T, "sha256" to T, "abis" to T, "entry" to mapOf("path" to T, "sha256" to T))
    private val HISTORY = mapOf(
        "tag" to T,
        "asset" to mapOf("sha256" to T, "entry" to mapOf("sha256" to T)),
        "variants" to listOf(mapOf("sha256" to T, "entry" to mapOf("sha256" to T))),
    )
    private val RELEASE = mapOf("tag" to T, "published_at" to T, "prerelease" to T, "asset" to ASSET, "variants" to listOf(ASSET))
    val RECOMPA_SHAPE: Any = mapOf(
        "ports" to listOf(mapOf(
            "\$if" to mapOf("original_platform" to PC_ORIGINS),
            "id" to T, "name" to T, "game" to T, "aliases" to T, "original_platform" to T, "type" to T, "description" to T,
            "art" to mapOf("cover" to T, "screenshots" to T),
            "assets" to listOf(mapOf(
                "id" to T, "label" to T, "instructions_md" to T, "delivery" to mapOf("mode" to T, "path" to T, "filename" to T), "zip_ok" to T,
            )),
            "requirements" to mapOf("abi" to T, "min_sdk" to T, "vulkan" to T), "downloads" to T, "added_at" to T, "upstream" to T,
            "forks" to listOf(mapOf(
                "repo" to T, "name" to T, "package" to T, "signer_sha256" to T, "signers" to listOf(mapOf("decision" to T, "sha256" to T)),
                "zip_entry" to T, "asset_pattern" to T, "channel" to T, "dual_screen" to T, "downloads" to T, "rating" to mapOf("avg" to T),
                "release" to RELEASE, "history" to listOf(HISTORY),
                "former_lines" to listOf(mapOf("package" to T, "signer_sha256" to T, "release" to HISTORY, "history" to listOf(HISTORY))),
            )),
        )),
    )
    val DECOMP_BUDDY_SHAPE: Any = mapOf(
        "games" to listOf(mapOf(
            "\$if" to mapOf("console" to DB_PC, "removedByRequest" to listOf(false, null)),
            "id" to T, "slug" to T, "console" to T, "removedByRequest" to T, "repo" to T, "latestVersion" to T, "updatedAt" to T,
            "downloads" to T, "title" to T, "aka" to T, "description" to T, "boxartUrl" to T, "iconUrl" to T, "listedAt" to T, "repoUrl" to T,
        )),
    )
    val PLANS_SHAPE: Any = mapOf(
        "plans" to mapOf(
            "*" to mapOf(
                "targets" to mapOf(
                    "android" to mapOf(
                        "games" to listOf(mapOf(
                            "game_title" to T,
                            "build" to mapOf(
                                "method" to T, "release_asset" to T, "release_tag" to T, "package_id" to T, "scanned" to mapOf("sha256" to T),
                            ),
                            "game_files" to listOf(mapOf(
                                "label" to T, "description" to T, "expected_filename" to T, "how_provided" to T, "push_to" to T,
                            )),
                        )),
                    ),
                ),
            ),
        ),
    )

    private val STEAM_APP = Regex(
        "store\\.steampowered\\.com/app/(\\d{2,8})|\\bsteam\\b[^.\\n]{0,40}?\\bapp(?:id)?[ :#]*(\\d{2,8})",
        RegexOption.IGNORE_CASE,
    )

    fun steamIdsIn(s: String): List<String> =
        STEAM_APP.findAll(s).mapNotNull { m -> m.groupValues[1].ifEmpty { m.groupValues[2] }.ifEmpty { null } }.distinct().toList()

    private fun releaseAssets(release: dynamic): List<dynamic> {
        val asset = record(release.asset)
        val out = ArrayList<dynamic>()
        if (asset != null) out.add(asset)
        out.addAll(records(release.variants))
        return out
    }

    /** The release's APK for this device: the one whose CPUs come first in [device], else one with no native code, else the first. */
    fun pickAsset(release: dynamic, device: List<String>): dynamic {
        val all = releaseAssets(release)
        fun rank(a: dynamic): Int {
            if (!isArray(a.abis)) return device.size
            val abis = strings(a.abis)
            if (abis.isEmpty()) return device.size
            return abis.map { device.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: Int.MAX_VALUE
        }
        var best: dynamic = null
        var bestRank = Int.MAX_VALUE
        for (a in all) {
            val r = rank(a)
            if (best == null || r < bestRank) {
                best = a
                bestRank = r
            }
        }
        return if (best != null && bestRank != Int.MAX_VALUE) best else all.firstOrNull()
    }

    private val PATH_IN_TEXT = Regex(
        "((?:/sdcard|/storage/emulated/0)/[^`\\s,;)*]+|\\bAndroid/(?:data|media|obb)/[a-z]\\w*(?:\\.\\w+)+(?:/[^`\\s,;)*]*)?)",
        RegexOption.IGNORE_CASE,
    )
    private val DEVICE_ROOT = Regex("^(?:/sdcard|/storage/emulated/0)/")
    private val WANTS_ZIP = Regex(
        "make a `?\\.?zip|compress (?:it |them |the [\\w ]+ )?(?:in)?to an? [`\\s]*\\.?zip|zipped|as an? [`\\s]*\\.?zip|a `?\\.?zip`? with|zip (?:it|the folder)",
        RegexOption.IGNORE_CASE,
    )
    private val NAMED = Regex("`([^`/\\\\]{2,48})`")
    private val FILE_LIKE = Regex("^[\\w .'&+-]+$")

    /** A catalog folder as a plain relative path under the storage root: no "..", "." or empty parts, nothing absolute. */
    fun safePath(path: String?): String? {
        if (path == null) return null
        val t = path.trim()
        if (t.startsWith("/")) return null
        val p = trimChars(t, "/")
        if (p == "") return null
        return if (p.split("/").all { it != "" && it != "." && it != ".." && '\\' !in it }) p else null
    }

    fun trimChars(s: String, chars: String): String {
        var a = 0
        var b = s.length
        while (a < b && chars.indexOf(s[a]) >= 0) a++
        while (b > a && chars.indexOf(s[b - 1]) >= 0) b--
        return s.substring(a, b)
    }

    /** A folder written in the instructions, as a path under the storage root, when there is exactly one. */
    fun pathInText(s: String): String? {
        val found = ArrayList<String>()
        for (m in PATH_IN_TEXT.findAll(s)) {
            val p = safePath(trimChars(m.value.replace(DEVICE_ROOT, ""), "/."))
            if (p != null && p !in found) found += p
        }
        return if (found.size == 1) found[0] else null
    }

    fun wantsZip(s: String): Boolean = WANTS_ZIP.containsMatchIn(s)

    private val WINDOWS_NEEDED = Regex("\\b(?:for|the|your)\\s+(?:\\*\\*)?windows\\b|\\bwindows\\s+(?:version|build|copy)\\b", RegexOption.IGNORE_CASE)
    private val OS_NEEDED =
        Regex("\\b(?:for|the|your)\\s+(?:\\*\\*)?(macos|mac|linux)\\b|\\b(macos|linux)\\s+(?:version|build|copy)\\b", RegexOption.IGNORE_CASE)

    /** The build of the PC game a port needs when it is not the Windows one: "macos" or "linux". */
    fun osIn(s: String): String? {
        val m = OS_NEEDED.find(s) ?: return null
        val os = m.groupValues[1].ifEmpty { m.groupValues[2] }.lowercase()
        return if (os == "mac") "macos" else os
    }

    /** The files and folders the instructions name in code spans; the page keeps only the ones a copy really has. */
    fun namesIn(s: String): List<String> {
        val out = ArrayList<String>()
        for (m in NAMED.findAll(s)) {
            val name = m.groupValues[1].trim()
            if (FILE_LIKE.containsMatchIn(name) && "  " !in name && name.split(" ").size <= 3 && !name.startsWith(".") && name !in out) out += name
        }
        return out
    }

    fun withPath(n: DataNeed, path: String, source: PathSource, hint: String = n.hint): DataNeed =
        n.copy(path = path, pathSource = source, hint = hint, os = osWith(n, hint))

    fun withHint(n: DataNeed, hint: String): DataNeed = n.copy(hint = hint, os = osWith(n, hint))

    // A build this catalog names, Windows included, outranks the other catalog's.
    private fun osWith(n: DataNeed, hint: String): String? =
        n.os ?: if (WINDOWS_NEEDED.containsMatchIn(n.label + "\n" + n.instructions)) null else osIn(hint)

    // TEMPORARY: CyPort upstream (K1rAQu/CyPort-Android) runs only the GOG release of Cyberpunk 2077 for Mac. This fork adds
    // the Steam release (upstream PR K1rAQu/CyPort-Android#29). Remove the override and its test once upstream publishes a
    // release with that change. The fork has its own key, so an install of upstream's CyPort must be uninstalled first.
    private val CYPORT_STEAM_FORK = Apk(
        repo = "xXJSONDeruloXx/cyport-android", label = "CyPort-Android (GOG and Steam)",
        url = "https://github.com/xXJSONDeruloXx/cyport-android/releases/download/v0.1.299-steam/CyPort-Android-0.1.299.apk",
        fileName = "CyPort-Android-0.1.299.apk", size = 4641237.0,
        sha256 = "9ed6317feb58c684ff33b417852186f0445e60ab574f446cae8e05031cfe23c0",
        tag = "v0.1.299-steam", published = "2026-12-09T16:14:42Z", pkg = "com.cyport.android",
        signers = listOf("70af0bac9fc325d88d3f7021b4c2722d08c520a0e5383b5994a481314f6b3ea9"),
        zipEntry = null, beta = false, dualScreen = false, downloads = 0.0, rating = 0.0, entryPath = null, entrySha256 = null,
        knownTags = emptyMap(), tags = emptyList(),
        formerLines = listOf(FormerLine("com.cyport.android", "e78570dbbb2ea64edaf784d258ea8ae52072dbe53e64f53d13229b7df271f3bd")),
    )

    fun withForkOverrides(ports: List<Port>): List<Port> = ports.map { if (it.id == "cyport") it.copy(apks = listOf(CYPORT_STEAM_FORK)) else it }

    // The one store whose build a port accepts, when its instructions say so ("the GOG release", "Steam version only").
    private val STORE_ONLY = Regex(
        "\\b(gog|steam)\\s+(?:(?:mac|macos|linux|windows|pc)\\s+)?(?:release|version|build|copy)\\b|\\((gog|steam)\\)",
        RegexOption.IGNORE_CASE,
    )
    // Ports whose fork override runs every store's build, whatever the catalog text says about upstream's.
    private val ANY_STORE = listOf("cyport")
    private val EITHER_STORE = Regex(
        "\\b(?:steam(?:\\s+(?:version|release|build|copy))?\\s*(?:or|/|and)\\s*(?:the\\s+)?gog|gog(?:\\s+(?:version|release|build|copy))?\\s*(?:or|/|and)\\s*(?:the\\s+)?steam)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** `gog` or `steam` when the port runs only that store's build of the game. */
    fun storeOnly(port: Port, need: DataNeed?): String? {
        if (port.id in ANY_STORE || need == null) return null
        val s = needText(need)
        val names = STORE_ONLY.findAll(s).map { it.groupValues[1].ifEmpty { it.groupValues[2] }.lowercase() }.distinct().toList()
        if (EITHER_STORE.containsMatchIn(s)) return null
        return if (names.size == 1) (if (names[0] == "gog") "gog" else "steam") else null
    }

    private fun allReleases(fork: dynamic): List<dynamic> {
        val out = ArrayList<dynamic>()
        val release = record(fork.release)
        if (release != null) out.add(release)
        out.addAll(records(fork.history))
        for (line in records(fork.former_lines)) {
            val r = record(line.release)
            if (r != null) out.add(r)
            out.addAll(records(line.history))
        }
        return out
    }

    private fun knownTags(fork: dynamic): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (release in allReleases(fork)) {
            val tag = text(release, "tag")
            if (tag.trim() == "") continue
            for (a in releaseAssets(release)) {
                val sha = str(a, "sha256")?.lowercase()
                if (sha != null && sha !in out) out[sha] = tag
                val entry = str(record(a.entry), "sha256")?.lowercase()
                if (entry != null && entry !in out) out[entry] = tag
            }
        }
        return out
    }

    fun fromRecompa(root: dynamic, device: List<String>): List<Port> = fromRecompaPorts(records(at(root, "ports")), device)

    fun fromRecompaPorts(ports: List<dynamic>, device: List<String>): List<Port> {
        val out = ArrayList<Port>()
        for (p in ports) {
            val origin = text(p, "original_platform")
            if (origin !in PC_ORIGINS) continue
            val apks = ArrayList<Apk>()
            for (f in records(p.forks)) {
                val release = record(f.release)
                if (release == null) continue
                val asset = pickAsset(release, device)
                val url = str(asset, "url")
                val repo = str(f, "repo")
                if (asset == null || url == null || repo == null) continue
                val accepted = records(f.signers).filter { (str(it, "decision") ?: "accept") == "accept" }.map { str(it, "sha256") }
                val signers = (listOf(str(f, "signer_sha256")) + accepted).filterNotNull().map { it.lowercase() }.distinct()
                val entry = record(asset.entry)
                apks += Apk(
                    repo = repo, label = str(f, "name"), url = url, fileName = str(asset, "name") ?: url.substring(url.lastIndexOf("/") + 1),
                    size = num(asset, "size"), sha256 = str(asset, "sha256")?.lowercase(), tag = text(release, "tag"),
                    published = text(release, "published_at"), pkg = str(f, "package"), signers = signers,
                    zipEntry = str(f, "zip_entry") ?: if (url.lowercase().endsWith(".zip")) str(f, "asset_pattern") else null,
                    beta = text(f, "channel") == "beta" || bool(release, "prerelease"), dualScreen = bool(f, "dual_screen"),
                    downloads = num(f, "downloads"), rating = num(record(f.rating), "avg"),
                    entryPath = str(entry, "path"), entrySha256 = str(entry, "sha256")?.lowercase(),
                    knownTags = knownTags(f), tags = allReleases(f).map { text(it, "tag") }.filter { it.trim() != "" }.distinct(),
                    formerLines = records(f.former_lines).map { FormerLine(str(it, "package"), str(it, "signer_sha256")?.lowercase()) },
                )
            }
            if (apks.isEmpty()) continue
            val needs = records(p.assets).map { a ->
                val d = record(a.delivery)
                val instructions = text(a, "instructions_md").trim()
                val all = text(a, "label") + "\n" + instructions
                val catalogPath = safePath(str(d, "path"))
                val textPath = if (catalogPath == null) pathInText(all) else null
                DataNeed(
                    id = text(a, "id"), label = text(a, "label"), instructions = instructions,
                    delivery = if (text(d, "mode") == "shared_folder") Delivery.SHARED_FOLDER else Delivery.IN_APP_PICKER,
                    path = catalogPath ?: textPath, fileName = safePath(str(d, "filename")),
                    // Recompa reads a missing zip_ok as true.
                    zipOk = bool(a, "zip_ok", true),
                    pathSource = if (catalogPath == null && textPath != null) PathSource.INSTRUCTIONS else PathSource.CATALOG,
                    wantsZip = wantsZip(all), names = namesIn(all), os = osIn(all), hint = "",
                )
            }
            val req = record(p.requirements)
            val art = record(p.art)
            out += Port(
                id = text(p, "id"), name = text(p, "name"), game = text(p, "game"), aliases = strings(p.aliases), origin = origin,
                type = text(p, "type"), description = text(p, "description"), cover = str(art, "cover"), screenshots = strings(at(art, "screenshots")),
                apks = apks, needs = needs, abis = strings(at(req, "abi")), minSdk = num(req, "min_sdk"), vulkan = bool(req, "vulkan"),
                steamAppIds = steamIdsIn(needs.joinToString("\n") { it.label + "\n" + it.instructions }), sources = listOf(RECOMPA.id),
                downloads = num(p, "downloads"), added = text(p, "added_at"), homepage = str(p, "upstream") ?: ("https://github.com/" + apks[0].repo),
            )
        }
        return out
    }

    /** Each repo's ready-made Android release from Decomp Buddy's plans, keyed by its ID in lower case. */
    fun androidPlans(root: dynamic): Map<String, AndroidPlan> {
        val out = LinkedHashMap<String, AndroidPlan>()
        val plans = record(at(root, "plans"))
        if (plans == null) return out
        for (key in keys(plans)) androidPlan(plans[key])?.let { out[key.lowercase()] = it }
        return out
    }

    /** The plan's first Android build that installs a released APK, or null. */
    fun androidPlan(plan: dynamic): AndroidPlan? {
        for (g in records(at(plan, "targets", "android", "games"))) {
            val build = record(g.build)
            val asset = str(build, "release_asset")
            if (str(build, "method") != "release" || asset == null || !asset.lowercase().endsWith(".apk")) continue
            return AndroidPlan(
                title = str(g, "game_title"), asset = asset, tag = str(build, "release_tag"),
                sha256 = str(record(at(build, "scanned")), "sha256")?.lowercase(), pkg = str(build, "package_id"),
                files = records(g.game_files).map { f ->
                    PlanFile(str(f, "label") ?: "", str(f, "description") ?: "", str(f, "expected_filename"), str(f, "how_provided"), str(f, "push_to"))
                },
            )
        }
        return null
    }

    private fun encode(s: String): String = js("encodeURIComponent")(s).unsafeCast<String>()

    fun fromDecompBuddy(root: dynamic, plans: Map<String, AndroidPlan>): List<Port> = fromDecompBuddyGames(records(at(root, "games")), plans)

    fun fromDecompBuddyGames(games: List<dynamic>, plans: Map<String, AndroidPlan>): List<Port> {
        val out = ArrayList<Port>()
        for (g in games) {
            val console = text(g, "console")
            if (console !in DB_PC || bool(g, "removedByRequest")) continue
            val id = text(g, "id")
            val plan = plans[id.lowercase()]
            val repo = str(g, "repo")
            if (plan == null || repo == null) continue
            val tag = plan.tag ?: str(g, "latestVersion")
            val release = if (tag != null) "download/" + encode(tag) else "latest/download"
            val apk = Apk(
                repo = repo, label = null, url = "https://github.com/$repo/releases/$release/${encode(plan.asset)}", fileName = plan.asset, size = 0.0,
                sha256 = plan.sha256, tag = tag ?: "", published = text(g, "updatedAt"), pkg = plan.pkg, signers = emptyList(), zipEntry = null,
                beta = false, dualScreen = false, downloads = num(g, "downloads"), rating = 0.0, entryPath = null, entrySha256 = null,
                knownTags = emptyMap(), tags = emptyList(), formerLines = emptyList(),
            )
            val needs = plan.files.mapIndexed { i, f ->
                val pushed = if (f.pushTo != null && !f.pushTo.startsWith("/")) safePath(f.pushTo) else null
                val path = if (pushed != null && pushed.lowercase() != "download") pushed else null
                val file = safePath(f.fileName)
                DataNeed(
                    id = "db$i", label = f.label, instructions = f.description,
                    delivery = if (f.how == "folder" || (path != null && f.how != "in_app_picker")) Delivery.SHARED_FOLDER else Delivery.IN_APP_PICKER,
                    path = path ?: pathInText(f.label + "\n" + f.description), fileName = if (file != null && '.' in file) file else null, zipOk = true,
                    pathSource = if (path != null) PathSource.DECOMP_BUDDY else PathSource.INSTRUCTIONS,
                    wantsZip = wantsZip(f.description), names = namesIn(f.description), os = osIn(f.label + "\n" + f.description), hint = "",
                )
            }
            val title = text(g, "title")
            val cut = title.indexOf(" (")
            out += Port(
                id = "db:" + (str(g, "slug") ?: id), name = title, game = plan.title ?: (if (cut >= 0) title.substring(0, cut) else title).trim(),
                aliases = strings(g.aka), origin = if ("DOS" in console) "dos" else if (console == "Mac") "mac" else "pc", type = "port",
                description = text(g, "description"), cover = str(g, "boxartUrl") ?: str(g, "iconUrl"), screenshots = emptyList(),
                apks = listOf(apk), needs = needs, abis = emptyList(), minSdk = 0.0, vulkan = false,
                steamAppIds = steamIdsIn(needs.joinToString("\n") { it.label + "\n" + it.instructions }), sources = listOf(DECOMP_BUDDY.id),
                downloads = num(g, "downloads"), added = text(g, "listedAt"), homepage = str(g, "repoUrl") ?: "https://github.com/$repo",
            )
        }
        return out
    }

    /**
     * Recompa wins every field it sets. A Decomp Buddy entry for a repo Recompa already lists only adds its titles, its name
     * as a source and a folder for a need that names none; one Recompa lacks is listed as it is.
     */
    fun merge(recompa: List<Port>, buddy: List<Port>): List<Port> = Merger(recompa).apply { buddy.forEach(::add) }.ports

    /** [merge] one Decomp Buddy entry at a time, so a caller can pause between them. */
    class Merger(recompa: List<Port>) {
        private val byRepo = HashMap<String, Int>()
        private val out = ArrayList<Port>()
        val ports: List<Port> get() = out

        init {
            for (p in recompa) {
                for (r in repos(p)) if (r.lowercase() !in byRepo) byRepo[r.lowercase()] = out.size
                out += p
            }
        }

        fun add(p: Port) {
            val hit = repos(p).firstNotNullOfOrNull { byRepo[it.lowercase()] }
            if (hit == null) {
                for (r in repos(p)) byRepo[r.lowercase()] = out.size
                out += p
                return
            }
            val have = out[hit]
            if (DECOMP_BUDDY.id in have.sources) return
            // Decomp Buddy's titles are English; Recompa's are sometimes not ("Diablo y Hellfire"), so both are matched.
            val theirPaths = p.needs.filter { it.path != null && it.pathSource == PathSource.DECOMP_BUDDY }.mapNotNull { it.path }.distinct()
            val open = have.needs.filter { it.path == null }
            val hint = if (p.needs.size == 1) p.needs[0].label + "\n" + p.needs[0].instructions else ""
            val needs = have.needs.map { n ->
                val pairPath = open.size == 1 && theirPaths.size == 1 && n === open[0]
                val pairHint = hint != "" && have.needs.size == 1
                when {
                    pairPath -> withPath(n, theirPaths[0], PathSource.DECOMP_BUDDY, if (pairHint) hint else n.hint)
                    pairHint -> withHint(n, hint)
                    else -> n
                }
            }
            val cut = p.name.indexOf(" (")
            out[hit] = have.copy(
                sources = have.sources + DECOMP_BUDDY.id, downloads = max(have.downloads, p.downloads),
                aliases = (have.aliases + p.game + (if (cut >= 0) p.name.substring(0, cut) else p.name).trim()).filter { it.trim() != "" }.distinct(),
                needs = needs, steamAppIds = have.steamAppIds.ifEmpty { p.steamAppIds },
            )
        }
    }

    /** [p] as the JSON the add-on keeps its merged catalog in between starts. */
    fun store(p: Port): dynamic = obj(
        "id" to p.id, "name" to p.name, "game" to p.game, "aliases" to p.aliases, "origin" to p.origin, "type" to p.type,
        "description" to p.description, "cover" to p.cover, "screenshots" to p.screenshots, "apks" to p.apks.map { storeApk(it) },
        "needs" to p.needs.map { storeNeed(it) }, "abis" to p.abis, "minSdk" to p.minSdk, "vulkan" to p.vulkan,
        "steamAppIds" to p.steamAppIds, "sources" to p.sources, "downloads" to p.downloads, "added" to p.added, "homepage" to p.homepage,
    )

    private fun storeApk(a: Apk): dynamic = obj(
        "repo" to a.repo, "label" to a.label, "url" to a.url, "fileName" to a.fileName, "size" to a.size, "sha256" to a.sha256,
        "tag" to a.tag, "published" to a.published, "pkg" to a.pkg, "signers" to a.signers, "zipEntry" to a.zipEntry, "beta" to a.beta,
        "dualScreen" to a.dualScreen, "downloads" to a.downloads, "rating" to a.rating, "entryPath" to a.entryPath,
        "entrySha256" to a.entrySha256, "knownTags" to a.knownTags, "tags" to a.tags,
        "formerLines" to a.formerLines.map { obj("pkg" to it.pkg, "signer" to it.signer) },
    )

    private fun storeNeed(n: DataNeed): dynamic = obj(
        "id" to n.id, "label" to n.label, "instructions" to n.instructions, "delivery" to n.delivery.wire, "path" to n.path,
        "fileName" to n.fileName, "zipOk" to n.zipOk, "pathSource" to n.pathSource.wire, "wantsZip" to n.wantsZip, "names" to n.names,
        "os" to n.os, "hint" to n.hint,
    )

    /** The ports [store] wrote. */
    fun restore(v: dynamic): List<Port> = restorePorts(records(v))

    fun restorePorts(stored: List<dynamic>): List<Port> = stored.map { o ->
        Port(
            id = text(o, "id"), name = text(o, "name"), game = text(o, "game"), aliases = strings(o.aliases), origin = text(o, "origin"),
            type = text(o, "type"), description = text(o, "description"), cover = str(o, "cover"), screenshots = strings(o.screenshots),
            apks = records(o.apks).map { restoreApk(it) }, needs = records(o.needs).map { restoreNeed(it) }, abis = strings(o.abis),
            minSdk = num(o, "minSdk"), vulkan = bool(o, "vulkan"), steamAppIds = strings(o.steamAppIds), sources = strings(o.sources),
            downloads = num(o, "downloads"), added = text(o, "added"), homepage = text(o, "homepage"),
        )
    }

    private fun restoreApk(o: dynamic): Apk = Apk(
        repo = text(o, "repo"), label = str(o, "label"), url = text(o, "url"), fileName = text(o, "fileName"), size = num(o, "size"),
        sha256 = str(o, "sha256"), tag = text(o, "tag"), published = text(o, "published"), pkg = str(o, "pkg"), signers = strings(o.signers),
        zipEntry = str(o, "zipEntry"), beta = bool(o, "beta"), dualScreen = bool(o, "dualScreen"), downloads = num(o, "downloads"),
        rating = num(o, "rating"), entryPath = str(o, "entryPath"), entrySha256 = str(o, "entrySha256"), knownTags = stringMap(o.knownTags),
        tags = strings(o.tags), formerLines = records(o.formerLines).map { FormerLine(str(it, "pkg"), str(it, "signer")) },
    )

    private fun restoreNeed(o: dynamic): DataNeed = DataNeed(
        id = text(o, "id"), label = text(o, "label"), instructions = text(o, "instructions"),
        delivery = Delivery.entries.firstOrNull { it.wire == text(o, "delivery") } ?: Delivery.IN_APP_PICKER, path = str(o, "path"),
        fileName = str(o, "fileName"), zipOk = bool(o, "zipOk", true),
        pathSource = PathSource.entries.firstOrNull { it.wire == text(o, "pathSource") } ?: PathSource.CATALOG, wantsZip = bool(o, "wantsZip"),
        names = strings(o.names), os = str(o, "os"), hint = text(o, "hint"),
    )
}
