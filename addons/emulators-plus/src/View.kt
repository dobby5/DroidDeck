// What the pages, the Library and the Desktop page show, built from State: plain values for the screens, and the
// actions their buttons name.
import com.droiddeck.addon.DesktopCard
import com.droiddeck.addon.LibraryEntry
import com.droiddeck.addon.app

private fun button(has: Boolean, text: String = "", enabled: Boolean = true) = mapOf("has" to has, "text" to text, "enabled" to enabled)

object View {
    private const val MANY = 4
    private val ACTIVE = setOf("queued", "running", "paused")

    // Library and Desktop.

    private var published = -1

    /** Sets the Library entries and Desktop cards again when what they show changed. */
    fun publish(force: Boolean = false) {
        if (!force && published == State.generation) return
        published = State.generation
        app.entries.library(entries(), t(Strings.library_tab))
        app.entries.desktop(cards())
    }

    fun entries(): List<LibraryEntry> = State.roms.map { rom ->
        val platform = Platforms.byId(rom.platform)
        val emu = State.preferred(rom)
        LibraryEntry(
            id = rom.id, title = rom.name, screen = Screens.rom.path, params = mapOf("id" to rom.id),
            image = Covers.cached(rom), group = platform?.name ?: t(Strings.rom_platform_unknown), badge = platform?.short,
            installed = emu != null && State.way(emu, rom) != null,
        )
    }

    fun cards(): List<DesktopCard> = State.emus.mapNotNull { e ->
        val core = e.core
        if (core != null && e.android == null && e.linux == null) return@mapNotNull null
        val update = Installs.androidUpdate(e) != null || Installs.linuxUpdate(e) != null
        DesktopCard(
            id = e.id, title = e.name, screen = Screens.emulator.path, params = mapOf("id" to e.id),
            subtitle = listOf(systems(e), t(Strings.games_count, games(e).size)).joinToString(" · "),
            image = image(e),
            badge = when {
                update -> t(Strings.emu_badge_update)
                !e.anyInstalled -> t(Strings.badge_get)
                !e.inLinux && e.hasLinux -> t(Strings.emu_badge_android)
                else -> null
            },
            progress = progress(e), available = !e.anyInstalled, emulator = core?.id,
        )
    }.take(64)

    fun image(e: Emu): String? = e.installed?.let { "package:${it.pkg}" } ?: e.android?.let { Covers.icon(it.id) }

    fun systems(e: Emu): String {
        val all = Platforms.all.filter { it.id in e.platforms || (e.android?.platforms?.contains("*") == true) }
        return if (all.size > MANY) t(Strings.systems_many) else all.joinToString(", ") { it.short }
    }

    fun games(e: Emu): List<Rom> = State.roms.filter { e.runs(it) }

    private fun download(e: Emu) = e.android?.let { app.downloads.status(Installs.apkKey(it.id)) }

    private fun progress(e: Emu): Int? {
        State.progress[e.id]?.let { return it }
        val d = download(e)?.takeIf { it.state in ACTIVE } ?: return null
        return if (d.total > 0) (d.done * 100 / d.total).toInt() else -1
    }

    // The emulator's page.

    fun emulator(id: String?): Map<String, Any?>? {
        val e = State.emu(id) ?: return null
        val how = State.way(e, null)
        val games = games(e)
        val platforms = games.map { it.platform }.distinct()
        val picked = State.shownPlatform?.takeIf { it in platforms }
        val folders = State.folders.size
        return mapOf(
            "id" to e.id,
            "name" to e.name,
            "image" to (image(e) ?: "assets/icon.svg"),
            "systems" to if (e.anyInstalled) systems(e) else t(Strings.not_installed_suffix, systems(e)),
            "counts" to listOfNotNull(t(Strings.games_count, games.size), t(Strings.emu_folder_count, folders).takeIf { folders > 0 }).joinToString(" · "),
            "open" to mapOf(
                "text" to when (how) {
                    Ways.LINUX -> t(Strings.emu_open_droiddeck)
                    Ways.ANDROID -> t(Strings.emu_open_android)
                    else -> t(Strings.install_named, e.name)
                },
                "enabled" to (how != null),
            ),
            "linux" to linux(e, how),
            "android" to android(e, how),
            "platforms" to if (platforms.size > 1) {
                listOf(mapOf("value" to "", "label" to t(Strings.all_systems))) + platforms.map { mapOf("value" to it, "label" to (Platforms.byId(it)?.short ?: it)) }
            } else emptyList(),
            "count" to games.size.toString(),
            "games" to games.filter { picked == null || it.platform == picked }.map { tile(it) },
            "note" to when {
                games.isNotEmpty() -> ""
                State.folders.isEmpty() -> t(Strings.choose_roms)
                e.android?.bundled != null -> t(Strings.emu_bundled_none)
                else -> t(Strings.emu_no_games, e.platforms.mapNotNull { Platforms.byId(it)?.short }.joinToString(", "))
            },
            "scanning" to State.scanning,
        )
    }

