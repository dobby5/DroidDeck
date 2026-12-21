package com.droiddeck.addon

import kotlin.js.Promise

/**
 * The DroidDeck add-on API, version 1. Values sent to the host are converted as [toJs] does; values it returns are JSON,
 * typed as external interfaces. Calls that return a Promise reject rather than throw, for a bad call as well as a failed
 * one, so a `try` around [await] catches both.
 */
val app: App = App()

class App internal constructor() {
    val addon = AddonInfo()
    val log = Logger()
    val locale = Translations()
    val state = StateValues()
    val settings = SettingValues()
    val storage = KeyValues()
    val db = Database()
    val files = Files()
    val events = EventBus()
    val tasks = Timers()
    val ui = Ui()
    val navigation = Navigation()
    val permissions = Permissions()
    val addons = Addons()
    val notify = Notifications()
    val net = Network()
    val packages = Packages()
    val downloads = Downloads()
    val folders = Folders()
    val library = Library()
    val launcher = Launcher()
    val process = Processes()
    val service = BackgroundService()
    val web = Web()
    val entries = Entries()
    val session = Session()
    val emulators = Emulators()
    val desktop = Desktop()
}

class AddonInfo internal constructor() {
    val id: String get() = host.addon.id
    val version: String get() = host.addon.version
    val apiVersion: Int get() = host.addon.apiVersion
}

/** The add-on's log, which the manager shows. `console.log` and its siblings write here too. */
class Logger internal constructor() {
    fun debug(vararg values: Any?) { spread(host.log.debug, host.log, values.toList()) }
    fun info(vararg values: Any?) { spread(host.log.info, host.log, values.toList()) }
    fun warn(vararg values: Any?) { spread(host.log.warn, host.log, values.toList()) }
    fun error(vararg values: Any?) { spread(host.log.error, host.log, values.toList()) }
}

class Translations internal constructor() {
    /** The text of [key] in the user's language; `{1}`, `{2}`, … take [args]. Keys ending in .one/.other pick by the first number. */
    fun get(key: LocaleKey, vararg args: Any?): String = spread(host.locale.get, host.locale, listOf(key.key) + args).unsafeCast<String>()

    /** The user's language tag, such as `de-DE`. */
    fun language(): String = host.locale.language()

    /** [value] with [digits] decimals (at most 6), written as the device writes numbers: `81,3` in German. */
    fun number(value: Double, digits: Int = 0): String = host.locale.number(value, digits)
}

/** The values screens bind to as `state.…`. Paths are dot-separated, such as `user.name`. */
class StateValues internal constructor() {
    /** The value at [path], or the whole state for null. Read lists as `Array`, numbers as `Int` or `Double`. */
    fun <T> get(path: String? = null): T? = host.state.get(path).unsafeCast<T?>()

    fun set(path: String, value: Any?) { host.state.set(path, toJs(value)) }

    /** Sets several top-level values at once. */
    fun update(vararg values: Pair<String, Any?>) { host.state.update(obj(*values)) }
}

/** Settings declared in manifest.json; DroidDeck draws them under Settings › Plugins. */
class SettingValues internal constructor() {
    fun <T> get(key: Setting<T>): T = host.settings.get(key.key).unsafeCast<T>()

    /** Stores [value], or the default for null. */
    fun <T> set(key: Setting<T>, value: T?) { host.settings.set(key.key, toJs(value)) }

    /** Every setting by key. */
    fun all(): dynamic = host.settings.all()
}

/** A key-value store kept with the add-on's data. */
class KeyValues internal constructor() {
    fun <T> get(key: String): T? = host.storage.get(key).unsafeCast<T?>()
    fun set(key: String, value: Any?) { host.storage.set(key, toJs(value)) }
    fun remove(key: String) { host.storage.remove(key) }
    fun keys(): Array<String> = host.storage.keys()
}

/** The tables of storage/schema.json, through the generated `Tables`. Every row has an `id`; other columns may be null. */
class Database internal constructor() {
    /** Adds a row that [row] fills in and returns its id. */
    fun <R : Row> insert(table: Table<R>, row: R.() -> Unit): Int = host.db.insert(table.name, toJs(jso(row)))

    /** At most [limit] rows, 100 when left out. */
    fun <R : Row> query(
        table: Table<R>,
        where: Where<R>? = null,
        orderBy: Column<R, *>? = null,
        desc: Boolean = false,
        limit: Int? = null,
        offset: Int? = null,
    ): Array<R> = host.db.query(
        table.name,
        options("where" to where?.js(), "orderBy" to orderBy?.name, "desc" to desc.takeIf { it }, "limit" to limit, "offset" to offset),
    ).unsafeCast<Array<R>>()

