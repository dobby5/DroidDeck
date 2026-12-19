package com.droiddeck.launcher.frontend

import android.content.Context
import com.droiddeck.launcher.R
import com.droiddeck.launcher.runtime.LinuxRuntime
import com.droiddeck.launcher.session.GameStorage
import com.droiddeck.launcher.session.SessionPrefs
import com.droiddeck.launcher.session.SteamLibraries
import com.droiddeck.launcher.stores.steam.SteamClient
import com.droiddeck.launcher.session.SecondaryLibrary
import java.io.File

object Library {
    class SteamGame(
        val appId: Int, val name: String, val art: File?, val library: String, val gameId: Long = appId.toLong(),
        val hero: File? = null, val lastPlayed: Long = 0L,
        val gameFiles: File? = null, val protonPrefix: File? = null,
        val icon: File? = null,
        val source: String = SOURCE_STEAM,
        val storeId: String? = null,
        val logo: File? = null,
        val installedAt: Long = 0L,
        val soundtrack: Boolean = false,
        internal val addedShortcutOrigin: String? = null,
    ) {
        fun withArt(art: File?, hero: File?, icon: File?, logo: File? = this.logo) =
            SteamGame(appId, name, art, library, gameId, hero, lastPlayed, gameFiles, protonPrefix, icon, source, storeId, logo, installedAt, soundtrack, addedShortcutOrigin)

        val gameIdString: String get() = java.lang.Long.toUnsignedString(gameId)
        val launchKey: String get() = if (storeId != null) "$source:$storeId" else gameIdString
        val profileKey: String get() = when {
            source == com.droiddeck.launcher.stores.Store.BATTLENET.id -> com.droiddeck.launcher.runtime.BattleNet.APP_ID.toString()
            library == ADDED -> java.lang.Integer.toUnsignedString(appId)
            else -> appId.toString()
        }
    }
    const val ADDED = "added"
    private const val PLAYED = "added_games_played"
    const val EPIC_LAUNCHER = "epic-launcher"
    const val EPIC_LAUNCHER_NAME = "Epic Games Launcher"
    const val BATTLENET_LAUNCHER = "battlenet-launcher"
    const val XBOX_CLOUD = "xbox-cloud"
    const val SOURCE_STEAM = "steam"
    const val SOURCE_COLLECTION = "collection"

    class Rom(
        val name: String, val hostPath: File, val guestPath: String, val emulatorId: String, val art: File? = null,
        val platform: String? = null,
        /** The ROM folder that holds it. */
        val folder: String? = null,
        val titleId: String? = null,
        val addons: List<com.droiddeck.launcher.emulators.SwitchAddons.Addon> = emptyList(),
        /** Only this emulator can start it: a DroidPlay port, or a game RPCS3 installed to its own drive. */
        val owner: String? = null,
        val artUrl: String? = null,
    ) {
        /** Stable across scans, for favourites and the library's keys. */
        val id: String by lazy {
            val source = if (owner == "droidplay" && titleId != null) "droidplay:$titleId" else hostPath.absolutePath
            java.security.MessageDigest.getInstance("SHA-1").digest(source.toByteArray())
                .take(8).joinToString("") { "%02x".format(it) }
        }
        val isFile: Boolean get() = owner != "droidplay"

        fun with(emulatorId: String = this.emulatorId, art: File? = this.art, addons: List<com.droiddeck.launcher.emulators.SwitchAddons.Addon> = this.addons) =
            Rom(name, hostPath, guestPath, emulatorId, art, platform, folder, titleId, addons, owner, artUrl)
    }