    private fun tile(rom: Rom): Map<String, Any?> = mapOf(
        "id" to rom.id,
        "title" to rom.name,
        "subtitle" to (Platforms.byId(rom.platform)?.short ?: if (rom.directory) t(Strings.rom_folder) else extension(rom.path).uppercase()),
        "image" to Covers.cached(rom),
    )

    private fun linux(e: Emu, how: String?): Map<String, Any?> {
        if (!e.hasLinux) return mapOf("has" to false)
        val l = e.linux
        val busy = State.progress[e.id]
        val session = app.session.running()
        val canChange = busy == null && !session && !app.desktop.busy()
        val update = Installs.linuxUpdate(e)
        val pinned = l?.let { Updates.linuxPinned(it.id) }
        val notes = listOfNotNull(
            pinned?.let { t(Strings.emu_pinned, it) },
            t(Strings.stop_to_install).takeIf { session },
            l?.notes?.takeIf { it.isNotBlank() && !e.inLinux },
        )
        return mapOf(
            "has" to true,
            "selected" to (how == Ways.LINUX),
            "enabled" to e.inLinux,
            "detail" to when {
                e.linuxVersion != null -> t(Strings.emu_installed_version, e.linuxVersion)
                e.inLinux -> t(Strings.emu_installed)
                else -> t(Strings.not_installed)
            },
            "notes" to notes.joinToString("\n"),
            "busy" to (busy != null),
            "progress" to (busy?.takeIf { it >= 0 }?.let { it / 100.0 } ?: -1.0),
            "stage" to (busy?.takeIf { it >= 0 }?.let { t(Strings.installing_percent, it) } ?: t(Strings.installing)),
            "install" to button(!e.inLinux, t(Strings.install_named, e.name), canChange),
            "update" to button(l != null && update != null, update?.let { t(Strings.emu_update_to, it) }.orEmpty(), canChange),
            "versions" to button(l != null && (l.release != null || l.build != null), t(Strings.emu_versions), canChange),
            "resume" to button(pinned != null, t(Strings.emu_resume_updates)),
            "remove" to button(e.inLinux, t(Strings.remove), canChange),
        )
    }

    private fun android(e: Emu, how: String?): Map<String, Any?> {
        val a = e.android ?: return mapOf("has" to false)
        val inst = e.installed
        val d = download(e)
        val active = d != null && d.state in ACTIVE
        val update = Installs.androidUpdate(e)
        val pinned = Updates.pinned(a.id)
        val play = a.play != null && State.playStore
        val source = inst?.installer?.let { State.info[it]?.label ?: it } ?: t(Strings.emu_source_unknown)
        val origin = when {
            inst == null -> ""
            inst.origin == Origin.PLAY -> t(Strings.emu_from_play)
            inst.origin == Origin.OTHER && !inst.official -> t(Strings.emu_foreign_key, source)
            inst.origin == Origin.OTHER -> t(Strings.emu_from_other, source)
            else -> ""
        }
        return mapOf(
            "has" to true,
            "selected" to (how == Ways.ANDROID),
            "enabled" to (inst != null),
            "detail" to (inst?.let { t(Strings.emu_installed_version, it.versionName.ifEmpty { it.versionCode.toLong().toString() }) } ?: t(Strings.not_installed)),
            "origin" to origin,
            "warn" to (inst != null && inst.origin == Origin.OTHER && !inst.official),
            "notes" to listOfNotNull(pinned?.let { t(Strings.emu_pinned, it) }, a.notes.takeIf { it.isNotBlank() }).joinToString("\n"),
            "play" to button(inst == null && !active && play, t(Strings.emu_get_play)),
            "direct" to button(inst == null && !active && a.canDownload, t(Strings.emu_get_direct)),
            "directPrimary" to !play,
            "update" to button(inst != null && update != null && !active, update?.let { t(Strings.emu_update_to, it.version) }.orEmpty()),
            "versions" to button(a.canDownload && !active && inst?.origin != Origin.PLAY, t(Strings.emu_versions)),
            "resume" to button(pinned != null, t(Strings.emu_resume_updates)),
            "project" to button(a.manual != null, t(Strings.emu_project_page)),
            "uninstall" to button(inst != null && !active, t(Strings.emu_uninstall)),
            "download" to if (d == null || (!active && d.state != "failed")) mapOf("has" to false) else mapOf(
                "has" to true,
                "line" to when {
                    d.state == "failed" -> d.error?.let { t(Strings.download_failed_reason, it) } ?: t(Strings.download_failed)
                    d.total > 0 -> "${formatBytes(d.done)} / ${formatBytes(d.total)}"
                    else -> t(Strings.starting)
                },
                "failed" to (d.state == "failed"),
                "progress" to if (active && d.total > 0) d.done / d.total else -1.0,
                "active" to active,
                "cancel" to (active && d.stoppable),
            ),
        )
    }

