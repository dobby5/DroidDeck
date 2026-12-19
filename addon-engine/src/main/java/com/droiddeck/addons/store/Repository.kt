package com.droiddeck.addons.store

import com.droiddeck.addons.format.AddonApi
import com.droiddeck.addons.format.Json
import com.droiddeck.addons.format.Manifest
import com.droiddeck.addons.format.Version
import java.net.URI

class StoreException(message: String) : Exception(message)

/** Text in several languages, keyed by language tag, or one text for all. */
class LocalizedText(val values: Map<String, String>) {
    /** The text for the first of [languages] that has one, each with and then without its region, else any. */
    fun get(languages: List<String>): String {
        for (tag in languages.flatMap { listOf(it, it.replace('_', '-'), it.substringBefore('-').substringBefore('_')) }) {
            values[tag]?.let { return it }
        }
        return values[DEFAULT] ?: values["en"] ?: values.values.firstOrNull().orEmpty()
    }

    internal companion object {
        const val DEFAULT = ""
    }
}

/**
 * A repository: the `index.json` a user adds by its https URL. It lists add-ons, each with its releases, and pins every
 * release by SHA-256. Nothing in the app lists a repository; the user adds each one.
 *
 * ```json
 * { "format": 1, "name": "Example add-ons",
 *   "addons": [{ "id": "com.example.counter", "name": { "en": "Counter", "de": "Zähler" }, "description": "…",
 *                "author": "…", "categories": ["tools"], "homepage": "https://…",
 *                "releases": [{ "version": "1.1.0", "url": "counter-1.1.0.dlc", "sha256": "…", "size": 12345,
 *                               "apiVersion": 1, "minAppVersion": "0.8.0", "signer": "<key id>", "changelog": "…" }] }] }
 * ```
 */
class Repository(val url: String, val name: LocalizedText, val addons: List<Listing>) {
    class Listing(
        val id: String,
        val name: LocalizedText,
        val description: LocalizedText,
        val author: String,
        val categories: List<String>,
        val homepage: String?,
        val releases: List<Release>,
    )

    class Release(
        val version: Version,
        /** An absolute https URL; relative URLs in the index are resolved against the index's own. */
        val url: String,
        val sha256: String,
        val size: Long?,
        val apiVersion: Int,
        val minAppVersion: Version?,
        /** The key ID the index says signed the package. The package's own signature decides; this lets the store show it first. */
        val signer: String?,
        val changelog: LocalizedText,
    )

    companion object {
        const val FORMAT = 1
        const val MAX_INDEX_BYTES = 2L shl 20
        const val MAX_ADDONS = 1000
        const val MAX_RELEASES = 50
        private val SHA256 = Regex("[0-9a-f]{64}")
        private val CATEGORY = Regex("[a-z0-9][a-z0-9-]{0,31}")

        /** Reads the index served at [url]. Entries with problems are left out; the index as a whole must be sound. */
        fun parse(url: String, text: String): Repository {
            val base = https(url) ?: throw StoreException("a repository needs an https URL")
            val json = try {
                Json.parseObject(text)
            } catch (e: Exception) {
                throw StoreException("the index is not a JSON object: ${e.message}")
            }
            if ((json["format"] as? Number)?.toInt() != FORMAT) throw StoreException("the index has an unknown format")
            val entries = json["addons"] as? List<*> ?: throw StoreException("the index lists no add-ons")
            if (entries.size > MAX_ADDONS) throw StoreException("the index lists more than $MAX_ADDONS add-ons")
            val addons = entries.mapNotNull { listing(base, it) }.distinctBy { it.id }
            return Repository(base.toString(), text(json["name"]) ?: LocalizedText(mapOf(LocalizedText.DEFAULT to (base.host ?: url))), addons)
        }

        /** [url] as an absolute https URI, or null. */
        fun https(url: String, base: URI? = null): URI? = runCatching {
            val u = if (base != null) base.resolve(url.trim()) else URI(url.trim())
            u.takeIf { it.scheme.equals("https", ignoreCase = true) && !it.host.isNullOrEmpty() && it.userInfo == null }
        }.getOrNull()

        private fun listing(base: URI, raw: Any?): Listing? {
            val m = raw as? Map<*, *> ?: return null
            val id = (m["id"] as? String)?.takeIf { it.length in 2..64 && Manifest.ID.matches(it) } ?: return null
            val name = text(m["name"]) ?: return null
            val releases = (m["releases"] as? List<*>).orEmpty().take(MAX_RELEASES).mapNotNull { release(base, it) }
                .sortedByDescending { it.version }.distinctBy { it.version }
            if (releases.isEmpty()) return null
            val categories = (m["categories"] as? List<*>).orEmpty().mapNotNull { (it as? String)?.takeIf(CATEGORY::matches) }.distinct().take(8)
            val homepage = (m["homepage"] as? String)?.let { https(it, base)?.toString() }
            return Listing(id, name, text(m["description"]) ?: LocalizedText(emptyMap()), (m["author"] as? String).orEmpty().take(80), categories, homepage, releases)
        }

        private fun release(base: URI, raw: Any?): Release? {
            val m = raw as? Map<*, *> ?: return null
            val version = (m["version"] as? String)?.let(Version::parse) ?: return null
            val url = (m["url"] as? String)?.let { https(it, base) }?.toString() ?: return null
            val sha = (m["sha256"] as? String)?.lowercase()?.takeIf(SHA256::matches) ?: return null
            val size = (m["size"] as? Number)?.toLong()?.takeIf { it in 1..MAX_PACKAGE_BYTES }
            if (m["size"] != null && size == null) return null
            val api = (m["apiVersion"] as? Number)?.toInt() ?: AddonApi.VERSION
            val minApp = m["minAppVersion"]?.let { (it as? String)?.let(Version::parse) ?: return null }
            val signer = (m["signer"] as? String)?.lowercase()?.takeIf(SHA256::matches)
            return Release(version, url, sha, size, api, minApp, signer, text(m["changelog"]) ?: LocalizedText(emptyMap()))
        }

        private fun text(raw: Any?): LocalizedText? = when (raw) {
            is String -> raw.takeIf { it.isNotBlank() }?.let { LocalizedText(mapOf(LocalizedText.DEFAULT to it.take(MAX_TEXT))) }
            is Map<*, *> -> raw.entries.mapNotNull { (k, v) -> (k as? String)?.let { key -> (v as? String)?.let { key to it.take(MAX_TEXT) } } }
                .toMap().takeIf { it.isNotEmpty() }?.let(::LocalizedText)
            else -> null
        }

        private const val MAX_TEXT = 2000
        const val MAX_PACKAGE_BYTES = 256L shl 20
    }
}