    /** Changes the rows [where] matches, all rows for null, and returns how many changed. */
    fun <R : Row> update(table: Table<R>, where: Where<R>?, values: R.() -> Unit): Int = host.db.update(table.name, where?.js(), toJs(jso(values)))

    /** Deletes the rows [where] matches, all rows for null, and returns how many went. */
    fun <R : Row> delete(table: Table<R>, where: Where<R>?): Int = host.db.delete(table.name, where?.js())

    fun <R : Row> count(table: Table<R>, where: Where<R>? = null): Int = host.db.count(table.name, where?.js())
}

/** Text files in the add-on's own folder, within its quota. Paths are relative, such as `cache/list.json`. */
class Files internal constructor() {
    fun read(path: String): String = host.files.read(path)
    fun write(path: String, text: String) { host.files.write(path, text) }
    fun append(path: String, text: String) { host.files.append(path, text) }
    fun list(folder: String? = null): Array<FileEntry> = host.files.list(folder)
    fun exists(path: String): Boolean = host.files.exists(path)
    fun delete(path: String): Boolean = host.files.delete(path)
    fun size(path: String): Double = host.files.size(path)

    /** The text of a file of the add-on's own package, such as `assets/catalog.json`, or null when it has none. */
    fun asset(path: String): String? = host.files.asset(path)
}

class EventBus internal constructor() {
    /**
     * Calls [listener] for [name]: a host event (`app.foreground`, `app.session`, `addon.enabled`, `addon.disabled`,
     * `settings.changed`, `storage.changed`, `downloads.changed`, `launcher.network`, `process.output`, `process.exit`,
     * `service.action`, `desktop.progress`) or another add-on's `<id>:<event>`.
     */
    fun on(name: String, listener: (payload: dynamic, name: String, sender: String?) -> Unit): Int = host.events.on(name, listener)

    fun on(name: String, listener: (payload: dynamic) -> Unit): Int = host.events.on(name, listener)

    fun off(handle: Int) { host.events.off(handle) }

    /** Sends `<this id>:<name>` to every add-on that listens. */
    fun emit(name: EventName, payload: Any? = null) { host.events.emit(name.name, toJs(payload)) }
}

/** Timers on the add-on's thread; they end when the add-on stops. */
class Timers internal constructor() {
    fun after(ms: Int, fn: () -> Unit): Int = host.tasks.after(ms, fn)

    /** At least every 100 ms. */
    fun every(ms: Int, fn: () -> Unit): Int = host.tasks.every(ms, fn)

    fun cancel(handle: Int) { host.tasks.cancel(handle) }
}

class Ui internal constructor() {
    /** Shows a screen of the package; it reads [params] as `params.…`. */
    fun open(screen: ScreenPath, vararg params: Pair<String, Any?>) { host.ui.open(screen.path, obj(*params)) }

    fun open(screen: ScreenPath, params: Map<String, Any?>) { host.ui.open(screen.path, toJs(params)) }

    fun back() { host.ui.back() }

    fun toast(text: String) { host.ui.toast(text) }

    /** Puts text on the clipboard, such as a path for the user to paste into another app's picker. */
    fun copy(text: String) { host.ui.copy(text) }

    /** Whether one of the add-on's screens is open. */
    fun showing(): Boolean = host.ui.showing()

    /** Opens an https URL in the browser; only while one of the add-on's screens is open. */
    fun browse(url: String) { host.ui.browse(url) }

    /**
     * Offers [text], or a copy of [file] in the add-on's files as [type], to another app through Android's share
     * sheet, titled [title]; only while one of the add-on's screens is open.
     */
    fun share(text: String? = null, file: String? = null, type: String? = null, title: String? = null) {
        host.ui.share(options("text" to text, "file" to file, "type" to type, "title" to title))
    }

    /**
     * Resolves with `confirm` or `dismiss`. Text may be `@locale:key`; [confirm] is "OK" when left out, and without
     * [dismiss] the dialog has one button. A newer dialog dismisses an open one.
     */
    fun dialog(title: String? = null, text: String? = null, confirm: String? = null, dismiss: String? = null): Promise<String> =
        host.ui.dialog(options("title" to title, "text" to text, "confirm" to confirm, "dismiss" to dismiss))
}

/** The tabs the manifest declares under `navigation`. */
class Navigation internal constructor() {
    /** Opens a launcher route, such as one of this add-on's tabs. */
    fun open(route: String) { host.navigation.open(route) }

    /** A count on the tab; 0 or null removes it. */
    fun badge(id: String, count: Int?) { host.navigation.badge(id, count) }

    /** A dot on the tab, or none. */
    fun badge(id: String, dot: Boolean) { host.navigation.badge(id, dot) }
}

class Permissions internal constructor() {
    /** Whether [name] is declared in manifest.json and granted by the user. */
    fun has(name: String): Boolean = host.permissions.has(name)

