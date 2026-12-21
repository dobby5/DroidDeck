package com.droiddeck.addons.storage

import com.droiddeck.addons.format.PackagePaths
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * An add-on's own folder. Paths are relative and pass [PackagePaths], so nothing outside [root] is reachable; all files
 * together stay under [quotaBytes].
 */
class FileSandbox(val root: File, private val quotaBytes: Long = 64L shl 20) {
    fun resolve(path: String): File {
        if (path.isEmpty()) return root
        if (!PackagePaths.valid(path)) throw IOException("invalid path '$path'")
        val f = File(root, path)
        val base = root.canonicalPath + File.separator
        if (!f.canonicalPath.startsWith(base)) throw IOException("'$path' leaves the add-on's folder")
        return f
    }

    fun exists(path: String) = resolve(path).exists()

    fun size(path: String): Long = resolve(path).takeIf { it.isFile }?.length() ?: 0L

    fun read(path: String, maxBytes: Int = 8 shl 20): String {
        val f = resolve(path)
        if (!f.isFile) throw IOException("'$path' does not exist")
        if (f.length() > maxBytes) throw IOException("'$path' is larger than $maxBytes bytes")
        return f.readText()
    }

    fun write(path: String, text: String) = put(path, text.toByteArray(), append = false)

    fun append(path: String, text: String) = put(path, text.toByteArray(), append = true)

    fun writeBytes(path: String, bytes: ByteArray) = put(path, bytes, append = false)

    fun list(path: String = ""): List<Map<String, Any?>> {
        val dir = resolve(path)
        return dir.listFiles().orEmpty().sortedBy { it.name }.map {
            mapOf("name" to it.name, "folder" to it.isDirectory, "size" to if (it.isFile) it.length() else 0L, "modified" to it.lastModified())
        }
    }

    fun delete(path: String): Boolean {
        if (path.isEmpty()) throw IOException("cannot delete the add-on's folder itself")
        return resolve(path).deleteRecursively()
    }

    fun usage(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    @Synchronized
    private fun put(path: String, bytes: ByteArray, append: Boolean) {
        val f = resolve(path)
        val old = if (f.isFile) f.length() else 0L
        val grown = usage() - (if (append) 0 else old) + bytes.size
        if (grown > quotaBytes) throw QuotaException("the add-on's files would exceed $quotaBytes bytes")
        f.parentFile?.mkdirs()
        if (append) {
            f.appendBytes(bytes)
            return
        }
        // A program the add-on runs may read the file at any moment, so it never sees half of it.
        val staged = File(f.parentFile, ".${f.name}.${System.nanoTime()}.tmp")
        try {
            staged.writeBytes(bytes)
            Files.move(staged.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            staged.delete()
        }
    }
}