    /** The version list of [State.versions]. */
    fun versions(): Map<String, Any?> {
        val v = State.versions ?: return mapOf("visible" to false)
        val e = State.emu(v.emu)
        val installed = if (v.android) e?.installed?.versionName else e?.linuxVersion
        return mapOf(
            "visible" to true,
            "title" to t(Strings.emu_versions_title, e?.name.orEmpty()),
            "note" to t(if (v.android) Strings.emu_versions_android_note else Strings.emu_versions_container_note),
            "loading" to v.loading,
            "none" to (!v.loading && v.list.isEmpty()),
            "items" to v.list.mapIndexed { i, r ->
                mapOf(
                    "id" to i,
                    "label" to r.version,
                    "status" to listOfNotNull(
                        r.published.take(10).ifEmpty { null },
                        t(Strings.emu_versions_prerelease).takeIf { r.prerelease },
                        t(Strings.emu_versions_installed).takeIf { installed != null && Releases.compare(r.version, installed) == 0 },
                        r.size.takeIf { it > 0 }?.let(::formatBytes),
                    ).joinToString(" · "),
                    "selected" to (installed != null && Releases.compare(r.version, installed) == 0),
                )
            },
        )
    }

    // A game's page.

    fun rom(id: String?): Map<String, Any?>? {
        val rom = State.rom(id) ?: return null
        val able = State.able(rom)
        val e = State.preferred(rom)
        val how = e?.let { State.way(it, rom) }
        val platform = Platforms.byId(rom.platform)
        val update = rom.addons.firstOrNull { it.kind == TitleKind.UPDATE }
        val dlc = rom.addons.count { it.kind == TitleKind.DLC }
        val androidUpdate = e?.let { Installs.androidUpdate(it) }?.takeIf { how == Ways.ANDROID }
        return mapOf(
            "id" to rom.id,
            "name" to rom.name,
            "cover" to (Covers.cached(rom) ?: ""),
            "platform" to (platform?.name ?: t(Strings.rom_platform_unknown)),
            "kind" to if (rom.path.isEmpty()) "" else if (rom.directory) t(Strings.rom_folder) else extension(rom.path).uppercase(),
            "updateChip" to (update?.let { u -> u.version?.let { t(Strings.rom_update_version, it.toLong().toString()) } ?: t(Strings.rom_addon_update) } ?: ""),
            "dlcChip" to if (dlc > 0) t(Strings.rom_dlc_count, dlc) else "",
            "androidUpdate" to (androidUpdate?.let { t(Strings.emu_update_available, it.version) } ?: ""),
            "none" to if (e == null) t(Strings.rom_no_emulator) else "",
            "play" to button(how != null, t(Strings.play), !(how == Ways.LINUX && app.session.running())),
            "install" to button(e != null && how == null, e?.let { t(Strings.install_named, it.name) }.orEmpty()),
            "goto" to button(e != null, e?.let { t(Strings.rom_go_to, it.name) }.orEmpty()),
            "emulator" to (e?.id ?: ""),
            "emulators" to if (able.size > 1) able.map { x -> mapOf("id" to x.id, "label" to x.name, "selected" to (x.id == e?.id)) } else emptyList(),
            "ways" to (e != null && e.linuxRuns(rom) && e.androidRuns(rom)),
            "way" to (how ?: ""),
            "facts" to facts(rom, e, how),
            "addons" to rom.addons.map { a ->
                mapOf(
                    "title" to when (a.kind) {
                        TitleKind.UPDATE -> a.version?.let { t(Strings.rom_update_version, it.toLong().toString()) } ?: t(Strings.rom_addon_update)
                        else -> a.name.ifBlank { t(Strings.rom_addon_dlc) }
                    },
                    "line" to listOf(t(if (a.kind == TitleKind.UPDATE) Strings.rom_addon_update else Strings.rom_addon_dlc), a.titleId.uppercase(), fileName(a.path)).joinToString(" · "),
                )
            },
        )
    }

