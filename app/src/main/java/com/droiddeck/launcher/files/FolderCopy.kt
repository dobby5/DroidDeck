package com.droiddeck.launcher.files

import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Copies or moves a folder, or chosen files and folders from it, into another folder or a ZIP archive. A stopped copy
 * resumes: [Plan.record] notes which source file each output came from, and only outputs it can prove are the same file
 * are kept. A move removes each source file once its output is in place, so the data never takes twice its size.
 */
object FolderCopy {
    /**
     * [only]: the files and folders to take, each placed at the top of the target; empty takes the whole [source].
     * [keep]: relative paths a move leaves in the source. [oneFile]: [only] is one file, decided when planned, since a
     * move takes it out of the source. [keepExistingZip]: a new archive goes beside an existing one, numbered.
     */
    class Plan(
        val source: File, val target: File, val zip: Boolean, val only: List<File> = emptyList(), val record: File? = null,
        val move: Boolean = false, val keep: Set<String> = emptySet(), val oneFile: Boolean = only.size == 1 && only[0].isFile,
        val keepExistingZip: Boolean = false,
    ) {
        init { require(!keepExistingZip || (zip && !move)) }
        val onlyFile: File? = only.singleOrNull()?.takeIf { oneFile }
        val zipFile: File get() = if (target.name.endsWith(".zip", ignoreCase = true)) target else File(target.parentFile, target.name + ".zip")
        val result: File get() = if (zip) zipFile else onlyFile?.let { File(target, it.name) } ?: target
    }

    class Item(val file: File, val rel: String, val size: Long)

    class Progress(val done: Long, val total: Long, val file: String)

    class Overlap : IOException("the target is inside the source or the source inside the target")

    /** Whether [file] resolves, links included, to [root] or somewhere under it. */
    fun inside(file: File, root: File): Boolean = runCatching {
        val f = file.canonicalPath
        val r = root.canonicalPath.trimEnd(File.separatorChar)
        f == r || f.startsWith(r + File.separator)
    }.getOrDefault(false)