    fun list(): Array<String> = host.permissions.list()
}

class Addons internal constructor() {
    /** The installed version of another add-on, or null. */
    fun installed(id: String): String? = host.addons.installed(id)

    /** Calls a function the other add-on lists under `exports`; it must be under `dependencies` here. */
    fun call(id: String, fn: String, vararg args: Any?): Promise<dynamic> = spread(host.addons.call, host.addons, listOf(id, fn) + args)
}

/** Needs the `notifications` permission. */
class Notifications internal constructor() {
    /**
     * Showing the same [id] again replaces that notification. [progress] is 0 to 1 for a bar, or true for an
     * indeterminate one.
     */
    fun show(id: String? = null, title: String? = null, text: String? = null, progress: Any? = null, ongoing: Boolean? = null): Boolean =
        host.notify.show(options("id" to id, "title" to title, "text" to text, "progress" to progress, "ongoing" to ongoing))

    fun cancel(id: String? = null) { host.notify.cancel(id) }
}

/** Needs the `network` permission; reaches only the hosts under `network.hosts`. */
class Network internal constructor() {
    /**
     * Fulfills for every HTTP answer, error statuses included, and rejects when there is none. [timeout] is 1,000 to
     * 60,000 ms, 15,000 when left out. A [json] shape reads a successful answer of up to 64 MiB as JSON and keeps only
     * what the shape names, in [Response.json]: `true` keeps a value, an object the keys it lists and `"*"` every other
     * key, `"$if"` only objects whose kept fields hold one of the listed values, and a one-element list each element.
     * With [save], a path in the add-on's files, a successful answer of up to 16 MiB, such as an image, is written
     * there instead, and [Response.saved] holds its size.
     */
    fun request(
        url: String,
        method: String? = null,
        headers: Map<String, String>? = null,
        body: String? = null,
        timeout: Int? = null,
        json: Any? = null,
        save: String? = null,
    ): Promise<Response> = host.net.request(
        options("url" to url, "method" to method, "headers" to headers, "body" to body, "timeout" to timeout, "json" to json, "save" to save),
    )
}

class Packages internal constructor() {
    /** The installed apps among [names]; others are left out. Needs `packages.query`. */
    fun info(names: List<String>): Promise<Array<PackageInfo>> = host.packages.info(toJs(names))

    /** The SHA-256 of an installed app's APK, or null when it is not installed. Needs `packages.query`. */
    fun digest(name: String): Promise<String?> = host.packages.digest(name)

    /** The CPU types this device runs, preferred first. */
    fun abis(): Array<String> = host.packages.abis()

    /** Android's API level, such as 34 for Android 14. */
    fun sdk(): Int = host.packages.sdk()

    /** Opens an app; false when it has no launcher entry. Needs `packages.launch`. */
    fun launch(name: String): Boolean = host.packages.launch(name)

    /** Opens Android's page for an app: `details`, or `allFiles` for its all-files access switch. Needs `packages.launch`. */
    fun openSettings(name: String, page: String = "details"): Boolean = host.packages.openSettings(name, page)

    /** Whether Android lets DroidDeck install apps. Needs `packages.install`. */
    fun canInstall(): Boolean = host.packages.canInstall()

    /** Opens Android's setting that lets DroidDeck install apps. Needs `packages.install`. */
    fun allowInstalls(): Boolean = host.packages.allowInstalls()

    /** Asks Android to uninstall an app; the user confirms. Needs `packages.install`. */
    fun uninstall(name: String) { host.packages.uninstall(name) }

    /**
     * Starts an activity of another app, only while one of the add-on's screens is open. Needs `packages.launch`.
     * [component] is `package/class`, where a class starting with `.` lies in the package; without it, [packageName]
     * picks the app and Android the activity. Content URIs in [data] and string [extras] must come from
     * [Folders.uri] (which needs `files.share`); the app gets read and write access to each, and to the whole shared
     * folder of a document. With [fallback], the app's launcher activity opens when the activity cannot start.
     * Resolves to `started`, `opened` (the fallback) or null.
     */
    fun start(
        packageName: String? = null,
        component: String? = null,
        action: String? = null,
        categories: List<String>? = null,
        data: String? = null,
        type: String? = null,
        extras: List<IntentExtra>? = null,
        flags: List<IntentFlag>? = null,
        fallback: Boolean? = null,
    ): String? = host.packages.start(options(
        "package" to packageName, "component" to component, "action" to action, "categories" to categories, "data" to data,
        "type" to type, "extras" to extras?.map { options("key" to it.key, "type" to it.type, "value" to it.value, "values" to it.values) },
        "flags" to flags, "fallback" to fallback,
    ))

    /** The file names of the native libraries an installed app carries, such as `libmain.so`. Needs `packages.query`. */
    fun libraries(name: String): Promise<Array<String>> = host.packages.libraries(name)

