package com.droiddeck.addons.script

import com.droiddeck.addons.format.Json

/** The line part of a version 3 source map: for each line of a compiled file, the source file and line it came from. */
internal class SourceMap private constructor(private val lines: List<Pair<String, Int>?>) {
    /** The source file and 1-based line of 1-based compiled [line]. */
    fun original(line: Int): Pair<String, Int>? = lines.getOrNull(line - 1)

    companion object {
        /** Reads the map of the compiled file at [file], a package path; source paths are made relative to the package. */
        fun parse(file: String, text: String): SourceMap? {
            val json = Json.parse(text) as? Map<*, *> ?: return null
            if (json["version"] != 3L) return null
            val dir = file.substringBeforeLast('/', "")
            val root = (json["sourceRoot"] as? String).orEmpty()
            val sources = (json["sources"] as? List<*>).orEmpty().map { normalize(dir, root + (it as? String).orEmpty()) }
            val mappings = json["mappings"] as? String ?: return null
            var source = 0
            var originalLine = 0
            val lines = mappings.split(';').map { group ->
                var first: Pair<String, Int>? = null
                for (segment in group.split(',')) {
                    if (segment.isEmpty()) continue
                    val fields = decode(segment) ?: return null
                    if (fields.size >= 4) {
                        source += fields[1]
                        originalLine += fields[2]
                        if (first == null) first = sources.getOrNull(source)?.let { it to originalLine + 1 }
                    }
                }
                first
            }
            return SourceMap(lines)
        }

        private fun normalize(dir: String, path: String): String {
            val parts = ArrayList<String>()
            for (s in (if (dir.isEmpty()) path else "$dir/$path").split('/')) {
                when (s) {
                    "", "." -> {}
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                    else -> parts += s
                }
            }
            return parts.joinToString("/")
        }

        private const val DIGITS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

        /** The base64 VLQ numbers of one segment. */
        private fun decode(segment: String): List<Int>? {
            val out = ArrayList<Int>(5)
            var value = 0
            var shift = 0
            for (c in segment) {
                val digit = DIGITS.indexOf(c).takeIf { it >= 0 } ?: return null
                value += (digit and 31) shl shift
                if (digit and 32 != 0) {
                    shift += 5
                    if (shift > 30) return null
                } else {
                    out += if (value and 1 == 1) -(value ushr 1) else value ushr 1
                    value = 0
                    shift = 0
                }
            }
            return out
        }
    }
}