    /**
     * [name], a relative path matched without case, in [dir] or up to five folders below it, breadth first. No step
     * leaves [dir] through a link.
     */
    fun locate(dir: File, name: String, accept: (File) -> Boolean = { true }): File? {
        val parts = name.replace('\\', '/').split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty() || parts.any { it == "." || it == ".." }) return null
        val base = runCatching { dir.canonicalPath.trimEnd(File.separatorChar) + File.separator }.getOrNull() ?: return null
        var level = listOf(dir)
        repeat(5) {
            for (d in level) resolve(d, parts, base)?.takeIf(accept)?.let { return it }
            level = level.flatMap { d -> d.listFiles()?.filter { it.isDirectory && runCatching { it.canonicalPath.startsWith(base) }.getOrDefault(false) }?.sortedBy { it.name }.orEmpty() }
            if (level.size > 400) return null
        }
        return null
    }

    private fun resolve(base: File, parts: List<String>, inside: String): File? {
        var cur = base
        for ((i, part) in parts.withIndex()) {
            val next = File(cur, part).takeIf { it.exists() } ?: cur.listFiles()?.firstOrNull { it.name.equals(part, ignoreCase = true) } ?: return null
            if (!runCatching { next.canonicalPath.startsWith(inside) }.getOrDefault(false)) return null
            if (i < parts.lastIndex && !next.isDirectory) return null
            cur = next
        }
        return cur
    }

    /** One attribute read per entry: shared storage and SD cards go through FUSE, where each stat costs milliseconds. */
    fun files(plan: Plan): List<Item> {
        val roots = plan.only.ifEmpty { null }
        val out = mutableListOf<Item>()
        if (roots == null) walk(plan.source, plan.source, out)
        else roots.forEach { r -> if (r.isFile) out += Item(r, r.name, r.length()) else if (r.exists()) walk(r, r.parentFile ?: r, out) }
        return out.distinctBy { it.rel }.sortedBy { it.rel }
    }

    fun size(dir: File): Long {
        var total = 0L
        Files.walkFileTree(dir.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile) total += attrs.size()
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
        })
        return total
    }

    private fun walk(dir: File, base: File, out: MutableList<Item>) {
        val root = base.toPath()
        Files.walkFileTree(dir.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile) out += Item(file.toFile(), root.relativize(file).toString().replace('\\', '/'), attrs.size())
                return FileVisitResult.CONTINUE
            }

            // A file that can't be read would make the copy incomplete, so the copy stops instead of skipping it.
            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = throw exc
        })
    }

    fun overlaps(a: File, b: File): Boolean {
        val x = a.canonicalPath.trimEnd(File.separatorChar) + File.separator
        val y = b.canonicalPath.trimEnd(File.separatorChar) + File.separator
        return x.startsWith(y) || y.startsWith(x)
    }

    // The file's identity as well as its path, size and time: a file replaced at the same path is a new file.
    internal fun sourceKey(item: Item): String {
        val id = runCatching { Files.readAttributes(item.file.toPath(), BasicFileAttributes::class.java).fileKey()?.toString() }.getOrNull().orEmpty()
        return "${item.file.absolutePath}|${item.size}|${item.file.lastModified()}|$id"
    }

    internal fun alreadyCopied(dest: File, item: Item, record: Map<String, String>): Boolean =
        record[item.rel] == sourceKey(item) && dest.isFile && dest.length() == item.size && item.file.length() == item.size

    private fun readRecord(file: File?): MutableMap<String, String> = runCatching {
        val json = org.json.JSONObject(file!!.readText())
        json.keys().asSequence().associateWith { json.getString(it) }.toMutableMap()
    }.getOrDefault(HashMap())

    private fun writeRecord(file: File?, record: Map<String, String>) {
        file ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(org.json.JSONObject(record).toString())
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun reserveZipName(dest: File): File {
        for (index in 1..1000) {
            val candidate = if (index == 1) dest else File(dest.parentFile, "${dest.nameWithoutExtension} ($index).zip")
            try {
                Files.createFile(candidate.toPath())
                return candidate
            } catch (_: FileAlreadyExistsException) {
                // The next name, also when a file appeared while the archive was written.
            }
        }
        throw IOException("no free archive name beside $dest")
    }

    // The complete file is renamed from a temporary sibling. A new archive replaces only its own reservation.
    private inline fun publish(dest: File, keepExistingZip: Boolean = false, write: (File) -> Unit): File {
        val dir = dest.parentFile ?: throw IOException("no folder for $dest")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("could not create $dir")
        val part = File.createTempFile(".dd-", ".part", dir)
        try {
            write(part)
            val output = if (keepExistingZip) reserveZipName(dest) else dest
            try {
                Files.move(part.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: Exception) {
                if (keepExistingZip) output.delete()
                throw e
            }
            return output
        } finally {
            part.delete()
        }
    }

    fun copy(plan: Plan, cancelled: () -> Boolean = { false }, starting: () -> Unit = {}, progress: (Progress) -> Unit = {}): File {
        val out = if (plan.zip) plan.zipFile else plan.target
        if (overlaps(plan.source, out)) throw Overlap()
        val list = if (plan.move && plan.only.isEmpty() && !plan.source.exists()) emptyList() else files(plan)
        // A stopped move may already have taken every file; what it left in the target is the result.
        if (list.isEmpty()) {
            if (plan.move && plan.result.exists()) return plan.result
            throw IOException("no files in ${plan.source}")
        }
        val total = list.sumOf { it.size }
        var done = 0L
        val buf = ByteArray(1 shl 20)
        fun pump(from: File, to: java.io.OutputStream, rel: String) = from.inputStream().use { input ->
            while (true) {
                val n = input.read(buf); if (n < 0) break
                to.write(buf, 0, n); done += n
                progress(Progress(done, total, rel))
                if (cancelled()) throw InterruptedException()
            }
        }
        if (plan.zip) {
            val zip = plan.zipFile
            // A move whose archive was published but whose clean-up stopped: the archive stays and the clean-up ends.
            if (plan.move && zip.isFile && zipHolds(zip, list)) {
                list.forEach { if (it.rel !in plan.keep) remove(it.file) }; pruneEmpty(plan)
                return zip
            }
            starting()
            val published = publish(zip, plan.keepExistingZip) { part ->
                ZipOutputStream(part.outputStream().buffered(1 shl 20)).use { z ->
                    z.setLevel(Deflater.BEST_SPEED)
                    for (item in list) {
                        if (cancelled()) throw InterruptedException()
                        val before = sourceKey(item)
                        z.putNextEntry(ZipEntry(item.rel).apply { time = item.file.lastModified() })
                        pump(item.file, z, item.rel)
                        z.closeEntry()
                        if (sourceKey(item) != before || item.file.length() != item.size) throw IOException("${item.rel} changed while it was copied; copy again")
                    }
                }
                if (cancelled()) throw InterruptedException()
            }
            if (plan.move) { list.forEach { if (it.rel !in plan.keep) remove(it.file) }; pruneEmpty(plan) }
            return published
        }
        if (cancelled()) throw InterruptedException()
        starting()
        if (!plan.target.isDirectory && !plan.target.mkdirs()) throw IOException("could not create ${plan.target}")
        val record = readRecord(plan.record)
        var unsaved = 0
        try {
            for (item in list) {
                if (cancelled()) throw InterruptedException()
                val dest = File(plan.target, item.rel)
                // A link already in the target must not carry a file out of it; the nearest folder that exists decides.
                var folder: File = dest.parentFile ?: plan.target
                while (!folder.exists() && folder.parentFile != null) folder = folder.parentFile!!
                if (!inside(folder, plan.target)) throw IOException("${item.rel} would be written outside ${plan.target}")
                val taken = plan.move && item.rel !in plan.keep
                if (alreadyCopied(dest, item, record) && (!taken || sameBytes(item.file, dest))) {
                    if (taken) remove(item.file)
                    done += item.size; progress(Progress(done, total, item.rel)); continue
                }
                // Forgotten before it is replaced, so a stop between the two can't vouch for the new bytes.
                if (record.remove(item.rel) != null) writeRecord(plan.record, record)
                if (taken && rename(item.file, dest)) {
                    done += item.size; progress(Progress(done, total, item.rel))
                    if (cancelled()) throw InterruptedException()
                    continue
                }
                val before = sourceKey(item)
                publish(dest) { part ->
                    part.outputStream().use { pump(item.file, it, item.rel) }
                    if (sourceKey(item) != before) throw IOException("${item.rel} changed while it was copied; copy again")
                }
                dest.setLastModified(item.file.lastModified())
                record[item.rel] = before
                if (++unsaved >= 50) { writeRecord(plan.record, record); unsaved = 0 }
                if (taken) remove(item.file)
            }
        } finally {
            writeRecord(plan.record, record)
        }
        if (plan.move) pruneEmpty(plan)
        return plan.result
    }

    internal fun zipHolds(zip: File, list: List<Item>): Boolean = runCatching {
        ZipFile(zip).use { z ->
            list.all { item ->
                val entry = z.getEntry(item.rel) ?: return@all false
                entry.size == item.size && entry.crc == crc(item.file)
            }
        }
    }.getOrDefault(false)

    private fun crc(file: File): Long {
        val c = CRC32()
        val buf = ByteArray(1 shl 20)
        file.inputStream().use { input -> while (true) { val n = input.read(buf); if (n < 0) break; c.update(buf, 0, n) } }
        return c.value
    }

    internal fun sameBytes(a: File, b: File): Boolean = runCatching {
        if (a.length() != b.length()) return@runCatching false
        val x = ByteArray(1 shl 20)
        val y = ByteArray(1 shl 20)
        a.inputStream().use { ia ->
            b.inputStream().use { ib ->
                while (true) {
                    val n = fill(ia, x)
                    if (fill(ib, y) != n) return@runCatching false
                    if (n == 0) return@runCatching true
                    for (i in 0 until n) if (x[i] != y[i]) return@runCatching false
                }
                @Suppress("UNREACHABLE_CODE") false
            }
        }
    }.getOrDefault(false)

    private fun fill(input: java.io.InputStream, buf: ByteArray): Int {
        var n = 0
        while (n < buf.size) { val r = input.read(buf, n, buf.size - n); if (r < 0) break; n += r }
        return n
    }

    // False when the two are on different volumes, or the rename is refused; the file is then copied.
    internal fun rename(from: File, dest: File): Boolean {
        val dir = dest.parentFile ?: return false
        if (!dir.isDirectory && !dir.mkdirs()) return false
        return try {
            Files.move(from.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (e: IOException) {
            false
        } catch (e: UnsupportedOperationException) {
            false
        }
    }

    private fun remove(file: File) {
        if (!file.delete() && file.exists()) throw IOException("could not remove ${file.path} after copying it")
    }

    private fun pruneEmpty(plan: Plan) {
        val roots = plan.only.filter { it.isDirectory }.ifEmpty { if (plan.only.isEmpty()) listOf(plan.source) else emptyList() }
        roots.forEach { root ->
            root.walkBottomUp().onEnter { !Files.isSymbolicLink(it.toPath()) }
                .filter { !Files.isSymbolicLink(it.toPath()) && it.isDirectory && it.list()?.isEmpty() == true }.forEach { it.delete() }
        }
    }

    /** Removes [file] or the folder tree under it without following links out of it. */
    fun delete(file: File): Boolean {
        if (!file.exists() && !Files.isSymbolicLink(file.toPath())) return true
        if (Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            file.listFiles()?.forEach { delete(it) }
        }
        return file.delete() || !file.exists()
    }
}