    /** Opens the app's page in the Play Store, or on its website. Only while one of the add-on's screens is open. */
    fun openStore(name: String): Boolean = host.packages.openStore(name)
}

/** An extra of [Packages.start]: [type] is `string`, `bool`, `int`, `long` or `string_array`, which takes [values]. */
class IntentExtra(val key: String, val type: String = "string", val value: Any? = null, val values: List<String>? = null)

enum class IntentFlag { CLEAR_TASK, CLEAR_TOP, NO_HISTORY, SINGLE_TOP, MULTIPLE_TASK }

/** The APK in a ZIP archive that [Downloads.installApk] takes: [path], else the first whose name matches [entry]. */
class ZipPick(val path: String? = null, val entry: String? = null, val sha256: String? = null)

/**
 * Rows of the Downloads tab. Needs `downloads` and `network`. A job's Promise settles when its row ends; a paused row
 * keeps it open and starts over when resumed. `downloads.changed` delivers a [DownloadStatus] each time a row changes.
 * Every job has a [key] of its own, 1–64 letters, digits, `.`, `_` or `-`; [label] is what the row shows, [size] its
 * bytes and [cover] an https image. URLs are https on a host under `network.hosts`; redirects may lead elsewhere.
 */
class Downloads internal constructor() {
    /**
     * Downloads an APK, checks it and installs it through Android, which may ask the user. Needs `packages.install` too.
     * It refuses an APK that is not [expectPackage], is not signed by one of [expectSigners], or has no code for the device.
     */
    fun installApk(
        key: String,
        url: String,
        label: String? = null,
        size: Double? = null,
        cover: String? = null,
        sha256: String? = null,
        zip: ZipPick? = null,
        expectPackage: String? = null,
        expectSigners: List<String>? = null,
    ): Promise<InstalledApk> = host.downloads.installApk(options(
        "key" to key, "url" to url, "label" to label, "size" to size, "cover" to cover, "sha256" to sha256,
        "zip" to zip?.let { options("path" to it.path, "entry" to it.entry, "sha256" to it.sha256) },
        "expect" to if (expectPackage == null && expectSigners == null) null else options("package" to expectPackage, "signers" to expectSigners),
    ))

    /** Downloads a file to [to] in the add-on's files. */
    fun fetch(key: String, url: String, to: String, label: String? = null, size: Double? = null, cover: String? = null, sha256: String? = null): Promise<FetchedFile> =
        host.downloads.fetch(options("key" to key, "url" to url, "to" to to, "label" to label, "size" to size, "cover" to cover, "sha256" to sha256))

    fun status(key: String): DownloadStatus? = host.downloads.status(key)

    fun list(): Array<DownloadStatus> = host.downloads.list()

    /** False when no row has this key. */
    fun cancel(key: String): Boolean = host.downloads.cancel(key)
}

/**
 * Files outside the add-on's own, by absolute path, in granted folders: those the user confirmed through [pick], and
 * installed games' folders [Library.games] reported while the add-on runs. Needs `folders`.
 */
class Folders internal constructor() {
    fun granted(): Array<String> = host.folders.granted()

    /** Shared storage's top folder, such as /storage/emulated/0. */
    fun storageRoot(): String = host.folders.storageRoot()

    /**
     * Asks the user for a folder in a launcher dialog. A [suggested] folder on shared storage is offered first and need
     * not exist yet; the user may choose another. Resolves with the folder, kept granted, or null when they cancel.
     *
     * With [launcher], which needs `process.native`, the folder lies in the launcher's own storage instead, as
     * [ProcessPaths.storage] lists it, but never in [ProcessPaths.addons]. The picker opens in [start], else in the
     * container's home, else in [place], lists [place] among its places, and offers [name] for a new folder.
     */
    fun pick(
        title: String? = null,
        suggested: String? = null,
        launcher: Boolean = false,
        start: String? = null,
        name: String? = null,
        place: String? = null,
    ): Promise<String?> = host.folders.pick(
        options(
            "title" to title, "suggested" to suggested, "scope" to if (launcher) "launcher" else null, "start" to start,
            "name" to name, "place" to place,
        ),
    )

    /** Gives up a granted folder; false when it was not granted. */
    fun release(path: String): Boolean = host.folders.release(path)

    fun stat(path: String): FileStat? = host.folders.stat(path)

    /** Whether the folder could be created or written, as far as Android's rules and the folder's rights tell. */
    fun writable(path: String): Boolean = host.folders.writable(path)

    /** [name], a relative path matched without case, in the folder or up to five folders below it; null when absent. */
    fun locate(folder: String, name: String): Promise<String?> = host.folders.locate(folder, name)

