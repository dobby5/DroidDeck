package com.droiddeck.addons.runtime

import com.droiddeck.addons.script.ScriptError
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * [shape]: a successful answer is read as JSON through it, into [HttpResponse.json], instead of as text. [binary]: a
 * successful answer is kept as bytes, in [HttpResponse.bytes].
 */
class HttpRequest(
    val url: String, val method: String, val headers: Map<String, String>, val body: String?, val timeoutMs: Int,
    val shape: JsonShape? = null, val binary: Boolean = false,
)

class HttpResponse(
    val status: Int, val headers: Map<String, String>, val body: String, val url: String, val json: Any? = NO_JSON,
    val bytes: ByteArray? = null,
) {
    companion object {
        val NO_JSON = Any()
    }
}

fun interface HttpClient {
    /** Performs [request]; every host it reaches, redirects included, must pass [allowed]. */
    fun execute(request: HttpRequest, allowed: (String) -> Boolean): HttpResponse
}

/** Plain HTTPS through [HttpURLConnection], following at most five redirects by hand so each hop is checked. */
class UrlConnectionClient(
    private val maxBytes: Int = 8 shl 20,
    private val maxJsonBytes: Long = 64L shl 20,
    private val maxBinaryBytes: Int = 16 shl 20,
) : HttpClient {
    override fun execute(request: HttpRequest, allowed: (String) -> Boolean): HttpResponse {
        var url = URL(request.url)
        var method = request.method
        var body = request.body
        repeat(MAX_REDIRECTS + 1) {
            if (url.protocol != "https") throw IOException("only https URLs are allowed")
            if (!allowed(url.host)) throw IOException("the host ${url.host} is not listed under network.hosts")
            val c = url.openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = request.timeoutMs
                c.readTimeout = request.timeoutMs
                c.requestMethod = method
                request.headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
                if (body != null) {
                    c.doOutput = true
                    c.outputStream.use { it.write(body!!.toByteArray()) }
                }
                val status = c.responseCode
                val location = c.getHeaderField("Location")
                if (status in 300..399 && location != null) {
                    url = URL(url, location)
                    if (status == 303 || ((status == 301 || status == 302) && method == "POST")) { method = "GET"; body = null }
                    return@repeat
                }
                val headers = c.headerFields.filterKeys { it != null }.mapValues { it.value.joinToString(", ") }.mapKeys { it.key.lowercase() }
                if (request.shape != null && status in 200..299 && method != "HEAD") {
                    val json = Limited(c.inputStream, maxJsonBytes).reader(Charsets.UTF_8).use { request.shape.read(it) }
                    return HttpResponse(status, headers, "", url.toString(), json)
                }
                val stream = (if (status >= 400) c.errorStream else c.inputStream)
                val binary = request.binary && status in 200..299
                val limit = if (binary) maxBinaryBytes else maxBytes
                val bytes = stream?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 shl 10)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > limit) throw IOException("the response is larger than $limit bytes")
                    }
                    out.toByteArray()
                } ?: ByteArray(0)
                if (binary) return HttpResponse(status, headers, "", url.toString(), bytes = bytes)
                return HttpResponse(status, headers, bytes.toString(Charsets.UTF_8), url.toString())
            } finally {
                c.disconnect()
            }
        }
        throw IOException("too many redirects")
    }

    private class Limited(input: java.io.InputStream, private val max: Long) : java.io.FilterInputStream(input) {
        private var read = 0L

        override fun read(): Int = super.read().also { if (it >= 0) count(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count(it.toLong()) }

        private fun count(n: Long) {
            read += n
            if (read > max) throw IOException("the response is larger than $max bytes")
        }
    }

    private companion object {
        const val MAX_REDIRECTS = 5
    }
}

/**
 * `app.net.request({ url, method, headers, body, timeout, json, save })`: HTTPS to the manifest's `network.hosts`. The
 * Promise fulfills with `{ ok, status, headers, body, url }` for any HTTP answer and rejects when there is none. With a
 * `json` shape ([JsonShape]) a successful answer of up to 64 MiB is streamed into `json` and `body` is empty. With
 * `save`, a path in the add-on's files, a successful answer of up to 16 MiB is written there, its size is `saved`, and
 * `body` is empty.
 */
class NetCapability(private val client: HttpClient = UrlConnectionClient()) : Capability {
    override val name = "net"

    override fun functions(addon: AddonContext): Map<String, HostCall> {
        val open = AtomicInteger()
        return mapOf("request" to HostCall.Later { args, result ->
            addon.require("network")
            val spec = args.objectArg(0, "net.request")
            val save = spec.text("save")?.also { addon.files.resolve(it) }
            val request = request(spec, binary = save != null)
            if (open.incrementAndGet() > MAX_OPEN) {
                open.decrementAndGet()
                throw ScriptError("more than $MAX_OPEN requests at once")
            }
            POOL.execute {
                val answer = try {
                    val r = client.execute(request, addon.manifest::allowsHost)
                    val ok = r.status in 200..299
                    val out = mutableMapOf<String, Any?>("ok" to ok, "status" to r.status.toLong(), "headers" to r.headers, "body" to r.body, "url" to r.url)
                    if (save != null && ok) {
                        val bytes = r.bytes ?: r.body.toByteArray()
                        addon.files.writeBytes(save, bytes)
                        out["saved"] = bytes.size.toLong()
                    }
                    if (request.shape != null) {
                        out["json"] = when {
                            r.json !== HttpResponse.NO_JSON -> r.json
                            ok && r.body.isNotEmpty() -> java.io.StringReader(r.body).use { request.shape.read(it) }
                            else -> null
                        }
                        if (ok) out["body"] = ""
                    }
                    Result.success(out)
                } catch (e: Exception) {
                    Result.failure(IOException("net.request: ${e.message ?: e.javaClass.simpleName}"))
                } finally {
                    open.decrementAndGet()
                }
                result(answer)
            }
        })
    }

    private fun request(spec: Map<String, Any?>, binary: Boolean): HttpRequest {
        val url = spec.text("url") ?: throw ScriptError("net.request needs a url")
        val method = (spec.text("method") ?: "GET").uppercase()
        if (method !in METHODS) throw ScriptError("unsupported method $method")
        val headers = (spec["headers"] as? Map<*, *>).orEmpty().entries.associate { (k, v) -> k.toString() to (v?.toString() ?: "") }
        val body = spec.text("body")
        val timeout = ((spec["timeout"] as? Number)?.toInt() ?: 15_000).coerceIn(1_000, 60_000)
        val shape = spec["json"]?.let { JsonShape.of(it, "net.request") }
        if (binary && shape != null) throw ScriptError("net.request: save and json do not go together")
        return HttpRequest(url, method, headers, body, timeout, shape, binary)
    }

    private companion object {
        const val MAX_OPEN = 8
        val METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")
        val POOL = Executors.newFixedThreadPool(4) { r -> Thread(r, "addon-net").apply { isDaemon = true } }
    }
}
