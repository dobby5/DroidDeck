package com.droiddeck.launcher.addons

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.droiddeck.addons.format.Json
import com.droiddeck.addons.format.Origin
import com.droiddeck.addons.format.Version
import com.droiddeck.addons.install.InstallException
import com.droiddeck.addons.install.Installation
import com.droiddeck.addons.store.Fetcher
import com.droiddeck.addons.store.HttpsFetcher
import com.droiddeck.addons.store.Offer
import com.droiddeck.addons.store.Repository
import com.droiddeck.addons.store.Store
import com.droiddeck.launcher.BuildConfig
import com.droiddeck.launcher.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The repositories the user added and what they offer. The app ships none: every offer comes from an index the user
 * added by its https address. A package from a repository is installed like an imported file, signature checks included.
 */
internal object AddonStore {
    private const val TAG = "AddonStore"
    private const val FILE = "repositories.json"
    private const val STALE_MS = 6L * 60 * 60 * 1000
    private const val PROGRESS_STEP = 256L shl 10

    class Source(val url: String, val repository: Repository?, val checkedAt: Long, val error: String?)

    var sources by mutableStateOf<List<Source>>(emptyList())
        private set

    /** The add-on being downloaded and the bytes received so far. */
    var downloading by mutableStateOf<Pair<String, Long>?>(null)
        private set

    var fetcher: Fetcher = HttpsFetcher()
    private lateinit var app: Context
    private lateinit var dir: File

    fun init(context: Context, root: File) {
        app = context.applicationContext
        dir = File(root, "store").apply { mkdirs() }
        sources = load()
    }

    private fun cache(url: String) = File(dir, Store.key(url) + ".json")

    private fun load(): List<Source> {
        val json = runCatching { Json.parseObject(File(dir, FILE).readText()) }.getOrNull() ?: return emptyList()
        return (json["repositories"] as? List<*>).orEmpty().mapNotNull { raw ->
            val m = raw as? Map<*, *> ?: return@mapNotNull null
            val url = m["url"] as? String ?: return@mapNotNull null
            val repo = runCatching { Repository.parse(url, cache(url).readText()) }.getOrNull()
            Source(url, repo, (m["checkedAt"] as? Number)?.toLong() ?: 0L, m["error"] as? String)
        }
    }

    private fun save(list: List<Source>) {
        sources = list
        val text = Json.encode(mapOf("repositories" to list.map { mapOf("url" to it.url, "checkedAt" to it.checkedAt, "error" to it.error) }))
        val tmp = File(dir, "$FILE.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(File(dir, FILE))) {
            File(dir, FILE).delete()
            tmp.renameTo(File(dir, FILE))
        }
    }

    /** Reads [url] now; keeps the last good index when this check fails. */
    private suspend fun check(url: String, previous: Repository?): Source = withContext(Dispatchers.IO) {
        try {
            val text = Store.index(url, fetcher)
            val repo = Repository.parse(url, text)
            cache(url).writeText(text)
            Source(url, repo, System.currentTimeMillis(), null)
        } catch (e: Exception) {
            Log.w(TAG, "repository $url could not be read", e)
            Source(url, previous, System.currentTimeMillis(), e.message ?: e.javaClass.simpleName)
        }
    }

    /** Adds the repository at [raw] if its index reads; returns the message to show. */
    suspend fun add(raw: String): String {
        val url = Repository.https(raw)?.toString() ?: return app.getString(R.string.addons_store_https)
        if (sources.any { it.url == url }) return app.getString(R.string.addons_store_known)
        val source = check(url, null)
        val repo = source.repository ?: return app.getString(R.string.addons_store_unreachable, source.error.orEmpty())
        save(sources + source)
        return app.getString(R.string.addons_store_added, repo.name.get(AddonManager.languages()))
    }

    fun remove(url: String) {
        save(sources.filter { it.url != url })
        cache(url).delete()
    }

    /** Checks every repository, or with [force] false only those not checked in the last hours. */
    suspend fun refresh(force: Boolean) = checking.withLock {
        val now = System.currentTimeMillis()
        for (s in sources) {
            if (!force && now - s.checkedAt in 0 until STALE_MS) continue
            val fresh = check(s.url, s.repository)
            if (sources.any { it.url == s.url }) save(sources.map { if (it.url == s.url) fresh else it })
        }
    }

    private val checking = Mutex()

    /** What the repositories offer against what is installed now. */
    fun offers(): List<Offer> {
        val installed = AddonManager.installed.mapNotNull { e -> Version.parse(e.version)?.let { e.id to it } }.toMap()
        return Store.offers(sources.mapNotNull { it.repository }, installed, Version.parse(BuildConfig.VERSION_NAME))
    }

    /** Downloads [offer], checks it against the index and prepares it for the install dialog. */
    suspend fun prepare(offer: Offer): Installation.Prepared = withContext(Dispatchers.IO) {
        val file = File(app.cacheDir, "addon-store-${System.nanoTime()}.dlc")
        val id = offer.listing.id
        try {
            downloading = id to 0L
            var shown = 0L
            Store.download(offer.release, fetcher, file) { n -> if (n - shown >= PROGRESS_STEP) { shown = n; downloading = id to n } }
            val p = AddonManager.installation.prepare(file, Origin.IMPORTED, "store:${offer.repository.url}")
            if (p.manifest.id != id || p.manifest.version != offer.release.version) {
                p.discard()
                throw InstallException(app.getString(R.string.addons_store_mismatch))
            }
            p
        } finally {
            downloading = null
            file.delete()
        }
    }
}
