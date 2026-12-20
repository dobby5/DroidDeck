package com.droiddeck.launcher.addons

import android.content.Context
import android.os.Build
import com.droiddeck.addons.runtime.AddonContext
import com.droiddeck.addons.runtime.Capability
import com.droiddeck.addons.runtime.HostCall
import com.droiddeck.addons.runtime.objectArg
import com.droiddeck.addons.runtime.stringArg
import com.droiddeck.addons.runtime.text
import com.droiddeck.addons.script.ScriptError
import com.droiddeck.launcher.core.HostProcess
import com.droiddeck.launcher.session.CrashHandler
import com.droiddeck.launcher.session.OrphanReaper
import com.droiddeck.launcher.ui.appStorageRoots
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * `app.process`, permission `process.native`: the programs a package ships as `bin/<abi>/<name>` for the names its
 * manifest lists under `programs`. They run through the system linker, which loads app data files that Android 10 and
 * newer refuse to execute. Output lines and exits arrive as `process.output` and `process.exit`, and every program
 * ends when the add-on stops or the app crashes.
 */
internal class ProcessCapability(
    private val context: Context,
    private val launch: (File) -> List<String> = { HostProcess.dataExecutable(it.path) },
    private val connect: (String, Int) -> LocalHttp.Connection = LocalHttp::unix,
    private val abis: () -> List<String> = { Build.SUPPORTED_ABIS.toList() },
    private val portFree: (Int, Boolean, Boolean) -> Boolean = ::bindable,
) : Capability {
    override val name = "process"
    override val events = setOf("output", "exit")

    private val io = Executors.newCachedThreadPool { r -> Thread(r, "addon-process").apply { isDaemon = true } }

    private class Running(val handle: String, val process: Process, val pid: Int)

    override fun functions(addon: AddonContext): Map<String, HostCall> {
        val running = ConcurrentHashMap<String, Running>()
        val handles = AtomicInteger()
        val crash = AtomicReference<(() -> Unit)?>()
        val home = File(addon.dataDir, "process")
        val roots = { listOf(addon.files.root, home).map { FolderGrants.canonical(it) } }

        fun need() = addon.require("process.native")

        fun shipped(name: String): File? {
            if (name !in addon.manifest.programs) throw ScriptError("process: '$name' is not listed under programs in manifest.json")
            return abis().firstNotNullOfOrNull { abi -> addon.packageFile("bin/$abi/$name") }
        }

        fun program(name: String): File =
            shipped(name) ?: throw ScriptError("process: the package has no '$name' for ${abis().joinToString()}")

        /** An absolute path inside the add-on's files or its programs' home. */
        fun inside(raw: String, call: String): File {
            if (!File(raw).isAbsolute) throw ScriptError("$call: '$raw' is not an absolute path")
            val path = FolderGrants.canonical(File(raw))
            if (roots().none { path == it || path.startsWith(it + File.separator) }) throw ScriptError("$call: $raw is outside the add-on's files and home")
            return File(path)
        }

        fun command(spec: Map<String, Any?>, call: String): Triple<List<String>, Map<String, String>, File> {
            val args = strings(spec["args"], "$call: args")
            if (args.size > MAX_ARGS || args.any { it.length > MAX_ARG }) throw ScriptError("$call: at most $MAX_ARGS arguments of $MAX_ARG characters")
            val env = (spec["env"] ?: emptyMap<String, Any?>()).let { e ->
                (e as? Map<*, *> ?: throw ScriptError("$call: env must be an object")).entries.associate { (k, v) ->
                    val key = k as String
                    if (!ENV_NAME.matches(key) || key.startsWith("LD_")) throw ScriptError("$call: env may not set '$key'")
                    key to (v as? String ?: throw ScriptError("$call: env.$key must be a string")).also { if (it.length > MAX_ARG) throw ScriptError("$call: env.$key is too long") }
                }
            }
            val cwd = spec.text("cwd")?.let { inside(it, call) } ?: home
            return Triple(args, env, cwd)
        }

        fun builder(file: File, args: List<String>, env: Map<String, String>, cwd: File): ProcessBuilder {
            home.mkdirs()
            cwd.mkdirs()
            return ProcessBuilder(launch(file) + args).directory(cwd).redirectErrorStream(true).also { b ->
                val e = b.environment()
                listOf("LD_PRELOAD", "LD_AUDIT", "LD_LIBRARY_PATH").forEach(e::remove)
                e["HOME"] = home.path
                e.putAll(env)
            }
        }

        fun end(r: Running, graceMs: Long): Int? {
            if (r.process.isAlive) {
                r.process.destroy()
                if (!r.process.waitFor(graceMs, TimeUnit.MILLISECONDS)) {
                    r.process.destroyForcibly()
                    r.process.waitFor(KILL_WAIT_MS, TimeUnit.MILLISECONDS)
                }
            }
            return if (r.process.isAlive) null else r.process.exitValue()
        }

        fun pump(r: Running, log: File?, limit: Long, lines: Boolean) = Thread({
            var last = ""
            runCatching {
                val out = log?.let { it.parentFile?.mkdirs(); FileOutputStream(it, true).bufferedWriter() }
                var written = log?.length() ?: 0L
                try {
                    r.process.inputStream.bufferedReader().useLines { seq ->
                        seq.forEach { line ->
                            if (line.isNotBlank()) last = line.take(MAX_LAST)
                            if (out != null && written < limit) {
                                out.write(line); out.write("\n"); out.flush()
                                written += line.length + 1
                            }
                            if (lines && addon.active) addon.deliver(OUTPUT, mapOf("handle" to r.handle, "line" to line.take(MAX_LINE)))
                        }
                    }
                } finally {
                    runCatching { out?.close() }
                }
            }
            val code = runCatching { r.process.waitFor() }.getOrDefault(-1)
            OrphanReaper.release(r.pid)
            running.remove(r.handle)
            if (addon.active) addon.deliver(EXIT, mapOf("handle" to r.handle, "code" to code, "last" to last))
        }, "addon-process-${addon.id}").apply { isDaemon = true }.start()

        addon.onStop {
            running.values.toList().forEach { end(it, STOP_GRACE_MS) }
            crash.getAndSet(null)?.invoke()
        }

        return mapOf(
            "paths" to HostCall.Now {
                need()
                home.mkdirs()
                addon.files.root.mkdirs()
                mapOf(
                    "files" to addon.files.root.path,
                    "home" to home.path,
                    "cache" to File(context.cacheDir, "addons/${addon.id}").apply { mkdirs() }.path,
                    "external" to (context.getExternalFilesDir(null) ?: context.filesDir).path,
                    "storage" to appStorageRoots(context).map { it.path },
                    "addons" to File(context.filesDir, "addons").path,
                )
            },
            "has" to HostCall.Now { args ->
                need()
                shipped(args.stringArg(0, "process.has")) != null
            },
            "remove" to HostCall.Later { args, result ->
                need()
                val raw = args.stringArg(0, "process.remove")
                val target = inside(raw, "process.remove")
                if (target.path in roots()) throw ScriptError("process.remove: $raw is the add-on's files or home itself")
                io.execute { result(runCatching { target.exists() && target.deleteRecursively() }) }
            },
            "canonical" to HostCall.Now { args ->
                need()
                val raw = args.stringArg(0, "process.canonical")
                if (!File(raw).isAbsolute) throw ScriptError("process.canonical: '$raw' is not an absolute path")
                FolderGrants.canonical(File(raw))
            },
            "start" to HostCall.Later { args, result ->
                need()
                val name = args.stringArg(0, "process.start")
                val spec = if (args.getOrNull(1) == null) emptyMap() else args.objectArg(1, "process.start")
                val file = program(name)
                val (argv, env, cwd) = command(spec, "process.start")
                val log = spec.text("log")?.let { p -> runCatching { addon.files.resolve(p) }.getOrElse { throw ScriptError("process.start: ${it.message}") } }
                val limit = ((spec["logLimit"] as? Number)?.toLong() ?: DEFAULT_LOG).coerceIn(0, MAX_LOG)
                val lines = spec["lines"] == true
                val stdin = spec.text("stdin")?.also { if (it.length > MAX_STDIN) throw ScriptError("process.start: stdin is longer than $MAX_STDIN characters") }
                if (running.size >= MAX_RUNNING) throw ScriptError("process.start: the add-on already runs $MAX_RUNNING programs")
                io.execute {
                    result(runCatching {
                        OrphanReaper.reapCommands("stale ${addon.id} $name") { cmd -> cmd.take(2).any { stale(it, addon.id, name) } }
                        if (log != null && spec["rotate"] == true && log.length() > 0) log.renameTo(File(log.path + ".old"))
                        val child = try { builder(file, argv, env, cwd).start() } catch (e: IOException) { throw ScriptError("process.start: ${e.message}") }
                        val pid = HostProcess.pidOf(child)
                        OrphanReaper.keep(pid)
                        val r = Running("${addon.id}:${handles.incrementAndGet()}", child, pid)
                        running[r.handle] = r
                        if (crash.get() == null) {
                            val undo = CrashHandler.onCrash { running.values.forEach { runCatching { it.process.destroyForcibly() } } }
                            if (!crash.compareAndSet(null, undo)) undo()
                        }
                        runCatching { child.outputStream.bufferedWriter().use { w -> stdin?.let(w::write) } }
                        pump(r, log, limit, lines)
                        if (!addon.active) end(r, 0)
                        r.handle
                    })
                }
            },
            "run" to HostCall.Later { args, result ->
                need()
                val name = args.stringArg(0, "process.run")
                val spec = if (args.getOrNull(1) == null) emptyMap() else args.objectArg(1, "process.run")
                val file = program(name)
                val (argv, env, cwd) = command(spec, "process.run")
                val stdin = spec.text("stdin")?.also { if (it.length > MAX_STDIN) throw ScriptError("process.run: stdin is longer than $MAX_STDIN characters") }
                val timeout = ((spec["timeout"] as? Number)?.toLong() ?: 60_000L).coerceIn(1, MAX_RUN_MS)
                io.execute {
                    result(runCatching {
                        val child = try { builder(file, argv, env, cwd).start() } catch (e: IOException) { throw ScriptError("process.run: ${e.message}") }
                        val pid = HostProcess.pidOf(child)
                        OrphanReaper.keep(pid)
                        try {
                            val output = StringBuilder()
                            val reader = Thread({
                                runCatching {
                                    child.inputStream.bufferedReader().use { r ->
                                        val buf = CharArray(8192)
                                        while (true) {
                                            val n = r.read(buf)
                                            if (n < 0) break
                                            synchronized(output) {
                                                output.append(buf, 0, n)
                                                if (output.length > MAX_OUTPUT) output.delete(0, output.length - MAX_OUTPUT)
                                            }
                                        }
                                    }
                                }
                            }, "addon-process-run").apply { isDaemon = true; start() }
                            runCatching { child.outputStream.bufferedWriter().use { w -> stdin?.let(w::write) } }
                            val done = child.waitFor(timeout, TimeUnit.MILLISECONDS)
                            if (!done) { child.destroyForcibly(); child.waitFor(KILL_WAIT_MS, TimeUnit.MILLISECONDS) }
                            reader.join(1000)
                            mapOf("code" to if (done) child.exitValue() else null, "output" to synchronized(output) { output.toString() }, "timedOut" to !done)
                        } finally {
                            OrphanReaper.release(pid)
                        }
                    })
                }
            },
            "wait" to HostCall.Later { args, result ->
                need()
                val r = running[args.stringArg(0, "process.wait")] ?: return@Later result(Result.success(null))
                val timeout = ((args.getOrNull(1) as? Number)?.toLong() ?: 10_000L).coerceIn(0, MAX_WAIT_MS)
                io.execute { result(runCatching { if (r.process.waitFor(timeout, TimeUnit.MILLISECONDS)) r.process.exitValue() else null }) }
            },
            "stop" to HostCall.Later { args, result ->
                need()
                val r = running[args.stringArg(0, "process.stop")] ?: return@Later result(Result.success(null))
                val grace = ((args.getOrNull(1) as? Number)?.toLong() ?: DEFAULT_GRACE_MS).coerceIn(0, MAX_WAIT_MS)
                io.execute { result(runCatching { end(r, grace) }) }
            },
            "kill" to HostCall.Now { args ->
                need()
                running[args.stringArg(0, "process.kill")]?.process?.destroyForcibly()
                null
            },
            "running" to HostCall.Now { need(); running.keys.sorted() },
            "request" to HostCall.Later { args, result ->
                need()
                val socket = inside(args.stringArg(0, "process.request"), "process.request")
                val spec = if (args.getOrNull(1) == null) emptyMap() else args.objectArg(1, "process.request")
                val method = (spec.text("method") ?: "GET").uppercase()
                if (method !in METHODS) throw ScriptError("process.request: method must be one of ${METHODS.joinToString()}")
                val path = spec.text("path") ?: "/"
                if (!path.startsWith("/") || path.length > MAX_PATH || path.any { it < ' ' || it.code > 126 }) throw ScriptError("process.request: path must be an ASCII path starting with /")
                val headers = (spec["headers"] as? Map<*, *>).orEmpty().map { (k, v) ->
                    val key = k as String
                    val value = v as? String ?: throw ScriptError("process.request: header $key must be a string")
                    if (!HEADER.matches(key) || key.lowercase() in RESERVED || value.any { it == '\r' || it == '\n' }) throw ScriptError("process.request: header '$key' is not allowed")
                    key to value
                }
                val body = spec.text("body")?.toByteArray()?.also { if (it.size > MAX_BODY) throw ScriptError("process.request: the body is larger than $MAX_BODY bytes") }
                val timeout = ((spec["timeout"] as? Number)?.toLong() ?: 10_000L).coerceIn(100, MAX_REQUEST_MS).toInt()
                io.execute {
                    result(runCatching {
                        try {
                            connect(socket.path, timeout).use { c ->
                                val r = LocalHttp.exchange(c, method, path, headers, body, MAX_RESPONSE)
                                mapOf("status" to r.status, "headers" to r.headers.associate { (k, v) -> k.lowercase() to v }, "body" to String(r.body, Charsets.UTF_8))
                            }
                        } catch (e: IOException) {
                            throw ScriptError("process.request: ${e.message ?: e.javaClass.simpleName}")
                        }
                    })
                }
            },
            "freePort" to HostCall.Later { args, result ->
                need()
                val spec = if (args.getOrNull(0) == null) emptyMap() else args.objectArg(0, "process.freePort")
                val from = (spec["from"] as? Number)?.toInt() ?: throw ScriptError("process.freePort needs 'from'")
                val count = ((spec["count"] as? Number)?.toInt() ?: 50).coerceIn(1, 200)
                if (from < 1024 || from + count - 1 > 65535) throw ScriptError("process.freePort: ports must lie in 1024–65535")
                val tcp = spec["tcp"] != false
                val udp = spec["udp"] == true
                val skip = (spec["skip"] as? List<*>).orEmpty().mapNotNull { (it as? Number)?.toInt() }.toSet()
                io.execute { result(runCatching { (from until from + count).firstOrNull { it !in skip && portFree(it, tcp, udp) } }) }
            },
        )
    }

    companion object {
        const val OUTPUT = "process.output"
        const val EXIT = "process.exit"
        private const val MAX_RUNNING = 4
        private const val MAX_ARGS = 64
        private const val MAX_ARG = 4096
        private const val MAX_STDIN = 64 shl 10
        private const val MAX_LINE = 4000
        private const val MAX_LAST = 500
        private const val MAX_OUTPUT = 64 shl 10
        private const val DEFAULT_LOG = 4L shl 20
        private const val MAX_LOG = 16L shl 20
        private const val DEFAULT_GRACE_MS = 3_000L
        private const val STOP_GRACE_MS = 3_000L
        private const val KILL_WAIT_MS = 3_000L
        private const val MAX_WAIT_MS = 30_000L
        private const val MAX_RUN_MS = 300_000L
        private const val MAX_REQUEST_MS = 120_000L
        private const val MAX_PATH = 2048
        private const val MAX_BODY = 8 shl 20
        private const val MAX_RESPONSE = 16 shl 20
        private val ENV_NAME = Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")
        private val HEADER = Regex("[A-Za-z0-9-]{1,64}")
        private val METHODS = setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE")
        private val RESERVED = setOf("host", "content-length", "connection", "transfer-encoding")

        /** A leftover of [program] from an earlier run of [addon], whatever version of the package started it. */
        internal fun stale(arg: String, addon: String, program: String) = arg.endsWith("/$program") && arg.contains("/$addon/bin/")

        private fun strings(v: Any?, what: String): List<String> = when (v) {
            null -> emptyList()
            is List<*> -> v.map { it as? String ?: throw ScriptError("$what must be strings") }
            else -> throw ScriptError("$what must be a list of strings")
        }

        private fun bindable(port: Int, tcp: Boolean, udp: Boolean): Boolean =
            (!tcp || runCatching { ServerSocket().use { it.reuseAddress = false; it.bind(InetSocketAddress(port)) } }.isSuccess) &&
                (!udp || runCatching { DatagramSocket(port).close() }.isSuccess)
    }
}