    /** Which of [names] [locate] finds. */
    fun holds(folder: String, names: List<String>): Promise<Array<String>> = host.folders.holds(folder, toJs(names))

    /** The first 2000 entries, by name. */
    fun list(folder: String): Promise<Array<FolderEntry>> = host.folders.list(folder)

    /**
     * The files and folders under [folder], at most [depth] (up to 8) levels down and [limit] (up to 10,000) entries,
     * sorted by name in each folder. Hidden entries, links and the folders named in [skip] (any case) are left out; a
     * folder that holds one of [skipInside] is listed but not entered.
     */
    fun walk(folder: String, depth: Int = 8, limit: Int = 10000, skip: List<String> = emptyList(), skipInside: List<String> = emptyList()): Promise<Walk> =
        host.folders.walk(folder, options("depth" to depth, "limit" to limit, "skip" to skip, "skipInside" to skipInside))

    /** The files in a ZIP archive, at most 50,000, with their uncompressed sizes. */
    fun zipEntries(path: String): Promise<Array<ZipEntry>> = host.folders.zipEntries(path)

    /** The bytes of a file, or of all files under a folder. */
    fun size(path: String): Promise<Double> = host.folders.size(path)

    /** Deletes a file or folder inside a granted folder, without following links. */
    fun remove(path: String): Promise<Boolean> = host.folders.remove(path)

    /**
     * Copies [source], or the names in [only] (relative paths matched without case, up to five folders deep), into
     * [target], as a row of the Downloads tab. With [zip], [target] is the archive's path, ending in .zip, and
     * [keepExisting] puts a new archive beside an existing one. [move] removes each source file once its copy is in
     * place, except [keep]; a stopped move resumes where it stopped. [oneFile]: [only] names one file, which lands in
     * [target]. It fails while another job writes the same folder, or one inside or around it, and a move out of a store
     * install fails while Steam runs.
     */
    fun copy(
        key: String,
        source: String,
        target: String,
        label: String? = null,
        size: Double? = null,
        cover: String? = null,
        only: List<String>? = null,
        zip: Boolean? = null,
        keepExisting: Boolean? = null,
        move: Boolean? = null,
        keep: List<String>? = null,
        oneFile: Boolean? = null,
    ): Promise<Copied> = host.folders.copy(options(
        "key" to key, "source" to source, "target" to target, "label" to label, "size" to size, "cover" to cover, "only" to only,
        "zip" to zip, "keepExisting" to keepExisting, "move" to move, "keep" to keep, "oneFile" to oneFile,
    ))

    /** Up to 1 MiB of a file from [offset], each byte as one character (0–255), for reading binary headers. */
    fun bytes(path: String, offset: Double, length: Int): Promise<String> = host.folders.bytes(path, offset, length)

    /** Copies up to 8 MiB of a file from [offset] into [to] in the add-on's files, such as an image to show; resolves to the bytes copied. */
    fun extract(path: String, offset: Double, length: Int, to: String): Promise<Int> = host.folders.extract(path, offset, length, to)

    /**
     * Shares a granted folder, one the user confirmed or one inside it, with other apps: it appears in Android's file
     * picker as [label], and [uri] hands its files to an app that [Packages.start] opens. Needs `files.share`.
     */
    fun share(path: String, label: String? = null) { host.folders.share(path, label) }

    /** Stops sharing a folder; false when it was not shared. */
    fun unshare(path: String): Boolean = host.folders.unshare(path)

    /** The folders the add-on shares that are still granted. */
    fun shared(): Array<SharedFolder> = host.folders.shared()

    /** A content URI for a file or folder of a shared folder: a `document`, the `tree` of a folder, or a plain `file`. */
    fun uri(path: String, kind: String = "document"): String = host.folders.uri(path, kind)

    /** Whether DroidDeck has all-files access, which writing most of shared storage takes. */
    fun access(): Boolean = host.folders.access()

    /** Opens Android's all-files access switch for DroidDeck; false when it already has it. */
    fun askAccess(): Boolean = host.folders.askAccess()
}

/** The game library of every store. Needs `library.read`; installs and uninstalls need `library.manage`. */
class Library internal constructor() {
    fun games(): Promise<Array<Game>> = host.library.games()

    /** Reloads the libraries of the stores the user is signed in to; call [games] again later. */
    fun refresh() { host.library.refresh() }

    /** A Steam game's build sizes and branches; [os] is `windows`, `linux` or `macos`. Answers are kept until DroidDeck restarts. */
    fun steamPlan(appId: Int, os: String = "windows", branch: String = "public"): Promise<SteamPlan> = host.library.steamPlan(appId, os, branch)

