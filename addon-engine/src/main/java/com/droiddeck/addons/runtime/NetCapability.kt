package com.droiddeck.addons.runtime

import org.luaj.vm2.LuaError
import org.luaj.vm2.LuaTable
import org.luaj.vm2.LuaValue
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class HttpRequest(val url: String, val method: String, val headers: Map<String, String>, val body: String?, val timeoutMs: Int)

class HttpResponse(val status: Int, val headers: Map<String, String>, val body: String, val url: String)

fun interface HttpClient {
    /** Performs [request]; every host it reaches, redirects included, must pass [allowed]. */
    fun execute(request: HttpRequest, allowed: (String) -> Boolean): HttpResponse
}

/** Plain HTTPS through [HttpURLConnection], following at most five redirects by hand so each hop is checked. */
class UrlConnectionClient(private val maxBytes: Int = 8 shl 20) : HttpClient {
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
                val stream = (if (status >= 400) c.errorStream else c.inputStream)
                val text = stream?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 shl 10)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > maxBytes) throw IOException("the response is larger than $maxBytes bytes")
                    }
                    out.toString(Charsets.UTF_8.name())
                }.orEmpty()
                val headers = c.headerFields.filterKeys { it != null }.mapValues { it.value.joinToString(", ") }.mapKeys { it.key.lowercase() }
                return HttpResponse(status, headers, text, url.toString())
            } finally {
                c.disconnect()
            }
        }
        throw IOException("too many redirects")
    }

    private companion object {
        const val MAX_REDIRECTS = 5
    }
}

/** `app.net.request{ url, method, headers, body, timeout }`: HTTPS to the manifest's `network.hosts`, answered on the add-on's thread. */
class NetCapability(private val client: HttpClient = UrlConnectionClient()) : Capability {
    override val name = "net"

    override fun install(table: LuaTable, addon: AddonContext) {
        val open = AtomicInteger()
        table.set("request", AddonInstance.fn("net.request") { a ->
            addon.require("network")
            val spec = a.checktable(1)
            val done = addon.callback(a.checkfunction(2))
            val request = request(spec)
            if (open.incrementAndGet() > MAX_OPEN) {
                open.decrementAndGet()
                throw LuaError("more than $MAX_OPEN requests at once")
            }
            POOL.execute {
                val result = try {
                    val r = client.execute(request, addon.manifest::allowsHost)
                    mapOf("ok" to (r.status in 200..299), "status" to r.status.toLong(), "headers" to r.headers, "body" to r.body, "url" to r.url)
                } catch (e: Exception) {
                    mapOf("ok" to false, "status" to 0L, "error" to (e.message ?: e.javaClass.simpleName))
                } finally {
                    open.decrementAndGet()
                }
                if (addon.active) done.invoke(result)
            }
            null
        })
    }

    private fun request(spec: LuaTable): HttpRequest {
        val url = spec.get("url").takeIf { it.isstring() }?.tojstring() ?: throw LuaError("net.request needs a url")
        val method = spec.get("method").optjstring("GET").uppercase()
        if (method !in METHODS) throw LuaError("unsupported method $method")
        val headers = LinkedHashMap<String, String>()
        val h = spec.get("headers")
        if (h.istable()) {
            var k = h.next(LuaValue.NIL)
            while (!k.arg1().isnil()) {
                headers[k.arg1().tojstring()] = k.arg(2).tojstring()
                k = h.next(k.arg1())
            }
        }
        val body = spec.get("body").takeIf { it.isstring() }?.tojstring()
        val timeout = spec.get("timeout").optint(15_000).coerceIn(1_000, 60_000)
        return HttpRequest(url, method, headers, body, timeout)
    }

    private companion object {
        const val MAX_OPEN = 8
        val METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")
        val POOL = Executors.newFixedThreadPool(4) { r -> Thread(r, "addon-net").apply { isDaemon = true } }
    }
}