    class Emulator(
        val id: String, val name: String, val system: String, val program: String, val installed: Boolean, val games: List<Rom>,
        val containerPlatforms: Set<String> = emptySet(),
        val android: com.droiddeck.launcher.emulators.AndroidEmulators.App? = null,
        val androidInstalled: com.droiddeck.launcher.emulators.AndroidEmulators.Installed? = null,
        val androidUpdate: com.droiddeck.launcher.emulators.EmulatorReleases.Release? = null,
        val containerUpdate: String? = null,
    ) {
        val systemRes: Int get() = if (id == "retroarch" || android?.frontend == true) R.string.content_system_many else 0
        val iconRes: Int get() = when (id) {
            "rpcs3" -> R.drawable.emu_rpcs3; "armsx2" -> R.drawable.emu_pcsx2; "dolphin" -> R.drawable.emu_dolphin
            "duckstation" -> R.drawable.emu_duckstation; "melonds" -> R.drawable.emu_melonds; "cemu" -> R.drawable.emu_cemu
            "ppsspp" -> R.drawable.emu_ppsspp; "retroarch" -> R.drawable.emu_retroarch; else -> R.drawable.emu_generic
        }
        /** Whether it has a drawable of its own; others show their app icon or the catalog's logo. */
        val ownIcon: Boolean get() = iconRes != R.drawable.emu_generic
        val iconUrl: String? get() = android?.icon
        val hasContainer: Boolean get() = program.isNotEmpty()
        val anyInstalled: Boolean get() = installed || androidInstalled != null
        val platforms: Set<String> get() = containerPlatforms + android?.platforms.orEmpty().filter { it != "*" }

        fun runsInContainer(rom: Rom): Boolean = hasContainer && rom.platform in containerPlatforms && rom.owner.let { it == null || it == id }
        fun runsOnAndroid(rom: Rom): Boolean = android != null && rom.owner.let { it == null || it == id } &&
            (rom.owner == id || (android.bundled == null && android.accepts(rom.platform, rom.hostPath.extension)))
    }

    private val NOT_GAMES = setOf(
        858280,
        961940,
        993090,
        1054830,
        1070560,
        1113280,
        1161040,
        1245040,
        1391110,
        1420170,
        1493710,
        1580130,
        1628350,
        1826330,
        1887720,
        2180100,
        228980,
        2348590,
        2805730,
        3029110,
        3127680,
        3658110,
        4183110,
        4185400,
        4427310,
        4628710,
        4628740,
        4690330,
    )
    private val STEAM_CAPSULES = listOf("library_capsule.jpg", "library_600x900.jpg")
    private val STEAM_HEROES = listOf("library_hero.jpg")
    internal val STEAM_LOGOS = listOf("logo.png")
    private val STEAM_ICON = Regex("[a-fA-F0-9]{40}\\.(jpg|png)")
    private val NAME = Regex("^\\s*\"name\"\\s*\"([^\"]*)\"", RegexOption.MULTILINE)
    private val STATE = Regex("^\\s*\"StateFlags\"\\s*\"(\\d+)\"", RegexOption.MULTILINE)
    private val LAST_PLAYED = Regex("^\\s*\"LastPlayed\"\\s*\"(\\d+)\"", RegexOption.MULTILINE)
    private val PRIVATE_APPS = Regex("\"PrivateApps_\\d+\"\\s*\"\\[([^\\]]*)\\]\"")
    private val INSTALL_DIR = Regex("^\\s*\"installdir\"\\s*\"([^\"]*)\"", RegexOption.MULTILINE)

    internal fun steamLibraries(context: Context, arch: String = SessionPrefs.activeSteamClientArch(context)): List<Pair<File, String>> {
        val root = SessionPrefs.steamRoot(context, arch)
        val card = GameStorage.effective(context)
        val added = SteamLibraries.list(context).filter { it.host.isDirectory }
        val configured = if (arch == SteamClient.X86_64) {
            listOfNotNull(root to "internal", card?.let { File(it.path, GameStorage.X64_CARD_DIR) to it.label }) +
                added.map { it.x64Host to it.label }
        } else {
            listOfNotNull(root to "internal", card?.let { File(it.path) to it.label }) +
                added.map { it.host to it.label } + GameStorage.gamesFolderLibraries(context).map { it.host to it.label }
        }
        // Include folders created in Steam Storage itself. Shared games are read from the owning
        // client below, rather than treating the synthetic symlink view as the source of truth.
        val registered = SteamClient.libraries(context, arch).filter { !it.sharedView && it.host.isDirectory }
            .map { it.host to it.label.ifBlank { File(it.guest).name } }
        return (configured + registered).distinctBy { SteamLibraries.canonical(it.first) }
    }

    fun protonPrefix(
        context: Context, appId: Long, preferredLibrary: File? = null,
        libraries: List<File> = steamLibraries(context).map { it.first },
    ): File? {
        val ids = listOf(appId.toString(), java.lang.Integer.toString(appId.toInt())).distinct()
        return prefixRoots(context, libraries, preferredLibrary).asSequence()
            .flatMap { root -> ids.asSequence().map { id -> File(root, "steamapps/compatdata/$id/pfx") } }
            .firstOrNull { it.isDirectory }
    }

