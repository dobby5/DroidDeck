package com.droiddeck.launcher.addons

import java.io.Closeable
import java.io.FilterInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

/**
 * Serves a page from an add-on's program on a Unix socket at a loopback port for the in-app web view. Only requests
 * with the proxy's cookie pass, so other apps on the device cannot use the port; each one goes on with [headers]
 * added, such as the credentials the add-on holds, and none of the caller's own.
 */
internal class LocalProxy(
    private val socket: String,
    private val headers: List<Pair<String, String>>,
    private val connect: (String, Int) -> LocalHttp.Connection = { path, _ -> LocalHttp.unix(path, 0) },
) : Closeable {
    private val server = ServerSocket(0, 16, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    private val token = ByteArray(24).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    val url = "http://127.0.0.1:${server.localPort}/"
    val cookie = "$COOKIE=$token"
    private val dropped = DROPPED + headers.map { it.first.lowercase() }
    private val workers = Semaphore(MAX_WORKERS)
    private val open: MutableSet<Closeable> = Collections.newSetFromMap(ConcurrentHashMap())

    init {
        Thread(::accept, "addon-proxy").apply { isDaemon = true }.start()
    }

    override fun close() {
        runCatching { server.close() }
        open.forEach { runCatching { it.close() } }
    }

    private fun track(c: Closeable) {
        open += c
        if (server.isClosed) runCatching { c.close() }
    }

    private fun accept() {
        while (true) {
            val client = runCatching { server.accept() }.getOrNull() ?: return
            if (!workers.tryAcquire()) {
                runCatching { client.close() }
                continue
            }
            val worker = runCatching {
                track(client)
                Thread({ try { serve(client) } finally { open -= client; workers.release() } }, "addon-proxy-request").apply { isDaemon = true }.start()
            }
            if (worker.isFailure) { open -= client; workers.release(); runCatching { client.close() } }
        }
    }

    private fun serve(client: Socket) = client.use {
        runCatching {
            val deadline = HeadDeadline(client, client.getInputStream(), System.nanoTime() + HEAD_TIMEOUT_MS * 1_000_000L)
            val input = deadline.buffered()
            val request = LocalHttp.readLine(input) ?: return@runCatching
            val incoming = LocalHttp.readHeaders(input)
            if (!authorized(incoming)) {
                client.getOutputStream().write(FORBIDDEN)
                return@runCatching
            }
            deadline.lift()
            val upstream = connect(socket, 0)
            track(upstream)
            try { relay(client, input, request, incoming, upstream) } finally { open -= upstream; upstream.close() }
        }
    }

    private fun relay(client: Socket, input: InputStream, request: String, incoming: List<Pair<String, String>>, upstream: LocalHttp.Connection) {
        val head = StringBuilder(request).append("\r\n")
        incoming.filter { it.first.lowercase() !in dropped }.forEach { (name, value) ->
            val kept = if (name.equals("Cookie", ignoreCase = true)) withoutToken(value) else value
            if (kept.isNotEmpty()) head.append(name).append(": ").append(kept).append("\r\n")
        }
        headers.forEach { (name, value) -> head.append(name).append(": ").append(value).append("\r\n") }
        head.append("Connection: close\r\n\r\n")
        upstream.output.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        upstream.output.flush()
        Thread({ runCatching { input.copyTo(upstream.output) } }, "addon-proxy-body").apply { isDaemon = true }.start()
        upstream.input.copyTo(client.getOutputStream())
    }

    private fun cookies(header: String) = header.split(';').map { it.trim() }

    private fun authorized(incoming: List<Pair<String, String>>): Boolean = incoming
        .filter { it.first.equals("Cookie", ignoreCase = true) }
        .flatMap { cookies(it.second) }
        .any { MessageDigest.isEqual(it.toByteArray(), cookie.toByteArray()) }

    private fun withoutToken(header: String) = cookies(header).filter { !it.startsWith("$COOKIE=") }.joinToString("; ")

    private class HeadDeadline(private val client: Socket, input: InputStream, private val until: Long) : FilterInputStream(input) {
        @Volatile private var lifted = false

        fun lift() {
            lifted = true
            client.soTimeout = 0
        }

        override fun read(): Int { arm(); return super.read() }
        override fun read(b: ByteArray, off: Int, len: Int): Int { arm(); return super.read(b, off, len) }

        private fun arm() {
            if (lifted) return
            val left = (until - System.nanoTime()) / 1_000_000L
            if (left <= 0) throw SocketTimeoutException("request head took too long")
            client.soTimeout = left.toInt()
        }
    }

    private companion object {
        const val COOKIE = "droiddeck-proxy"
        const val HEAD_TIMEOUT_MS = 10_000
        const val MAX_WORKERS = 16
        val DROPPED = setOf("authorization", "connection", "proxy-connection", "keep-alive", "upgrade")
        val FORBIDDEN = "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()
    }
}