    /**
     * A game's files straight from [store] (`steam` or `gog`) into the granted folder [target], without installing the
     * game, as a row of the Downloads tab. Needs `downloads` and `folders` too; Steam must not be running.
     */
    fun export(
        key: String,
        store: String,
        id: String,
        target: String,
        label: String? = null,
        size: Double? = null,
        cover: String? = null,
        os: String? = null,
        branch: String? = null,
    ): Promise<ExportedGame> = host.library.export(options(
        "key" to key, "store" to store, "id" to id, "target" to target, "label" to label, "size" to size, "cover" to cover, "os" to os, "branch" to branch,
    ))

    /** Opens the store's install for an owned game; the launcher may ask where. */
    fun install(store: String, id: String) { host.library.install(store, id) }

    /** Uninstalls an installed game as its store does. Resolves when the store is done. */
    fun uninstall(store: String, id: String): Promise<Any?> = host.library.uninstall(store, id)
}

/** The launcher's state now; the `app.foreground` and `app.session` events report its changes. */
class Launcher internal constructor() {
    /** Whether one of the launcher's screens is in front. */
    fun foreground(): Boolean = host.launcher.foreground()

    /** Whether a game session runs. */
    fun session(): Boolean = host.launcher.session()

    /** Whether the Linux runtime is set up. */
    fun runtime(): Boolean = host.launcher.runtime()

    /** Whether the device is on Wi-Fi or Ethernet. From the first call on, `launcher.network` reports each change with `{ wifi }`. */
    fun wifi(): Boolean = host.launcher.wifi()
}

/**
 * Programs the package ships as `bin/<abi>/<name>` for the names the manifest lists under `programs`. Needs
 * `process.native`, which only a package signed by a privileged key gets. A program started with `lines` sends each
 * output line as `process.output` with `{ handle, line }`; each one's end arrives as `process.exit` with
 * `{ handle, code, last }`, its last line. Every program ends when the add-on stops or the app crashes.
 */
class Processes internal constructor() {
    fun paths(): ProcessPaths = host.process.paths()

    /** [path] with links and `..` resolved, as the launcher checks paths. */
    fun canonical(path: String): String = host.process.canonical(path)

    /** Whether the package ships [program] for one of the device's ABIs. */
    fun has(program: String): Boolean = host.process.has(program)

    /** Deletes a file or folder in [ProcessPaths.files] or [ProcessPaths.home], not either itself; resolves with whether it existed. */
    fun remove(path: String): Promise<Boolean> = host.process.remove(path)

    /**
     * Starts [program] with [args] in [cwd] (an absolute path in [ProcessPaths.files] or [ProcessPaths.home], the home
     * when left out) and resolves with its handle. [env] adds to the launcher's environment, with `HOME` set to the
     * home; `LD_` variables are refused. [stdin] is written and closed. Output goes to [log] in the add-on's files, up
     * to [logLimit] bytes (4 MiB when left out); with [rotate] an earlier log moves to `<log>.old` first.
     */
    fun start(
        program: String,
        args: List<String> = emptyList(),
        env: Map<String, String>? = null,
        cwd: String? = null,
        stdin: String? = null,
        log: String? = null,
        logLimit: Int? = null,
        rotate: Boolean = false,
        lines: Boolean = false,
    ): Promise<String> = host.process.start(
        program,
        options("args" to args, "env" to env, "cwd" to cwd, "stdin" to stdin, "log" to log, "logLimit" to logLimit, "rotate" to rotate, "lines" to lines),
    )

    /** Runs [program] to its end, for at most [timeout] ms (up to 300,000), and resolves with its code and the last 64 KiB it wrote. */
    fun run(
        program: String,
        args: List<String> = emptyList(),
        env: Map<String, String>? = null,
        cwd: String? = null,
        stdin: String? = null,
        timeout: Int? = null,
    ): Promise<ProcessResult> = host.process.run(program, options("args" to args, "env" to env, "cwd" to cwd, "stdin" to stdin, "timeout" to timeout))

    /** Resolves with the exit code once the program ends, or null after [timeout] ms (up to 30,000) or for an unknown handle. */
    fun wait(handle: String, timeout: Int = 10_000): Promise<Int?> = host.process.wait(handle, timeout)

    /** Asks the program to end, ends it after [grace] ms (up to 30,000), and resolves with its exit code, or null if it still runs. */
    fun stop(handle: String, grace: Int = 3_000): Promise<Int?> = host.process.stop(handle, grace)

    /** Ends the program at once. */
    fun kill(handle: String) { host.process.kill(handle) }

    fun running(): Array<String> = host.process.running()

    /**
     * Sends an HTTP/1.1 request to the program listening on the Unix [socket], an absolute path in [ProcessPaths.files]
     * or [ProcessPaths.home] of at most 107 bytes, and resolves with the answer, error statuses included. [timeout] is
     * up to 120,000 ms, 10,000 when left out.
     */
    fun request(
        socket: String,
        path: String = "/",
        method: String = "GET",
        headers: Map<String, String>? = null,
        body: String? = null,
        timeout: Int? = null,
    ): Promise<LocalResponse> = host.process.request(
        socket, options("path" to path, "method" to method, "headers" to headers, "body" to body, "timeout" to timeout),
    )