    fun compatdataDirs(context: Context, libraries: List<File> = steamLibraries(context).map { it.first }): List<File> =
        prefixRoots(context, libraries).map { File(it, "steamapps/compatdata") }.filter { it.isDirectory }

    private fun prefixRoots(context: Context, libraries: List<File>, preferredLibrary: File? = null): List<File> {
        val secondary = libraries.drop(1).mapNotNull { runCatching { it.canonicalPath }.getOrNull() }.toSet()
        fun prefixRoot(root: File): File = if (runCatching { root.canonicalPath }.getOrNull() in secondary)
            SecondaryLibrary.privateRoot(context.filesDir, root).takeIf { File(it, "steamapps/compatdata").isDirectory } ?: root
            else root
        return (listOfNotNull(preferredLibrary) + libraries).map(::prefixRoot)
            .distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
    }

    fun soundtracks(context: Context, arch: String = SessionPrefs.activeSteamClientArch(context)): List<SteamGame> =
        steamGames(context, arch = arch, withShared = false, soundtracks = true, soundtracksOnly = true)

    fun steamGames(
        context: Context, strictRead: Boolean = false, arch: String = SessionPrefs.activeSteamClientArch(context),
        withShared: Boolean = true, soundtracks: Boolean = false, soundtracksOnly: Boolean = false,
        onlyAppIds: Set<Int>? = null,
    ): List<SteamGame> {
        val root = SessionPrefs.steamRoot(context, arch)
        val cache = File(root, "appcache/librarycache")
        val libraries = steamLibraries(context, arch)
        val roots = libraries.map { it.first }
        val out = LinkedHashMap<Int, SteamGame>()
        val seededOrigins by lazy(LazyThreadSafetyMode.NONE) { AddedGames.seededShortcutOrigins(context) }
        for ((library, label) in libraries) {
            val steamapps = File(library, "steamapps")
            val manifests = steamapps.listFiles { f -> f.isFile && f.name.startsWith("appmanifest_") && f.name.endsWith(".acf") }
            if (strictRead && steamapps.isDirectory) check(manifests != null) { context.getString(R.string.game_sync_err_manifests) }
            manifests?.sortedBy { it.name }?.forEach { manifest ->
                    val appId = manifest.name.removePrefix("appmanifest_").removeSuffix(".acf").toIntOrNull() ?: return@forEach
                    if (appId in NOT_GAMES || out.containsKey(appId) ||
                        (onlyAppIds != null && appId !in onlyAppIds)
                    ) return@forEach
                    val text = try { manifest.readText() } catch (e: Exception) { if (strictRead) throw e; return@forEach }
                    val name = NAME.find(text)?.groupValues?.get(1)?.trim().orEmpty()
                    val flags = STATE.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    if (name.isEmpty() || flags and 4 == 0) return@forEach
                    val installDir = INSTALL_DIR.find(text)?.groupValues?.get(1)?.trim()
                        ?.takeIf { it.isNotEmpty() && it != "." && it != ".." && '/' !in it && '\\' !in it }
                    val gameFiles = installDir?.let { File(steamapps, "common/$it").takeIf(File::isDirectory) }
                    // A seeded install can use a guest symlink that Android cannot follow.
                    val addedOrigin = if (installDir == "DroidDeck-$appId") runCatching {
                        java.nio.file.Files.readSymbolicLink(File(steamapps, "common/$installDir").toPath()).toString()
                    }.getOrNull()?.let { seededOrigins[it] } else null
                    val musicFiles = if (gameFiles == null) installDir?.let { File(steamapps, "music/$it").takeIf(File::isDirectory) } else null
                    if (musicFiles != null && !soundtracks) return@forEach
                    if (soundtracksOnly && musicFiles == null) return@forEach
                    val images = SteamCacheImages(File(cache, appId.toString()))
                    val art = images.find(STEAM_CAPSULES)
                    val hero = images.find(STEAM_HEROES)
                    val lastPlayed = LAST_PLAYED.find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                    out[appId] = SteamGameArt.withOverrides(context, SteamGame(
                        appId, name, art ?: musicFiles?.let { Soundtrack.firstCover(context, it) }, label, hero = hero, lastPlayed = lastPlayed,
                        gameFiles = gameFiles ?: musicFiles, soundtrack = musicFiles != null,
                        protonPrefix = protonPrefix(context, appId.toLong(), library, roots),
                        icon = images.icon(),
                        logo = images.find(STEAM_LOGOS),
                        addedShortcutOrigin = addedOrigin,
                    ))
                }
        }
        if (withShared) {
            val other = if (arch == "x86_64") "arm64" else "x86_64"
            val shared = try {
                sharedApps(context, arch) - out.keys
            } catch (e: IllegalStateException) {
                if (strictRead) throw e
                emptySet()
            }
            if (shared.isNotEmpty()) {
                val otherGames = try {
                    steamGames(
                        context,
                        strictRead = strictRead,
                        arch = other,
                        withShared = false,
                        soundtracks = soundtracks,
                        onlyAppIds = shared,
                    )
                } catch (e: Exception) {
                    if (strictRead) throw e
                    emptyList()
                }
                otherGames.forEach { out[it.appId] = it }
            }
        }
        return out.values.toList()
    }

