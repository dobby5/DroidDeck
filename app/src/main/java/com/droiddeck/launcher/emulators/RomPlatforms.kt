package com.droiddeck.launcher.emulators

import java.io.File

object RomPlatforms {
    class Platform(
        val id: String,
        val name: String,
        val short: String,
        val exts: Set<String>,
        val folders: Set<String>,
        val retroArchCore: String? = null,
        val thumbnails: List<String> = emptyList(),
        /** The file is a text file naming the game, as ES-DE writes them for Vita3K and shadPS4-based emulators. */
        val idFile: Boolean = false,
        /** Shares every extension with another platform, so only a folder named after it picks it. */
        val folderOnly: Boolean = false,
    )

    private fun core(name: String) = "${name}_libretro_android.so"

    val all: List<Platform> = listOf(
        Platform("nes", "Nintendo Entertainment System", "NES", setOf("nes", "fds", "unf", "unif"),
            setOf("nes", "famicom", "fds"), core("mesen"), listOf("Nintendo_-_Nintendo_Entertainment_System")),
        Platform("snes", "Super Nintendo", "SNES", setOf("sfc", "smc", "fig", "swc", "bs"),
            setOf("snes", "sfc", "superfamicom", "supernintendo", "supernes"), core("snes9x"), listOf("Nintendo_-_Super_Nintendo_Entertainment_System")),
        Platform("n64", "Nintendo 64", "N64", setOf("n64", "z64", "v64"),
            setOf("n64", "nintendo64"), core("mupen64plus_next_gles3"), listOf("Nintendo_-_Nintendo_64")),
        Platform("gb", "Game Boy", "Game Boy", setOf("gb"), setOf("gb", "gameboy"), core("gambatte"), listOf("Nintendo_-_Game_Boy")),
        Platform("gbc", "Game Boy Color", "GBC", setOf("gbc"), setOf("gbc", "gameboycolor"), core("gambatte"), listOf("Nintendo_-_Game_Boy_Color")),
        Platform("gba", "Game Boy Advance", "GBA", setOf("gba"), setOf("gba", "gameboyadvance"), core("mgba"), listOf("Nintendo_-_Game_Boy_Advance")),
        Platform("nds", "Nintendo DS", "DS", setOf("nds", "dsi"), setOf("nds", "ds", "nintendods"), core("melonds"), listOf("Nintendo_-_Nintendo_DS")),
        Platform("n3ds", "Nintendo 3DS", "3DS", setOf("3ds", "cci", "cxi", "cia", "3dsx", "zcci", "zcxi", "z3dsx"),
            setOf("3ds", "n3ds", "nintendo3ds"), "azahar_libretro.so", listOf("Nintendo_-_Nintendo_3DS")),
        Platform("gc", "GameCube", "GameCube", setOf("iso", "rvz", "gcz", "ciso", "gcm", "dol"),
            setOf("gc", "gamecube", "ngc"), core("dolphin"), listOf("Nintendo_-_GameCube")),
        Platform("wii", "Wii", "Wii", setOf("iso", "rvz", "gcz", "ciso", "wbfs", "wad", "wia"),
            setOf("wii"), core("dolphin"), listOf("Nintendo_-_Wii")),
        Platform("wiiu", "Wii U", "Wii U", setOf("wua", "wud", "wux", "rpx"), setOf("wiiu"), null, listOf("Nintendo_-_Wii_U")),
        Platform("switch", "Nintendo Switch", "Switch", setOf("nsp", "xci", "nsz", "xcz", "nca", "nro", "nso", "nup"),
            setOf("switch", "nsw", "nintendoswitch")),
        Platform("switch2", "Nintendo Switch 2", "Switch 2", setOf("nsp", "xci", "nsz", "xcz", "nca", "nro", "nso", "nup"),
            setOf("switch2", "ns2", "nintendoswitch2"), folderOnly = true),
        Platform("psx", "PlayStation", "PS1", setOf("cue", "chd", "pbp", "m3u", "ecm", "img", "bin", "iso", "toc", "mds"),
            setOf("psx", "ps1", "playstation", "playstation1"), core("pcsx_rearmed"), listOf("Sony_-_PlayStation")),
        Platform("ps2", "PlayStation 2", "PS2", setOf("iso", "chd", "cso", "gz", "isz", "zso"),
            setOf("ps2", "playstation2"), core("pcsx2"), listOf("Sony_-_PlayStation_2")),
        Platform("ps3", "PlayStation 3", "PS3", setOf("iso", "pkg"), setOf("ps3", "playstation3"), null, listOf("Sony_-_PlayStation_3")),
        Platform("psp", "PlayStation Portable", "PSP", setOf("iso", "cso", "pbp", "chd", "prx"),
            setOf("psp", "playstationportable"), core("ppsspp"), listOf("Sony_-_PlayStation_Portable")),
        Platform("psvita", "PlayStation Vita", "PS Vita", setOf("psvita", "vpk"), setOf("psvita", "vita", "playstationvita"),
            null, listOf("Sony_-_PlayStation_Vita"), idFile = true),
        Platform("ps4", "PlayStation 4", "PS4", setOf("ps4"), setOf("ps4", "playstation4"), idFile = true),
        Platform("xbox360", "Xbox 360", "Xbox 360", setOf("iso", "xex", "zar", "god"), setOf("xbox360", "x360"), null, listOf("Microsoft_-_Xbox_360")),
        Platform("megadrive", "Mega Drive / Genesis", "Mega Drive", setOf("md", "gen", "smd", "bin", "68k", "sgd"),
            setOf("megadrive", "genesis", "md"), core("genesis_plus_gx"), listOf("Sega_-_Mega_Drive_-_Genesis")),
        Platform("mastersystem", "Master System", "Master System", setOf("sms"), setOf("mastersystem", "sms", "markiii"),
            core("genesis_plus_gx"), listOf("Sega_-_Master_System_-_Mark_III")),
        Platform("gamegear", "Game Gear", "Game Gear", setOf("gg"), setOf("gamegear", "gg"), core("genesis_plus_gx"), listOf("Sega_-_Game_Gear")),
        Platform("dreamcast", "Dreamcast", "Dreamcast", setOf("gdi", "cdi", "chd", "cue"), setOf("dreamcast", "dc"),
            core("flycast"), listOf("Sega_-_Dreamcast")),
        Platform("saturn", "Saturn", "Saturn", setOf("cue", "chd", "ccd", "mds"), setOf("saturn", "segasaturn"),
            core("yabasanshiro"), listOf("Sega_-_Saturn")),
    )

