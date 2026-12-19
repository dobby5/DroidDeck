package com.droiddeck.addons.locale

import com.droiddeck.addons.format.Json
import com.droiddeck.addons.format.PackageContents
import com.droiddeck.addons.ui.Values

/**
 * An add-on's translations: `locales/<language>.json`, each a flat object of keys to text. `{1}`, `{2}` … take
 * arguments; a key with `.one` and `.other` variants picks one by its first argument.
 */
class Locales(private val tables: Map<String, Map<String, String>>, private val default: String) {
    val languages: Set<String> get() = tables.keys

    /** Keys of the default language, which every other language falls back to. */
    val keys: Set<String> get() = tables[default].orEmpty().keys.map { it.removeSuffix(".one").removeSuffix(".other") }.toSet()

    /** A translator for the first of [preferred] (`de-AT`, `de`, …) the add-on has, falling back to its default. */
    fun translator(preferred: List<String>): Translator {
        val chain = preferred.flatMap { tag -> listOf(tag, tag.replace('_', '-'), tag.substringBefore('-').substringBefore('_')) }
            .distinct().mapNotNull { tables[it] } + listOfNotNull(tables[default])
        return Translator(chain.distinct())
    }

    companion object {
        private val NAME = Regex("locales/([a-z]{2,3}([-_][A-Za-z0-9]{2,8})?)\\.json")
        const val MAX_ENTRIES = 5000

        fun load(contents: PackageContents, default: String): Locales = load(contents.digests.keys, contents::text, default)

        /** Reads `locales/<language>.json` among [paths] through [read]. */
        fun load(paths: Collection<String>, read: (String) -> String?, default: String): Locales {
            val tables = paths.mapNotNull { path ->
                val lang = NAME.matchEntire(path)?.groupValues?.get(1) ?: return@mapNotNull null
                val map = Json.parseObject(read(path) ?: return@mapNotNull null)
                require(map.size <= MAX_ENTRIES) { "$path has more than $MAX_ENTRIES entries" }
                lang to map.mapValues { (k, v) -> v as? String ?: throw IllegalArgumentException("$path: '$k' must be text") }
            }.toMap()
            return Locales(tables, default)
        }
    }
}

class Translator(private val chain: List<Map<String, String>>) {
    fun has(key: String) = chain.any { key in it || "$key.other" in it }

    fun text(key: String, args: List<Any?> = emptyList()): String {
        val count = (args.firstOrNull() as? Number)?.toDouble()
        val variant = if (count != null) (if (count == 1.0) "$key.one" else "$key.other") else null
        val raw = variant?.let { v -> chain.firstNotNullOfOrNull { it[v] } } ?: chain.firstNotNullOfOrNull { it[key] } ?: return key
        return format(raw, args)
    }

    /** Resolves `@locale:key`; other text stays as it is. */
    fun resolve(text: String): String = if (text.startsWith(PREFIX)) text(text.removePrefix(PREFIX)) else text

    companion object {
        const val PREFIX = "@locale:"
        // Android's ICU engine rejects an unescaped closing brace.
        private val ARG = Regex("\\{(\\d)\\}")

        fun format(raw: String, args: List<Any?>) = ARG.replace(raw) { m ->
            args.getOrNull(m.groupValues[1].toInt() - 1)?.let(Values::text) ?: m.value
        }
    }
}
