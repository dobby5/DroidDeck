package com.droiddeck.launcher.addons

import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** HTTP/1.1 to a program on a Unix socket, one request per connection, as an add-on's programs serve it. */
internal object LocalHttp {
    private const val LINE_LIMIT = 16 shl 10
    private const val HEADER_LIMIT = 100
    private const val MAX_SOCKET_PATH = 107

    class Connection(val input: InputStream, val output: OutputStream, private val close: () -> Unit) : Closeable {
        override fun close() = close.invoke()
    }

    class Response(val status: Int, val headers: List<Pair<String, String>>, val body: ByteArray)

    fun unix(path: String, timeoutMs: Int): Connection {
        if (path.toByteArray().size > MAX_SOCKET_PATH) throw IOException("the socket path is longer than $MAX_SOCKET_PATH bytes")
        val socket = LocalSocket()
        try {
            socket.connect(LocalSocketAddress(path, LocalSocketAddress.Namespace.FILESYSTEM))
            socket.soTimeout = timeoutMs
        } catch (e: IOException) {
            runCatching { socket.close() }
            throw e
        }
        return Connection(socket.inputStream.buffered(), socket.outputStream) { runCatching { socket.close() } }
    }

    fun exchange(c: Connection, method: String, path: String, headers: List<Pair<String, String>>, body: ByteArray?, maxBody: Int): Response {
        writeRequest(c.output, method, path, headers, body)
        return readResponse(c.input, maxBody, head = method == "HEAD")
    }

    fun writeRequest(out: OutputStream, method: String, path: String, headers: List<Pair<String, String>>, body: ByteArray?) {
        val head = StringBuilder("$method $path HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n")
        headers.forEach { (name, value) -> head.append(name).append(": ").append(value).append("\r\n") }
        head.append("Content-Length: ").append(body?.size ?: 0).append("\r\n\r\n")
        out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        body?.let(out::write)
        out.flush()
    }

    fun readResponse(input: InputStream, maxBody: Int, head: Boolean = false): Response {
        val status = readLine(input) ?: throw IOException("no response")
        val code = status.split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("bad status line: $status")
        val headers = readHeaders(input)
        fun header(name: String) = headers.lastOrNull { it.first.equals(name, ignoreCase = true) }?.second
        val body = when {
            head || code == 204 || code == 304 -> ByteArray(0)
            header("Transfer-Encoding")?.contains("chunked", ignoreCase = true) == true -> chunked(input, maxBody)
            header("Content-Length") != null -> {
                val size = header("Content-Length")!!.trim().toLongOrNull() ?: throw IOException("bad Content-Length")
                if (size > maxBody) throw IOException("the response is larger than $maxBody bytes")
                exactly(input, size.toInt())
            }
            else -> upTo(input, maxBody)
        }
        return Response(code, headers, body)
    }

    fun readLine(input: InputStream): String? {
        val line = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (line.size() == 0) null else throw IOException("truncated line")
            if (b == '\n'.code) break
            if (line.size() >= LINE_LIMIT) throw IOException("line too long")
            line.write(b)
        }
        return line.toString("ISO-8859-1").removeSuffix("\r")
    }

    fun readHeaders(input: InputStream): List<Pair<String, String>> {
        val headers = mutableListOf<Pair<String, String>>()
        while (true) {
            val line = readLine(input) ?: throw IOException("truncated headers")
            if (line.isEmpty()) return headers
            if (headers.size >= HEADER_LIMIT) throw IOException("too many headers")
            val colon = line.indexOf(':')
            if (colon <= 0) throw IOException("bad header: $line")
            headers += line.substring(0, colon).trim() to line.substring(colon + 1).trim()
        }
    }

    private fun chunked(input: InputStream, maxBody: Int): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val size = readLine(input)?.substringBefore(';')?.trim()?.toIntOrNull(16) ?: throw IOException("bad chunk size")
            if (size == 0) break
            if (size < 0 || out.size().toLong() + size > maxBody) throw IOException("the response is larger than $maxBody bytes")
            out.write(exactly(input, size))
            readLine(input)
        }
        while (readLine(input)?.isNotEmpty() == true) Unit
        return out.toByteArray()
    }

    private fun upTo(input: InputStream, maxBody: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 shl 10)
        while (true) {
            val n = input.read(buffer)
            if (n == -1) return out.toByteArray()
            if (out.size().toLong() + n > maxBody) throw IOException("the response is larger than $maxBody bytes")
            out.write(buffer, 0, n)
        }
    }

    private fun exactly(input: InputStream, size: Int): ByteArray {
        val bytes = ByteArray(size)
        var read = 0
        while (read < size) {
            val n = input.read(bytes, read, size - read)
            if (n == -1) throw IOException("truncated body")
            read += n
        }
        return bytes
    }
}