    private val byId = all.associateBy { it.id }

    fun byId(id: String?): Platform? = id?.let(byId::get)

    // Also used for files that are not games, or by more systems than are listed here.
    private val AMBIGUOUS = setOf("gz", "img", "dol", "prx", "pkg", "toc", "mds", "ccd", "god", "bin", "iso", "chd", "cue")

    /** Extensions only one platform uses; a file with one of them is that platform's wherever it lies. */
    val uniqueExts: Map<String, Platform> = all.filter { !it.folderOnly }.flatMap { p -> p.exts.map { it to p } }
        .filter { it.first !in AMBIGUOUS }
        .groupBy({ it.first }, { it.second }).filterValues { it.size == 1 }.mapValues { it.value.single() }

    private val byFolder: Map<String, Platform> = all.flatMap { p -> p.folders.map { it to p } }.toMap()

    fun folderKey(name: String): String = name.lowercase().filter { it.isLetterOrDigit() }

    fun forFolder(name: String): Platform? = byFolder[folderKey(name)]

    val folderHints: Set<String> get() = byFolder.keys

    /**
     * The platform of [file] given the folders between the ROM folder and it, nearest last. A folder named after a
     * platform decides when the file's extension fits that platform; otherwise only an extension no other platform
     * uses does.
     */
    fun detect(file: File, folders: List<String>): Platform? {
        val ext = file.extension.lowercase()
        if (ext.isEmpty()) return null
        for (folder in folders.asReversed()) {
            val hinted = forFolder(folder) ?: continue
            return hinted.takeIf { ext in it.exts }
        }
        return uniqueExts[ext]
    }

    fun knownExt(ext: String): Boolean = all.any { ext.lowercase() in it.exts }
}
