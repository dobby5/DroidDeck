package com.droiddeck.addons.storage

import com.droiddeck.addons.format.Json
import java.io.File
import java.io.IOException

class QuotaException(message: String) : IOException(message)

/** An add-on's key-value data in one JSON file, written whole and atomically on each change. */
class KeyValueStore(private val file: File, private val quotaBytes: Int = 1 shl 20) {
    private var data: Map<String, Any?>? = null

    @Synchronized
    fun all(): Map<String, Any?> = data ?: (if (file.isFile) Json.parseObject(file.readText()) else emptyMap()).also { data = it }

    fun get(key: String): Any? = all()[key]

    fun keys(): List<String> = all().keys.sorted()

    @Synchronized
    fun set(key: String, value: Any?) {
        require(key.isNotEmpty() && key.length <= 200) { "keys must be 1–200 characters" }
        val next = if (value == null) all() - key else all() + (key to Json.normalize(value))
        write(next)
    }

    @Synchronized
    fun remove(key: String) = set(key, null)

    @Synchronized
    fun clear() = write(emptyMap())

    private fun write(next: Map<String, Any?>) {
        val text = Json.encode(next)
        if (text.length > quotaBytes) throw QuotaException("key-value data would exceed $quotaBytes bytes")
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) throw IOException("cannot write ${file.name}")
        }
        data = next
    }
}