    internal fun sharedApps(context: Context, arch: String): Set<Int> {
        val view = File(LinuxRuntime.rootDir(context), "root/.droiddeck-x64/shared/${if (arch == "x86_64") "arm64" else "x86-64"}/steamapps")
        val entries = view.list()
        if (entries == null) {
            if (!view.exists()) return emptySet()
            throw IllegalStateException("Unable to read the shared Steam library.")
        }
        return entries.mapNotNull {
            Regex("appmanifest_(\\d+)\\.acf").matchEntire(it)?.groupValues?.get(1)?.toIntOrNull()
        }.toSet()
    }

    fun steamLibraryArt(context: Context): List<Pair<Int, File>> {
        val root = SessionPrefs.activeSteamRoot(context)
        val cache = File(root, "appcache/librarycache")
        val concealed = concealedSteamApps(root)
        return cache.listFiles().orEmpty().mapNotNull { dir ->
            val appId = dir.name.toIntOrNull()?.takeIf { it !in NOT_GAMES && it.toLong() !in concealed } ?: return@mapNotNull null
            steamCacheImage(cache, appId, STEAM_CAPSULES)?.let { appId to it }
        }
    }

    internal fun concealedSteamApps(root: File): Set<Long> {
        val config = AddedGames.accountConfig(root) ?: return emptySet()
        val hidden = SteamHidden.read(root)
        val private = runCatching {
            PRIVATE_APPS.find(File(config, "localconfig.vdf").readText())?.groupValues?.get(1)
                ?.split(',')?.mapNotNull { it.trim().toLongOrNull() }?.toSet()
        }.getOrNull().orEmpty()
        return hidden + private
    }

    fun fromSteamClient(g: SteamGame): Boolean = g.library != ADDED && g.source == SOURCE_STEAM

    fun launchableGames(
        context: Context, strictRead: Boolean = false, added: List<AddedGames.Game>? = null,
        arch: String = SessionPrefs.activeSteamClientArch(context),
    ): List<SteamGame> {
        val roots = steamLibraries(context, arch).map { it.first }
        val list = added ?: AddedGames.scan(context)
        var steam = steamGames(context, strictRead, arch)
        val targets = steam.filter(::fromSteamClient).map { SteamGrid.target(it, context) } + list.map { SteamGrid.target(it, context) }
        if (runCatching { SteamGrid.sync(context, targets) }.getOrDefault(false)) steam = steamGames(context, strictRead, arch)
        val claimed = claimedFolders(steam)
        val own = list.filter { g ->
            g.steamAppId != null || claimed.isEmpty() ||
                (runCatching { g.folder.canonicalPath }.getOrDefault(g.folder.absolutePath) !in claimed &&
                    AddedGames.guestPath(context, g.folder).let { it == null || it !in claimed })
        }
        val played = shortcutsLastPlayed(SessionPrefs.steamRoot(context, arch))
        return (steam + own.map { g -> addedGame(context, g, roots, played[g.appId] ?: 0L) }).distinctBy { it.gameId }
    }

    fun recordPlayed(context: Context, game: SteamGame) {
        if (game.library == ADDED) recordPlayed(context, game.gameIdString)
    }

    fun recordPlayed(context: Context, gameId: String) {
        context.getSharedPreferences(PLAYED, Context.MODE_PRIVATE).edit()
            .putLong(gameId, System.currentTimeMillis() / 1000).apply()
    }

