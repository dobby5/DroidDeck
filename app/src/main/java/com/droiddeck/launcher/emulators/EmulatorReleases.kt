package com.droiddeck.launcher.emulators

import com.droiddeck.launcher.core.Downloader
import org.json.JSONArray
import org.json.JSONObject

/** Where an emulator's builds come from, and the builds published there. */
object EmulatorReleases {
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
        val size: Long = 0L,
        val published: String = "",
        val prerelease: Boolean = false,
    ) {
        /** Tells two builds apart when a project reuses one tag, as continuous builds do. */
        val identity: String get() = "$version|${sha256 ?: published}"
    }

    fun source(o: JSONObject?): Source? {
        o ?: return null
        fun regex(key: String) = o.optString(key).takeIf { it.isNotEmpty() }?.let { Regex(it, RegexOption.IGNORE_CASE) }
        return Source(
            kind = o.optString("kind"),
            repo = o.optString("repo"),
            asset = regex("asset"),
            tag = regex("tag"),
            prerelease = o.optBoolean("prerelease", false),
            url = o.optString("url"),
            version = o.optString("version"),
            sha256 = o.optString("sha256").takeIf { it.length == 64 },
            index = o.optString("index"),
            pattern = regex("pattern"),
            api = o.optString("api").trimEnd('/'),
        ).takeIf { it.kind.isNotEmpty() }
    }

    fun github(repo: String, asset: String, prerelease: Boolean = false) =
        Source("github", repo = repo, asset = Regex(asset, RegexOption.IGNORE_CASE), prerelease = prerelease)

    private fun get(url: String): String? = Downloader.downloadString(url)

    fun latest(source: Source, fetch: (String) -> String? = ::get): Release? = versions(source, fetch).firstOrNull()

    /** Newest first. Empty when the source can't be read. */
    fun versions(source: Source, fetch: (String) -> String? = ::get): List<Release> = runCatching {
        when (source.kind) {
            "github" -> fetch("https://api.github.com/repos/${source.repo}/releases?per_page=30")?.let { parseReleases(it, source) }
            "forgejo" -> fetch("${source.api}/releases?limit=20")?.let { parseReleases(it, source) }
            "dolphin" -> fetch(source.url)?.let { listOfNotNull(parseDolphin(it)) }
            "listing" -> fetch(source.index)?.let { parseListing(it, source) }
            "url" -> listOf(Release(source.version, source.url, source.sha256))
            else -> null
        }
    }.getOrNull().orEmpty()

    internal fun parseReleases(body: String, source: Source): List<Release> {
        val arr = JSONArray(body)
        val out = ArrayList<Release>()
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            if (r.optBoolean("draft")) continue
            val pre = r.optBoolean("prerelease")
            if (pre && !source.prerelease) continue
            val tag = r.optString("tag_name")
            if (source.tag != null && !source.tag.containsMatchIn(tag)) continue
            val assets = r.optJSONArray("assets") ?: continue
            val asset = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { a -> source.asset?.containsMatchIn(a.optString("name")) ?: false } ?: continue
            val digest = asset.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.takeIf { it.length == 64 }
            out += Release(
                version = tag,
                url = asset.optString("browser_download_url"),
                sha256 = digest,
                size = asset.optLong("size", 0L),
                published = asset.optString("updated_at").ifEmpty { r.optString("published_at") },
                prerelease = pre,
            )
        }
        return out
    }

    internal fun parseDolphin(body: String): Release? {
        val o = JSONObject(body)
        val artifacts = o.optJSONArray("artifacts") ?: return null
        val url = (0 until artifacts.length()).map { artifacts.getJSONObject(it) }
            .firstOrNull { it.optString("system").equals("Android", ignoreCase = true) }?.optString("url") ?: return null
        return Release(o.optString("shortrev"), url, published = o.optString("date"))
    }

    internal fun parseListing(body: String, source: Source): List<Release> {
        val pattern = source.pattern ?: return emptyList()
        return pattern.findAll(body).map { it.groupValues[1] }.distinct()
            .sortedWith { a, b -> compare(b, a) }.take(15)
            .map { Release(it, source.url.replace("{version}", it)) }.toList()
    }

    private fun tokens(version: String): List<Any> {
        val v = version.trim().removePrefix("v").removePrefix("V").lowercase()
        return Regex("[0-9]+|[a-z]+").findAll(v).map { m -> m.value.toLongOrNull() ?: m.value }.toList()
    }

    /** Orders version strings by their numbers first, then by any letters after them ("2609b" after "2609"). */
    fun compare(a: String, b: String): Int {
        val x = tokens(a)
        val y = tokens(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrNull(i) ?: return -1
            val q = y.getOrNull(i) ?: return 1
            val c = when {
                p is Long && q is Long -> p.compareTo(q)
                p is Long -> 1
                q is Long -> -1
                else -> (p as String).compareTo(q as String)
            }
            if (c != 0) return c
        }
        return 0
    }

    /** True when [candidate] is a later build than [installed]. Versions without numbers can't be compared. */
    fun newer(candidate: String, installed: String?): Boolean {
        if (installed.isNullOrBlank()) return false
        val a = tokens(candidate).filterIsInstance<Long>()
        val b = tokens(installed).filterIsInstance<Long>()
        if (a.isEmpty() || b.isEmpty()) return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val p = a.getOrNull(i) ?: return false
            val q = b.getOrNull(i) ?: return true
            if (p != q) return p > q
        }
        return compare(candidate, installed) > 0
    }
}
