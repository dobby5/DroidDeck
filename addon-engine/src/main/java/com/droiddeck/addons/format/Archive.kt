package com.droiddeck.addons.format

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.zip.ZipFile

class ArchiveException(message: String) : IOException(message)

/** Size limits for a package's contents. */
class ArchiveLimits(
    val maxEntries: Int = 4000,
    val maxTotalBytes: Long = 256L shl 20,
    val maxFileBytes: Long = 128L shl 20,
    val maxRatio: Long = 200,
) {
    companion object {
        val DEFAULT = ArchiveLimits()
    }
}

/** A package's files on disk with the SHA-256 of each, as read by [Archive]. */
class PackageContents(val dir: File, val digests: Map<String, String>) {
    fun file(path: String): File? = if (path in digests) File(dir, path) else null

    fun text(path: String): String? = file(path)?.readText()
}

/**
 * Reads `.dlc` archives and unpacked development folders. Neither ever writes outside the target folder or follows a
 * link: entry names must pass [PackagePaths], names that differ only in case are refused, and every byte counts
 * against [ArchiveLimits] while it is read, whatever the archive claims.
 */
object Archive {
    /** Top-level entries of an add-on's source folder that its package never holds: Kotlin sources and their build files. */
    val SOURCE_ONLY = setOf("src", "tests", "tools", "settings.gradle.kts", "build.gradle.kts")

    fun extract(archive: File, target: File, limits: ArchiveLimits = ArchiveLimits.DEFAULT): PackageContents {
        if (target.exists() && target.list()?.isNotEmpty() == true) throw ArchiveException("target folder is not empty")
        target.mkdirs()
        val digests = sortedMapOf<String, String>()
        val lower = mutableSetOf<String>()
        var total = 0L
        try {
            ZipFile(archive).use { zip ->
                val entries = zip.entries().toList()
                if (entries.size > limits.maxEntries) throw ArchiveException("more than ${limits.maxEntries} entries")
                for (entry in entries) {
                    val name = entry.name
                    if (entry.isDirectory) {
                        if (!PackagePaths.valid(name.removeSuffix("/"))) throw ArchiveException("invalid folder name '$name'")
                        continue
                    }
                    if (!PackagePaths.valid(name)) throw ArchiveException("invalid file name '$name'")
                    if (!lower.add(name.lowercase())) throw ArchiveException("'$name' appears twice")
                    val declared = entry.size
                    if (declared > limits.maxFileBytes) throw ArchiveException("'$name' is larger than ${limits.maxFileBytes} bytes")
                    if (entry.compressedSize > 0 && declared > (1L shl 20) && declared / entry.compressedSize > limits.maxRatio) {
                        throw ArchiveException("'$name' is compressed suspiciously well")
                    }
                    val out = File(target, name)
                    out.parentFile?.mkdirs()
                    val written = zip.getInputStream(entry).use { input ->
                        copyCounting(input, out, minOf(limits.maxFileBytes, limits.maxTotalBytes - total), name)
                    }
                    total += written.first
                    digests[name] = written.second
                }
            }
        } catch (e: ArchiveException) {
            target.deleteRecursively()
            throw e
        } catch (e: Exception) {
            target.deleteRecursively()
            throw ArchiveException("not a readable .dlc archive: ${e.message}")
        }
        return PackageContents(target, digests)
    }

    /**
     * Lists an unpacked package folder in place, for developer mode. Hidden entries such as `.git` and what only a
     * source folder holds ([SOURCE_ONLY]) are left out, as `dlc.py pack` leaves them out; links and invalid names are
     * refused.
     */
    fun scan(dir: File, limits: ArchiveLimits = ArchiveLimits.DEFAULT): PackageContents {
        if (!dir.isDirectory) throw ArchiveException("not a folder: $dir")
        val digests = sortedMapOf<String, String>()
        val lower = mutableSetOf<String>()
        var total = 0L
        fun walk(folder: File, prefix: String) {
            val children = folder.listFiles()?.sortedBy { it.name } ?: throw ArchiveException("cannot read $folder")
            for (child in children) {
                if (child.name.startsWith(".") || (prefix.isEmpty() && child.name in SOURCE_ONLY)) continue
                val path = prefix + child.name
                if (Files.isSymbolicLink(child.toPath())) throw ArchiveException("'$path' is a link")
                if (!PackagePaths.valid(path)) throw ArchiveException("invalid name '$path'")
                if (Files.isDirectory(child.toPath(), LinkOption.NOFOLLOW_LINKS)) { walk(child, "$path/"); continue }
                if (!lower.add(path.lowercase())) throw ArchiveException("'$path' appears twice")
                if (digests.size >= limits.maxEntries) throw ArchiveException("more than ${limits.maxEntries} files")
                val size = child.length()
                if (size > limits.maxFileBytes) throw ArchiveException("'$path' is larger than ${limits.maxFileBytes} bytes")
                total += size
                if (total > limits.maxTotalBytes) throw ArchiveException("more than ${limits.maxTotalBytes} bytes in all")
                digests[path] = child.inputStream().use { sha256(it) }
            }
        }
        walk(dir, "")
        return PackageContents(dir, digests)
    }

    fun sha256(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
        return hex(md.digest())
    }

    fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    internal fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private fun copyCounting(input: InputStream, out: File, max: Long, name: String): Pair<Long, String> {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        var count = 0L
        out.outputStream().use { o ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                count += n
                if (count > max) throw ArchiveException("'$name' goes past the size limit")
                md.update(buf, 0, n)
                o.write(buf, 0, n)
            }
        }
        return count to hex(md.digest())
    }
}