    /** The first of [count] ports from [from] that neither another program nor [skip] holds, or null. */
    fun freePort(from: Int, count: Int = 50, tcp: Boolean = true, udp: Boolean = false, skip: List<Int> = emptyList()): Promise<Int?> =
        host.process.freePort(options("from" to from, "count" to count, "tcp" to tcp, "udp" to udp, "skip" to skip))
}

/**
 * Keeps the launcher running in the background with a notification the add-on describes; needs `background.service`.
 * A tap opens [route], one of the add-on's navigation entries (the first when left out); each of up to three [actions],
 * `id to label`, arrives as `service.action` with `{ id }`. It ends when the add-on stops.
 */
class BackgroundService internal constructor() {
    /** False when Android does not let the launcher start it now, as from the background. */
    fun start(
        title: String,
        text: String? = null,
        progress: Double? = null,
        busy: Boolean = false,
        actions: List<Pair<String, String>> = emptyList(),
        route: String? = null,
    ): Boolean = host.service.start(spec(title, text, progress, busy, actions, route))

    /** Changes the notification of a running service; false when none runs. */
    fun update(
        title: String,
        text: String? = null,
        progress: Double? = null,
        busy: Boolean = false,
        actions: List<Pair<String, String>> = emptyList(),
        route: String? = null,
    ): Boolean = host.service.update(spec(title, text, progress, busy, actions, route))

    fun stop() { host.service.stop() }

    fun running(): Boolean = host.service.running()

    private fun spec(title: String, text: String?, progress: Double?, busy: Boolean, actions: List<Pair<String, String>>, route: String?): dynamic =
        options(
            "title" to title, "text" to text, "progress" to (progress ?: if (busy) true else null),
            "actions" to actions.map { (id, label) -> mapOf("id" to id, "label" to label) }, "route" to route,
        )
}

/**
 * Pages in the launcher's web view; needs `web.view`. [script] runs after each page loads. The page closes when the
 * add-on stops.
 */
class Web internal constructor() {
    /** An https page of a host under `network.hosts`; links to other hosts stay closed. */
    fun open(url: String, title: String? = null, script: String? = null) {
        host.web.open(options("url" to url, "title" to title, "script" to script))
    }

    /**
     * The page the add-on's program serves on the Unix [socket], with [headers] added to every request; needs
     * `process.native` too. Only the web view reaches it; other apps on the device cannot.
     */
    fun openLocal(socket: String, headers: Map<String, String>? = null, title: String? = null, script: String? = null) {
        host.web.open(options("socket" to socket, "headers" to headers, "title" to title, "script" to script))
    }

    fun close() { host.web.close() }
}

/**
 * An entry of the Library: it sorts into All, Favorites, search and the add-on's own Library tab, and opens [screen]
 * with [params] in the detail pane. [image] is the portrait art and [wide] the landscape art: `@asset:` or a package
 * path, `file:` for the add-on's files, or `package:<name>` for an app's icon (which needs `packages.query`). [group]
 * is the platform it is listed under when the Library groups by platform, [badge] a short label on its tile, and an
 * entry that is not [installed] sorts among the games that are not.
 */
class LibraryEntry(
    val id: String,
    val title: String,
    val screen: String,
    val params: Map<String, Any?>? = null,
    val image: String? = null,
    val wide: String? = null,
    val group: String? = null,
    val badge: String? = null,
    val installed: Boolean = true,
)

/**
 * A card of the Desktop page's dock. It opens [screen] with [params], or calls the exported function [action] with
 * `{ id }`. An [available] card sorts after the separator, as apps to get do; [progress] (0–100, -1 for busy) replaces
 * [badge]. With [emulator], the ID of one of `app.emulators.list()`, the card takes that emulator's place, and shows its
 * icon when [image] is left out.
 */
class DesktopCard(
    val id: String,
    val title: String,
    val screen: String? = null,
    val params: Map<String, Any?>? = null,
    val action: String? = null,
    val subtitle: String? = null,
    val image: String? = null,
    val badge: String? = null,
    val progress: Int? = null,
    val available: Boolean = false,
    val emulator: String? = null,
)

/** The add-on's entries in the Library and on the Desktop page. Needs `library.entries`. They go when the add-on stops. */
class Entries internal constructor() {
    /** Replaces the add-on's Library entries; their tab is called [tab], the add-on's name when left out. At most 20,000. */
    fun library(entries: List<LibraryEntry>, tab: String? = null) {
        host.entries.set("library", toJs(entries.map {
            options(
                "id" to it.id, "title" to it.title, "screen" to it.screen, "params" to it.params, "image" to it.image, "wide" to it.wide,
                "group" to it.group, "badge" to it.badge, "installed" to it.installed,
            )
        }), options("label" to tab))
    }