    private fun facts(rom: Rom, e: Emu?, how: String?): List<Map<String, String>> = buildList {
        fun fact(title: String, value: String) = add(mapOf("title" to title, "value" to value))
        fact(t(Strings.rom_fact_platform), Platforms.byId(rom.platform)?.name ?: t(Strings.rom_platform_unknown))
        fact(t(Strings.rom_fact_emulator), e?.name ?: "–")
        if (e != null) fact(t(Strings.rom_fact_launch), starts(e, how))
        rom.titleId?.let { fact(t(Strings.rom_fact_title_id), it.uppercase()) }
        if (rom.path.isNotEmpty()) {
            fact(t(Strings.rom_fact_file), fileName(rom.path))
            val size = if (rom.directory) State.folderSizes[rom.path] else rom.size
            fact(t(Strings.rom_fact_size), size?.let(::formatBytes) ?: "…")
            fact(t(Strings.rom_fact_folder), parentOf(rom.path))
        }
    }

    private fun starts(e: Emu, how: String?): String = when (how) {
        Ways.LINUX -> t(Strings.rom_launch_container)
        Ways.ANDROID -> t(when (Launcher.handover(e.android!!)) {
            Handover.DOCUMENT_URI, Handover.PROVIDER_URI -> Strings.rom_launch_uri
            Handover.FILE_PATH -> Strings.rom_launch_path
            Handover.ID_FILE -> Strings.rom_launch_id_file
            Handover.TITLE_ID -> Strings.rom_launch_title_id
            Handover.DEEP_LINK -> Strings.rom_launch_deep_link
            Handover.OPEN_APP -> Strings.rom_launch_open_app
        })
        else -> t(Strings.rom_launch_none)
    }

    /** The update [State.prompt] asks about before a game starts. */
    fun prompt(): Map<String, Any?> {
        val p = State.prompt ?: return mapOf("visible" to false)
        val e = State.emu(p.emu)
        val have = e?.installed?.let { it.versionName.ifEmpty { it.versionCode.toLong().toString() } }.orEmpty()
        return mapOf("visible" to true, "title" to t(Strings.emu_prompt_title, e?.name.orEmpty()), "text" to t(Strings.emu_prompt_text, have, p.release.version))
    }

    // The settings page.

    fun settings(): Map<String, Any?> {
        val added = Folders.added()
        val pick = State.picking
        return mapOf(
            "folders" to State.folders.map { f ->
                val at = added.indexOf(f.path)
                mapOf(
                    "path" to f.path,
                    "title" to f.name,
                    "line" to when {
                        !f.reachable -> t(Strings.emu_roms_unreachable)
                        f.guest != null -> t(Strings.emu_roms_guest, f.guest)
                        else -> f.path
                    },
                    "warn" to !f.reachable,
                    "up" to (at > 0),
                    "down" to (at >= 0 && at < added.lastIndex),
                    "remove" to !f.core,
                )
            },
            "none" to State.folders.isEmpty(),
            "canAdd" to (added.size < Folders.MAX),
            "intervals" to Updates.INTERVALS.map { mapOf("value" to it, "label" to t(interval(it))) },
            "lastCheck" to Updates.lastCheck().let { if (it > 0) ago(it) else t(Strings.emu_updates_never_checked) },
            "checking" to State.checking,
            "result" to (State.checkResult?.let { if (it > 0) t(Strings.emu_updates_found, it) else t(Strings.emu_updates_none) } ?: ""),
            "platforms" to Platforms.all.mapNotNull { p ->
                val able = State.emus.filter { p.id in it.platforms }
                if (able.size < 2) return@mapNotNull null
                val chosen = State.platformChoice(p.id)?.let { c -> able.firstOrNull { it.id == c } }
                mapOf("id" to p.id, "title" to p.name, "value" to (chosen?.name ?: t(Strings.automatic)))
            },
            "pick" to if (pick == null) mapOf("visible" to false) else {
                val chosen = State.platformChoice(pick)
                mapOf(
                    "visible" to true,
                    "title" to (Platforms.byId(pick)?.name ?: pick),
                    "items" to listOf(mapOf("id" to "", "label" to t(Strings.automatic), "status" to "", "selected" to (chosen == null))) +
                        State.emus.filter { pick in it.platforms }.map { x ->
                            mapOf(
                                "id" to x.id, "label" to x.name, "selected" to (x.id == chosen),
                                "status" to if (x.anyInstalled) t(Strings.emu_installed) else t(Strings.not_installed),
                            )
                        },
                )
            },
        )
    }

    private fun interval(value: String) = when (value) {
        Updates.START -> Strings.emu_interval_start
        Updates.WEEKLY -> Strings.emu_interval_weekly
        Updates.NEVER -> Strings.emu_interval_never
        else -> Strings.emu_interval_daily
    }
}