    internal fun recordedPlay(context: Context, gameId: Long): Long =
        context.getSharedPreferences(PLAYED, Context.MODE_PRIVATE).getLong(java.lang.Long.toUnsignedString(gameId), 0L)

    internal fun shortcutsLastPlayed(root: File): Map<Long, Long> = runCatching {
        val config = AddedGames.accountConfig(root) ?: return emptyMap()
        val bytes = File(config, "shortcuts.vdf").takeIf { it.isFile }?.readBytes() ?: return emptyMap()
        val vdf = SteamAppInfo.readMap(java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN), null)
        (vdf["shortcuts"] as? Map<*, *>)?.values?.filterIsInstance<Map<*, *>>()?.mapNotNull { s ->
            fun int(key: String) = s.entries.firstOrNull { (it.key as? String).equals(key, ignoreCase = true) }
                ?.let { (it.value as? String)?.toLongOrNull() }?.and(0xFFFFFFFFL)
            val id = int("appid") ?: return@mapNotNull null
            val time = int("LastPlayTime")?.takeIf { it > 0L } ?: return@mapNotNull null
            id to time
        }?.toMap()
    }.getOrNull().orEmpty()

    fun claimedFolders(steam: List<SteamGame>): Set<String> = steam.filter(::fromSteamClient).flatMap { g ->
        val dir = g.gameFiles ?: return@flatMap emptyList()
        listOfNotNull(
            runCatching { dir.canonicalPath }.getOrNull(),
            runCatching { java.nio.file.Files.readSymbolicLink(dir.toPath()).toString() }.getOrNull(),
        )
    }.toSet()

    fun addedGame(
        context: Context, g: AddedGames.Game, roots: List<File> = steamLibraries(context).map { it.first },
        lastPlayed: Long = 0L,
    ): SteamGame =
        AddedGameArt.resolve(context, g).let { art ->
            SteamGame(
                g.steamAppId ?: g.appId.toInt(), g.name, art.portrait ?: art.header, ADDED, g.gameId,
                hero = art.hero ?: art.header, lastPlayed = maxOf(lastPlayed, recordedPlay(context, g.gameId)), gameFiles = g.folder,
                protonPrefix = if (g.source == com.droiddeck.launcher.stores.Store.BATTLENET.id) File(com.droiddeck.launcher.runtime.BattleNet.prefix(context), "pfx").takeIf { it.isDirectory }
                    else if (g.source == com.droiddeck.launcher.stores.Store.UBISOFT.id) File(com.droiddeck.launcher.stores.ubisoft.UbisoftConnect.prefix(context), "pfx").takeIf { it.isDirectory }
                    else protonPrefix(context, g.steamAppId?.toLong() ?: g.appId, libraries = roots),
                icon = art.icon?.takeIf { it.extension.lowercase() != "ico" },
                source = g.source, storeId = g.storeId,
                logo = art.logo,
                installedAt = g.folder.lastModified(),
            )
        }

    internal fun steamCacheImage(cache: File, appId: Int, names: List<String>): File? =
        SteamCacheImages(File(cache, appId.toString())).find(names)

    internal class SteamCacheImages(appDir: File) {
        private val entries = appDir.listFiles().orEmpty()
        private val dirs = listOf(appDir) + entries.filter { it.isDirectory }.sortedBy { it.name }

        fun find(names: List<String>): File? = names.asSequence()
            .flatMap { name -> dirs.asSequence().map { File(it, name) } }
            .firstOrNull { it.isFile && it.length() > 0L }

        fun icon(): File? = find(listOf("icon.jpg", "icon.png"))
            ?: entries.firstOrNull { it.isFile && STEAM_ICON.matches(it.name) }
    }

    private class Spec(val id: String, val name: String, val system: String, val program: String, val platforms: Set<String>, val atPanel: Boolean = false)
    private val specs = listOf(
        Spec("rpcs3", "RPCS3", "PS3", "/opt/appimages/rpcs3.AppImage", setOf("ps3")),
        Spec("armsx2", "ARMSX2", "PS2", "/opt/appimages/armsx2.AppImage", setOf("ps2")),
        Spec("dolphin", "Dolphin", "GameCube / Wii", "/opt/appimages/dolphin.AppImage", setOf("gc", "wii")),
        Spec("duckstation", "DuckStation", "PS1", "/opt/appimages/duckstation.AppImage", setOf("psx")),
        Spec("melonds", "melonDS", "DS", "/opt/appimages/melonds.AppImage", setOf("nds"), atPanel = true),
        Spec("cemu", "Cemu", "Wii U", "/opt/appimages/cemu.AppImage", setOf("wiiu")),
        Spec("ppsspp", "PPSSPP", "PSP", "/usr/local/bin/PPSSPPSDL", setOf("psp")),
        Spec("retroarch", "RetroArch", "many systems", "/usr/bin/retroarch", emptySet()),
        Spec("eden", "Eden", "Switch", "/opt/appimages/eden.AppImage", setOf("switch")),
        Spec("flycast", "Flycast", "Dreamcast", "/opt/appimages/flycast.AppImage", setOf("dreamcast")),
        Spec("azahar", "Azahar", "3DS", "/opt/appimages/azahar.AppImage", setOf("n3ds"), atPanel = true),
    )
    private val installedIds = mapOf(
        "rpcs3" to "rpcs3", "armsx2" to "armsx2", "dolphin" to "dolphin", "duckstation" to "duckstation",
        "melonds" to "melonds", "cemu" to "cemu", "ppsspp" to "emulators", "retroarch" to "emulators",
        "eden" to "eden", "flycast" to "flycast", "azahar" to "azahar",
    )

    /** The emulators that run in the Linux session, by id. */
    val containerIds: List<String> get() = specs.map { it.id }

    fun nameForProgram(program: String?): String? =
        if (program == com.droiddeck.launcher.runtime.FlatpakManager.LAUNCHER || program == com.droiddeck.launcher.runtime.AppImageManager.LAUNCHER ||
            program == com.droiddeck.launcher.runtime.UserApps.SCRIPT_LAUNCHER) {
            com.droiddeck.launcher.session.SessionState.programArgs.firstOrNull()?.let { flatpakNames[it] ?: it.substringAfterLast('.') }
        } else com.droiddeck.launcher.session.NoSteamLaunch.nameFor(program, com.droiddeck.launcher.session.SessionState.programArgs)
            ?: specs.firstOrNull { it.program == program }?.name

    val flatpakNames = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun drawsAtPanel(program: String?): Boolean = specs.any { it.program == program && it.atPanel }

    fun packageId(emulatorId: String): String? = installedIds[emulatorId]

    /** Every ROM in the ROM folders, once, with its platform; Switch updates and DLC are put with their game. */
    fun scanRoms(context: Context, folders: List<com.droiddeck.launcher.emulators.RomFolders.Folder> =
        com.droiddeck.launcher.emulators.RomFolders.list(context)): List<Rom> {
        val found = com.droiddeck.launcher.emulators.RomScan.scan(folders)
        val switchIds = setOf("switch", "switch2")
        val roms = found.map { f ->
            val title = com.droiddeck.launcher.emulators.RomScan.displayTitle(
                if (f.directory) f.file.name else f.file.nameWithoutExtension.removeSuffix(".dec"))
            val switch = f.platform.id in switchIds
            val nup = if (switch && !f.directory && f.file.extension.equals("nup", ignoreCase = true))
                com.droiddeck.launcher.emulators.NupFile.packages(f.file) else emptyList()
            val packed = com.droiddeck.launcher.emulators.NupFile.base(nup)
            val titleId = if (!switch) null else packed?.titleId ?: com.droiddeck.launcher.emulators.SwitchTitles.titleId(f.file)
                ?: com.droiddeck.launcher.emulators.SwitchTitles.idForName(context, if (f.directory) f.file.name else f.file.nameWithoutExtension)
            val listed = titleId?.let { com.droiddeck.launcher.emulators.SwitchTitles.title(context, it)?.name } ?: packed?.name
            val base = titleId?.let(com.droiddeck.launcher.emulators.SwitchTitles::kind) == com.droiddeck.launcher.emulators.SwitchTitles.Kind.BASE
            val name = listed?.takeIf { base || title.isBlank() || title.matches(Regex("(?i)[0-9a-f]{16}")) } ?: title
            val included = nup.filter { it !== packed && it.kind != com.droiddeck.launcher.emulators.SwitchTitles.Kind.BASE }.map {
                com.droiddeck.launcher.emulators.SwitchAddons.Addon(f.file, it.titleId, it.kind, it.version, it.name.orEmpty())
            }
            Rom(name, f.file, f.guestPath, "", art = if (f.directory) File(f.file, "PS3_GAME/ICON0.PNG").takeIf { it.isFile } else null,
                platform = if (switch) com.droiddeck.launcher.emulators.SwitchTitles.platformOf(titleId, f.platform.id) else f.platform.id,
                folder = f.folder.path, titleId = titleId, addons = included)
        }
        val (switch, rest) = roms.partition { it.platform in switchIds }
        val split = com.droiddeck.launcher.emulators.SwitchAddons.split(switch, { it.hostPath }, { it.titleId }, { it.name })
        return rest + split.games.map { g -> split.addons[g]?.let { g.with(addons = g.addons + it) } ?: g }
    }

    private fun droidPlayRoms(context: Context, app: com.droiddeck.launcher.emulators.AndroidEmulators.App,
                              installed: com.droiddeck.launcher.emulators.AndroidEmulators.Installed): List<Rom> {
        val apk = runCatching { File(context.packageManager.getApplicationInfo(installed.pkg, 0).sourceDir) }.getOrNull() ?: return emptyList()
        return com.droiddeck.launcher.emulators.DroidPlayPorts.titleIds(context, installed.pkg, app.bundled ?: "libdmhost_").map { id ->
            val title = com.droiddeck.launcher.emulators.SwitchTitles.title(context, id)
            Rom(title?.name ?: id, apk, "", app.id, platform = com.droiddeck.launcher.emulators.SwitchTitles.platformOf(id, "switch"),
                titleId = id, owner = app.id, artUrl = title?.iconUrl)
        }
    }

    fun emulators(
        context: Context,
        desktop: List<com.droiddeck.launcher.runtime.DesktopCatalog.Entry>? = null,
        installedPackage: (String) -> Boolean,
    ): List<Emulator> {
        val apps = com.droiddeck.launcher.emulators.AndroidEmulators.catalog(context)
        val onDevice = apps.associate { it.id to com.droiddeck.launcher.emulators.AndroidEmulators.installed(context, it) }
        val roms = scanRoms(context).toMutableList()
        roms += rpcs3Installed(context)
        for (app in apps) {
            val installed = onDevice[app.id] ?: continue
            if (app.bundled != null) roms += droidPlayRoms(context, app, installed)
        }
        val withArt = roms.map { g -> if (g.art != null) g else CoverArt.cached(context, g)?.let { g.with(art = it) } ?: g }
        val ids = (specs.map { it.id } + apps.map { it.id }).distinct()
        val packages = desktop ?: runCatching { com.droiddeck.launcher.runtime.DesktopCatalog.bundled(context) }.getOrDefault(emptyList())
        return ids.map { id ->
            val spec = specs.firstOrNull { it.id == id }
            val app = apps.firstOrNull { it.id == id }
            val installed = onDevice[id]
            val shell = Emulator(id, spec?.name ?: app!!.name, spec?.system ?: app!!.platforms.joinToString(" / ") {
                com.droiddeck.launcher.emulators.RomPlatforms.byId(it)?.short ?: it },
                spec?.program.orEmpty(), spec != null && installedPackage(installedIds.getValue(id)), emptyList(),
                spec?.platforms.orEmpty(), app, installed)
            val games = withArt.filter { shell.runsInContainer(it) || shell.runsOnAndroid(it) }.map { it.with(emulatorId = id) }
            val containerUpdate = if (spec != null && shell.installed) {
                packages.firstOrNull { it.id == installedIds[id] }?.let { com.droiddeck.launcher.emulators.ContainerEmulatorUpdates.available(context, it) }
            } else null
            Emulator(shell.id, shell.name, shell.system, shell.program, shell.installed, games, shell.containerPlatforms, app, installed,
                app?.let { com.droiddeck.launcher.emulators.AndroidEmulatorUpdates.available(context, it, installed) }, containerUpdate)
        }
    }

    /** Each ROM once, given to the emulator that starts it: the player's choice for its platform, else the first installed one. */
    fun libraryRoms(context: Context, emulators: List<Emulator>): List<Rom> {
        val seen = LinkedHashMap<String, Rom>()
        for (e in emulators) for (g in e.games) seen.putIfAbsent(g.id, g)
        return seen.values.map { rom -> preferredEmulator(context, emulators, rom)?.let { rom.with(emulatorId = it.id) } ?: rom }
    }

    fun emulatorsFor(emulators: List<Emulator>, rom: Rom): List<Emulator> =
        emulators.filter { e -> e.games.any { it.id == rom.id } }

    fun preferredEmulator(context: Context, emulators: List<Emulator>, rom: Rom): Emulator? {
        val able = emulatorsFor(emulators, rom)
        rom.owner?.let { owner -> return able.firstOrNull { it.id == owner } }
        val chosen = rom.platform?.let { com.droiddeck.launcher.emulators.EmulatorChoices.platformEmulator(context, it) }
        return able.firstOrNull { it.id == chosen }
            ?: able.firstOrNull { it.anyInstalled && it.android?.frontend != true }
            ?: able.firstOrNull { it.android?.frontend != true } ?: able.firstOrNull()
    }

    private fun rpcs3Installed(context: Context): List<Rom> {
        val hdd = File(LinuxRuntime.rootDir(context), "root/.config/rpcs3/dev_hdd0/game")
        return hdd.listFiles { f -> f.isDirectory }?.sortedBy { it.name }?.mapNotNull { dir ->
            val eboot = File(dir, "USRDIR/EBOOT.BIN")
            val sfo = File(dir, "PARAM.SFO")
            if (!eboot.isFile || !sfo.isFile) return@mapNotNull null
            val fields = readSfo(sfo)
            if (fields["CATEGORY"]?.let { it == "HG" || it == "DG" || it == "GD" } == false) return@mapNotNull null
            val title = fields["TITLE"]?.trim()?.takeIf { it.isNotEmpty() } ?: dir.name
            Rom(title, eboot, "/root/.config/rpcs3/dev_hdd0/game/${dir.name}/USRDIR/EBOOT.BIN", "rpcs3",
                art = File(dir, "ICON0.PNG").takeIf { it.isFile }, platform = "ps3", owner = "rpcs3")
        } ?: emptyList()
    }

    private fun readSfo(file: File): Map<String, String> {
        val out = HashMap<String, String>()
        try {
            val b = file.readBytes()
            if (b.size < 20 || b[0] != 0.toByte() || b[1] != 'P'.code.toByte()) return out
            fun u32(at: Int) = (b[at].toInt() and 0xff) or ((b[at + 1].toInt() and 0xff) shl 8) or ((b[at + 2].toInt() and 0xff) shl 16) or ((b[at + 3].toInt() and 0xff) shl 24)
            fun u16(at: Int) = (b[at].toInt() and 0xff) or ((b[at + 1].toInt() and 0xff) shl 8)
            val keys = u32(8); val data = u32(12); val count = u32(16)
            for (i in 0 until count) {
                val e = 20 + i * 16
                if (e + 16 > b.size) break
                val keyOff = u16(e); val fmt = u16(e + 2); val len = u32(e + 4); val dataOff = u32(e + 12)
                val keyStart = keys + keyOff
                var keyEnd = keyStart
                while (keyEnd < b.size && b[keyEnd] != 0.toByte()) keyEnd++
                val key = String(b, keyStart, keyEnd - keyStart, Charsets.US_ASCII)
                if (fmt == 0x0204 || fmt == 0x0004) {
                    val start = data + dataOff
                    val end = minOf(b.size, start + len)
                    var stop = start
                    while (stop < end && b[stop] != 0.toByte()) stop++
                    out[key] = String(b, start, stop - start, Charsets.UTF_8)
                }
            }
        } catch (e: Exception) {
        }
        return out
    }

    fun launchArgs(emulatorId: String, guestPath: String): List<String> = when (emulatorId) {
        "rpcs3" -> listOf("--no-gui", guestPath)
        "armsx2" -> listOf("-batch", "-bigpicture", "-fullscreen", "--", guestPath)
        "duckstation" -> listOf("-batch", "-bigpicture", "-fullscreen", "--", guestPath)
        "dolphin" -> listOf(
            "-C", "Dolphin.Display.Fullscreen=True", "-C", "Dolphin.Display.RenderToMain=True",
            "-C", "Dolphin.Interface.ConfirmStop=False", "-C", "Dolphin.Interface.UsePanicHandlers=False",
            "-C", "Dolphin.General.HotkeysRequireFocus=False", "-C", "Dolphin.Input.BackgroundInput=True",
            "-e", guestPath,
        )
        "cemu" -> listOf("-f", "-g", guestPath)
        "melonds" -> listOf("-f", guestPath)
        "eden" -> listOf("-f", "-g", guestPath)
        "azahar" -> listOf("-f", guestPath)
        else -> listOf(guestPath)
    }
}