    /** Replaces the add-on's Desktop cards, at most 64. */
    fun desktop(cards: List<DesktopCard>) {
        host.entries.set("desktop", toJs(cards.map {
            options(
                "id" to it.id, "title" to it.title, "screen" to it.screen, "params" to it.params, "action" to it.action, "subtitle" to it.subtitle,
                "image" to it.image, "badge" to it.badge, "progress" to it.progress, "available" to it.available, "emulator" to it.emulator,
            )
        }))
    }

    /** Takes all of the add-on's entries away. */
    fun clear() { host.entries.clear() }
}

/** Game sessions: programs started in one (`session.run`) and granted folders mounted in each (`session.mounts`). */
class Session internal constructor() {
    /**
     * Starts [program], an absolute path inside the session such as an AppImage under /opt/appimages, with [args], at
     * most 64. Only while one of the add-on's screens is open and no session runs. [title] names the session, and
     * [atPanel] draws it at the panel's own resolution.
     */
    fun run(program: String, args: List<String> = emptyList(), title: String? = null, atPanel: Boolean = false): Boolean =
        host.session.run(options("program" to program, "args" to args, "title" to title, "atPanel" to atPanel))

    /** Whether a session runs now. */
    fun running(): Boolean = host.session.running()

    /**
     * Mounts a granted folder, one the user confirmed or one inside it, at [guest], a path under /mnt/ such as
     * /mnt/roms/Card, in every session that starts from now on. Needs `folders` too. At most 8; returns the mount point.
     */
    fun mount(path: String, guest: String): String = host.session.mount(path, guest)

    /** False when nothing was mounted at [guest]. */
    fun unmount(guest: String): Boolean = host.session.unmount(guest)

    fun mounts(): Array<Mount> = host.session.mounts()

    /** Where a granted file or folder appears inside a session, or null when no session reaches it. Needs `folders`. */
    fun guestPath(path: String): String? = host.session.guestPath(path)
}

/** The emulators DroidDeck runs in its Linux session, as it ships them. */
class Emulators internal constructor() {
    fun list(): Array<Emulator> = host.emulators.list()

    /**
     * Starts the game at [path], a granted file, in the emulator [id], as DroidDeck starts its own ROMs. Needs
     * `session.run` and `folders`, and only while one of the add-on's screens is open.
     */
    fun start(id: String, path: String): Boolean = host.emulators.start(id, path)

    /** DroidDeck's ROM folder, granted to the add-on as if the user had confirmed it, or null when none is set. Needs `folders`. */
    fun romsFolder(): String? = host.emulators.romsFolder()

    /**
     * Installs, or updates, the emulator [id] from DroidDeck's own package list, as its desktop card does. Needs
     * `desktop.packages`. `emulators.progress` delivers `{ id, stage, percent }` meanwhile.
     */
    fun install(id: String): Promise<Boolean> = host.emulators.install(id)

    /** Removes the installed emulator [id]. Needs `desktop.packages`. */
    fun remove(id: String): Promise<Boolean> = host.emulators.remove(id)
}

/**
 * AppImages in DroidDeck's Linux runtime, installed through its own package installer. Needs `desktop.packages`;
 * installs need `network` too. `desktop.progress` delivers `{ id, stage, percent }` while one installs.
 */
class Desktop internal constructor() {
    /** The packages this add-on installed that are still there. */
    fun installed(): Array<DesktopPackage> = host.desktop.installed()

    /** Whether a session runs or another install is busy, when installs and removals wait. */
    fun busy(): Boolean = host.desktop.busy()

    /**
     * Installs the AppImage at [url], https on a host under `network.hosts`, after checking it against [sha256]. [id]
     * is 2–40 lower-case letters, digits or `-`, and the program lands at /opt/appimages/<id>.AppImage. IDs of
     * DroidDeck's own packages and of other add-ons' are refused. [icon] and [category] go into its desktop entry.
     */
    fun install(
        id: String,
        name: String,
        url: String,
        sha256: String,
        version: String? = null,
        size: Double? = null,
        icon: String? = null,
        category: String? = null,
        notes: String? = null,
    ): Promise<DesktopPackage> = host.desktop.install(options(
        "id" to id, "name" to name, "url" to url, "sha256" to sha256, "version" to version, "size" to size,
        "icon" to icon, "category" to category, "notes" to notes, "kind" to "appimage",
    ))

    /** Removes a package this add-on installed. */
    fun remove(id: String): Promise<Boolean> = host.desktop.remove(id)
}

