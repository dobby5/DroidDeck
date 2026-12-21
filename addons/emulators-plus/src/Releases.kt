// Where an emulator's builds come from, the builds published there, and how their versions compare.
import com.droiddeck.addon.app
import com.droiddeck.addon.await
import com.droiddeck.addon.obj

class Source(
    val kind: String,
    val repo: String = "",
    val asset: Regex? = null,
    val tag: Regex? = null,
    val prerelease: Boolean = false,
    val url: String = "",
    val version: String = "",
    val sha256: String? = null,
    val index: String = "",
    val pattern: Regex? = null,
    val api: String = "",
)

class Release(
    val version: String,
    val url: String,
    val sha256: String? = null,
    val size: Double = 0.0,
    val published: String = "",
    val prerelease: Boolean = false,
) {
    /** Tells two builds apart when a project reuses one tag, as continuous builds do. */
    val identity: String get() = "$version|${sha256 ?: published}"

    fun toJson(): dynamic =
        obj("version" to version, "url" to url, "sha256" to (sha256 ?: ""), "size" to size, "published" to published, "prerelease" to prerelease)

    companion object {
        fun of(o: dynamic): Release? {
            if (o == null || o.version == null || o.url == null) return null
            val sha = (o.sha256 as? String)?.takeIf { it.length == 64 }
            return Release(o.version as String, o.url as String, sha, (o.size as? Double) ?: 0.0, (o.published as? String).orEmpty(), o.prerelease == true)
        }
    }
}

object Releases {
    private const val GITHUB_SHAPE = """[{"tag_name":true,"draft":true,"prerelease":true,"published_at":true,"assets":[{"name":true,"browser_download_url":true,"digest":true,"size":true,"updated_at":true}]}]"""

    fun source(o: dynamic): Source? {
        if (o == null) return null
        fun text(key: String): String = (o[key] as? String).orEmpty()
        fun regex(key: String) = text(key).takeIf { it.isNotEmpty() }?.let { Regex(it, RegexOption.IGNORE_CASE) }
        val kind = text("kind").ifEmpty { return null }
        return Source(
            kind = kind,
            repo = text("repo"),
            asset = regex("asset"),
            tag = regex("tag"),
            prerelease = o.prerelease == true,
            url = text("url"),
            version = text("version"),
            sha256 = text("sha256").takeIf { it.length == 64 },
            index = text("index"),
            pattern = regex("pattern"),
            api = text("api").trimEnd('/'),
        )
    }

    /** Newest first. Empty when the source cannot be read. */
    suspend fun versions(source: Source): List<Release> = try {
        when (source.kind) {
            "github" -> json("https://api.github.com/repos/${source.repo}/releases?per_page=30").unsafeCast<Any?>()?.let { parseReleases(it, source) }
            "forgejo" -> json("${source.api}/releases?limit=20").unsafeCast<Any?>()?.let { parseReleases(it, source) }
            "dolphin" -> json(source.url, null).unsafeCast<Any?>()?.let { listOfNotNull(parseDolphin(it)) }
            "listing" -> text(source.index)?.let { parseListing(it, source) }
            "url" -> listOf(Release(source.version, source.url, source.sha256))
            else -> null
        }.orEmpty()
    } catch (e: Throwable) {
        app.log.warn("releases of ${source.repo.ifEmpty { source.url.ifEmpty { source.index } }}: ${message(e)}")
        emptyList()
    }

    suspend fun latest(source: Source): Release? = versions(source).firstOrNull()

    private suspend fun json(url: String, shape: String? = GITHUB_SHAPE): dynamic {
        val r = app.net.request(url, headers = mapOf("Accept" to "application/json"), json = shape?.let { JSON.parse<Any>(it) }).await()
        if (!r.ok) return null
        return if (shape != null) r.json else JSON.parse(r.body)
    }

    private suspend fun text(url: String): String? = app.net.request(url).await().takeIf { it.ok }?.body

    fun parseReleases(list: dynamic, source: Source): List<Release> {
        val out = ArrayList<Release>()
        val releases = list.unsafeCast<Array<dynamic>?>() ?: return out
        for (r in releases) {
            if (r == null || r.draft == true) continue
            val pre = r.prerelease == true
            if (pre && !source.prerelease) continue
            val tag = (r.tag_name as? String).orEmpty()
            if (source.tag != null && !source.tag.containsMatchIn(tag)) continue
            val assets = r.assets.unsafeCast<Array<dynamic>?>() ?: continue
            val asset = assets.firstOrNull { a -> source.asset?.containsMatchIn((a.name as? String).orEmpty()) ?: false } ?: continue
            val digest = (asset.digest as? String)?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.takeIf { it.length == 64 }
            out += Release(
                version = tag,
                url = (asset.browser_download_url as? String).orEmpty(),
                sha256 = digest,
                size = (asset.size as? Double) ?: 0.0,
                published = (asset.updated_at as? String)?.ifEmpty { null } ?: (r.published_at as? String).orEmpty(),
                prerelease = pre,
            )
        }
        return out
    }

    fun parseDolphin(o: dynamic): Release? {
        val artifacts = o?.artifacts.unsafeCast<Array<dynamic>?>() ?: return null
        val url = artifacts.firstOrNull { (it.system as? String).equals("Android", ignoreCase = true) }?.url as? String ?: return null
        return Release((o.shortrev as? String).orEmpty(), url, published = (o.date as? String).orEmpty())
    }

    fun parseListing(body: String, source: Source): List<Release> {
        val pattern = source.pattern ?: return emptyList()
        return pattern.findAll(body).map { it.groupValues[1] }.distinct().toList()
            .sortedWith { a, b -> compare(b, a) }.take(15)
            .map { Release(it, source.url.replace("{version}", it)) }
    }

    private val TOKEN = Regex("[0-9]+|[a-z]+")

    private fun tokens(version: String): List<Any> {
        val v = version.trim().removePrefix("v").removePrefix("V").lowercase()
        return TOKEN.findAll(v).map { m -> m.value.toDoubleOrNull() ?: m.value }.toList()
    }

    /** Orders version strings by their numbers first, then by any letters after them ("2609b" after "2609"). */
    fun compare(a: String, b: String): Int {
        val x = tokens(a)
        val y = tokens(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrNull(i) ?: return -1
            val q = y.getOrNull(i) ?: return 1
            val c = when {
                p is Double && q is Double -> p.compareTo(q)
                p is Double -> 1
                q is Double -> -1
                else -> (p as String).compareTo(q as String)
            }
            if (c != 0) return c
        }
        return 0
    }

    /** True when [candidate] is a later build than [installed]. Versions without numbers cannot be compared. */
    fun newer(candidate: String, installed: String?): Boolean {
        if (installed.isNullOrBlank()) return false
        val a = tokens(candidate).filterIsInstance<Double>()
        val b = tokens(installed).filterIsInstance<Double>()
        if (a.isEmpty() || b.isEmpty()) return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val p = a.getOrNull(i) ?: return false
            val q = b.getOrNull(i) ?: return true
            if (p != q) return p > q
        }
        return compare(candidate, installed) > 0
    }
}
