package com.droiddeck.addons.store

import com.droiddeck.addons.format.AddonApi
import com.droiddeck.addons.format.Version
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest

/** Opens an https URL for reading at most [maxBytes]; redirects must stay on https. */
fun interface Fetcher {
    fun open(url: String, maxBytes: Long): InputStream
}

class HttpsFetcher(private val timeoutMs: Int = 20_000) : Fetcher {
    override fun open(url: String, maxBytes: Long): InputStream {
        var target = Repository.https(url) ?: throw IOException("only https URLs are allowed")
        repeat(MAX_REDIRECTS + 1) {
            val c = URL(target.toString()).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            val status = c.responseCode
            val location = c.getHeaderField("Location")
            if (status in 300..399 && location != null) {
                c.disconnect()
                target = Repository.https(location, target) ?: throw IOException("a redirect left https")
                return@repeat
            }
            if (status !in 200..299) {
                c.disconnect()
                throw IOException("HTTP $status from ${target.host}")
            }
            if (c.contentLengthLong > maxBytes) {
                c.disconnect()
                throw IOException("larger than $maxBytes bytes")
            }
            return c.inputStream
        }
        throw IOException("too many redirects")
    }

    private companion object {
        const val MAX_REDIRECTS = 5
    }
}

/** What the store offers for one add-on: the newest release this app can run, and how it relates to what is installed. */
class Offer(val repository: Repository, val listing: Repository.Listing, val release: Repository.Release, val installed: Version?) {
    val update: Boolean get() = installed != null && release.version > installed
    val current: Boolean get() = installed != null && release.version <= installed
}

object Store {
    /** The text of the index at [url], at most [Repository.MAX_INDEX_BYTES]. */
    fun index(url: String, fetcher: Fetcher): String =
        fetcher.open(url, Repository.MAX_INDEX_BYTES).use { readLimited(it, Repository.MAX_INDEX_BYTES) }.toString(Charsets.UTF_8)

    /** Downloads the index at [url] and reads it. */
    fun fetch(url: String, fetcher: Fetcher): Repository = Repository.parse(url, index(url, fetcher))

    /**
     * The offers of [repositories], one per add-on: the newest release whose API version and minimum app version fit.
     * When repositories list the same add-on, the newest release wins, then the repository added first.
     */
    fun offers(repositories: List<Repository>, installed: Map<String, Version>, appVersion: Version?): List<Offer> {
        val best = LinkedHashMap<String, Offer>()
        for (repo in repositories) {
            for (listing in repo.addons) {
                val release = listing.releases.firstOrNull { r ->
                    r.apiVersion in AddonApi.SUPPORTED && (r.minAppVersion == null || appVersion == null || r.minAppVersion <= appVersion)
                } ?: continue
                val known = best[listing.id]
                if (known == null || release.version > known.release.version) best[listing.id] = Offer(repo, listing, release, installed[listing.id])
            }
        }
        return best.values.toList()
    }

    /**
     * Downloads [release] into [target] and checks its size and SHA-256 against the index while it arrives. A package that
     * does not match is deleted; the caller then installs [target] like any imported file, signature checks included.
     */
    fun download(release: Repository.Release, fetcher: Fetcher, target: File, progress: (Long) -> Unit = {}) {
        val limit = release.size ?: Repository.MAX_PACKAGE_BYTES
        val md = MessageDigest.getInstance("SHA-256")
        try {
            fetcher.open(release.url, limit).use { input ->
                target.outputStream().use { out ->
                    val buf = ByteArray(64 shl 10)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > limit) throw StoreException("the package is larger than the index says")
                        md.update(buf, 0, n)
                        out.write(buf, 0, n)
                        progress(total)
                    }
                    if (release.size != null && total != release.size) throw StoreException("the package is smaller than the index says")
                }
            }
            val digest = md.digest().joinToString("") { "%02x".format(it) }
            if (digest != release.sha256) throw StoreException("the package does not match the digest in the index")
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
    }

    private fun readLimited(input: InputStream, limit: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 shl 10)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > limit) throw StoreException("the index is larger than ${limit shr 20} MiB")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** A stable file name for caching what [url] served. */
    fun key(url: String): String = MessageDigest.getInstance("SHA-256").digest(URI(url).toString().toByteArray()).take(12).joinToString("") { "%02x".format(it) }
}
