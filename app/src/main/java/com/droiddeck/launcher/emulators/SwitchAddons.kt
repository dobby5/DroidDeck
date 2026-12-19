package com.droiddeck.launcher.emulators

import java.io.File

/** Switch updates and DLC files, put with the game they belong to. */
object SwitchAddons {
    class Addon(val file: File, val titleId: String, val kind: SwitchTitles.Kind, val version: Long?, val name: String)

    class Split<T>(val games: List<T>, val addons: Map<T, List<Addon>>, val orphans: List<Addon>)

    /**
     * Splits Switch files into games and the updates and DLC of each. [idOf] gives a file's title ID; a file without
     * one is a game. Add-ons whose game isn't among the files are returned as orphans.
     */
    fun <T> split(items: List<T>, fileOf: (T) -> File, idOf: (T) -> String?, nameOf: (T) -> String): Split<T> {
        val games = ArrayList<T>()
        val pending = ArrayList<Pair<String, Addon>>()
        val byBase = LinkedHashMap<String, T>()
        for (item in items) {
            val id = idOf(item)
            val kind = id?.let(SwitchTitles::kind)
            if (id == null || kind == null || kind == SwitchTitles.Kind.BASE) {
                games += item
                if (id != null) byBase.putIfAbsent(SwitchTitles.baseOf(id), item)
                continue
            }
            val file = fileOf(item)
            pending += SwitchTitles.baseOf(id) to Addon(file, id, kind, SwitchTitles.versionFromName(file.name), nameOf(item))
        }
        val addons = LinkedHashMap<T, MutableList<Addon>>()
        val orphans = ArrayList<Addon>()
        for ((base, addon) in pending) {
            val game = byBase[base]
            if (game == null) orphans += addon else addons.getOrPut(game) { ArrayList() } += addon
        }
        val sorted = addons.mapValues { (_, list) ->
            list.sortedWith(compareBy<Addon>({ it.kind != SwitchTitles.Kind.UPDATE }, { -(it.version ?: 0L) }, { it.titleId }))
        }
        return Split(games, sorted, orphans)
    }
}
