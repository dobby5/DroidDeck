package com.droiddeck.launcher.emulators

import java.io.File

/** Finds the games in the ROM folders and the platform of each. */
object RomScan {
    class Found(
        val file: File,
        val platform: RomPlatforms.Platform,
        val folder: RomFolders.Folder,
        val guestPath: String,
        /** A PS3 game folder (PS3_GAME inside) rather than a file. */
        val directory: Boolean = false,
    )

    private val SKIPPED = setOf("bios", "firmware", "saves", "states", "screenshots", "cheats", "patches", "textures", "shaders")
    private val SHEETS = setOf("cue", "gdi", "m3u", "ccd")
    private const val MAX_DEPTH = 5

    fun scan(folders: List<RomFolders.Folder>): List<Found> = folders.filter { it.reachable }.flatMap(::scan)

    fun scan(folder: RomFolders.Folder): List<Found> {
        val root = folder.file
        val out = ArrayList<Found>()
        root.walkTopDown().maxDepth(MAX_DEPTH)
            .onEnter { dir -> dir == root || (!dir.name.startsWith(".") && dir.name.lowercase() !in SKIPPED && !File(dir.parentFile, "PS3_GAME").isDirectory) }
            .filter { it.isDirectory }
            .forEach { dir -> scanDir(root, dir, folder, out) }
        return out
    }

    private fun scanDir(root: File, dir: File, folder: RomFolders.Folder, out: MutableList<Found>) {
        val segments = dir.relativeTo(root).path.split('/', '\\').filter { it.isNotEmpty() }
        if (dir != root && File(dir, "PS3_GAME").isDirectory) {
            out += Found(dir, RomPlatforms.byId("ps3")!!, folder, guest(folder, root, dir), directory = true)
            return
        }
        val files = dir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }?.sortedBy { it.name.lowercase() }.orEmpty()
        if (files.isEmpty()) return
        val parts = files.filter { it.extension.lowercase() in SHEETS }.flatMap(::sheetParts).toSet()
        for (f in files) {
            val ext = f.extension.lowercase()
            if (f.name.lowercase() in parts) continue
            if (ext == "bin" && files.any { it.name.equals(f.nameWithoutExtension + ".cue", ignoreCase = true) }) continue
            if ((ext == "img" || ext == "sub") && files.any { it.name.equals(f.nameWithoutExtension + ".ccd", ignoreCase = true) }) continue
            val platform = RomPlatforms.detect(f, segments) ?: continue
            out += Found(f, platform, folder, guest(folder, root, f))
        }
    }

    private fun guest(folder: RomFolders.Folder, root: File, file: File): String {
        val rel = file.relativeTo(root).path.replace('\\', '/')
        return if (rel.isEmpty()) folder.guest else "${folder.guest}/$rel"
    }

    internal fun sheetParts(sheet: File): List<String> = runCatching {
        if (sheet.length() > 64 * 1024) return emptyList()
        sheet.readLines().mapNotNull { line ->
            val t = line.trim()
            when (sheet.extension.lowercase()) {
                "cue" -> Regex("^FILE\\s+\"([^\"]+)\"", RegexOption.IGNORE_CASE).find(t)?.groupValues?.get(1)
                    ?: Regex("^FILE\\s+(\\S+)", RegexOption.IGNORE_CASE).find(t)?.groupValues?.get(1)
                "gdi" -> Regex("\"([^\"]+)\"").find(t)?.groupValues?.get(1) ?: t.split(Regex("\\s+")).getOrNull(4)
                "ccd" -> null
                else -> t.takeIf { it.isNotEmpty() && !it.startsWith("#") }
            }
        }.map { File(it.replace('\\', '/')).name.lowercase() }
    }.getOrDefault(emptyList())

    fun displayTitle(name: String): String =
        name.replace(Regex("\\s*[(\\[][^)\\]]*[)\\]]"), "").replace('_', ' ').trim().ifEmpty { name }
}
