package com.droiddeck.addon

// What host functions return: JSON objects, described as external interfaces. Numbers that can pass 2^31, such as
// sizes in bytes and times in milliseconds since 1970, are Double.

external interface FileEntry {
    val name: String
    val folder: Boolean
    val size: Double
    val modified: Double
}

external interface Response {
    /** True for a status from 200 to 299. */
    val ok: Boolean
    val status: Int
    /** Header names in lower case. */
    val headers: dynamic
    val body: String
    /** The URL that answered, after redirects. */
    val url: String
    /** With the request's `json` shape: what it kept, or null for an answer that is not a success. */
    val json: dynamic
    /** With the request's `save` path: the bytes written there, or null for an answer that is not a success. */
    val saved: Double?
}

/** An installed app, from [Packages.info]. */
external interface PackageInfo {
    val name: String
    val versionName: String?
    val versionCode: Double
    /** When it was installed or last updated. */
    val updatedAt: Double
    /** SHA-256 digests of its signing certificates, in lower case. */
    val signers: Array<String>
    val targetSdk: Int
    /** The Android permissions it asks for. */
    val permissions: Array<String>
    /** Those of [permissions] it holds now. */
    val granted: Array<String>
    /** Whether it has a launcher entry that [Packages.launch] opens. */
    val launchable: Boolean
    /** The name the app shows. */
    val label: String?
    /** The package of the app that installed it, `launcher` when DroidDeck did, or null when Android does not say. */
    val installer: String?
}

/** A row of the Downloads tab. */
external interface DownloadStatus {
    val key: String
    /** `queued`, `running`, `paused`, `installed`, `failed` or `cancelled`. */
    val state: String
    /** `manifest`, `download`, `verify`, `install` or `done`. */
    val stage: String
    val done: Double
    val total: Double
    /** Place in the queue while it waits. */
    val position: Int
    /** Bytes a second, 0 when not moving. */
    val speed: Double
    /** Seconds left, or -1 when unknown. */
    val eta: Double
    /** False once the job can no longer be stopped, as while Android's install prompt is open. */
    val stoppable: Boolean
    val error: String?
}

external interface InstalledApk {
    @JsName("package")
    val packageName: String
    val versionName: String?
    val versionCode: Double
}

external interface FetchedFile {
    val path: String
    val size: Double
}

/** What a file or folder is. */
external interface FileStat {
    /** `file` or `folder`. */
    val kind: String
    /** In bytes; 0 for a folder ([Folders.size] adds one up). */
    val size: Double
    val modified: Double
}

external interface FolderEntry : FileStat {
    val name: String
}

external interface WalkEntry : FileStat {
    /** The path below the folder walked, with `/`. */
    val path: String
    /** A folder that holds one of the names in `skipInside`, so what lies in it is not listed. */
    val sealed: Boolean?
}

external interface Walk {
    val entries: Array<WalkEntry>
    /** Whether the limit cut the listing short. */
    val truncated: Boolean
}

external interface SharedFolder {
    val path: String
    val label: String
}

external interface ZipEntry {
    val name: String
    val size: Double
}

/** What a copy made. [origin] is the store install a move took its files from. */
external interface Copied {
    val path: String
    val size: Double
    val origin: CopyOrigin?
}

external interface CopyOrigin {
    val store: String
    val id: String
    /** The move took the whole install, whose record [Library.uninstall] then removes. */
    val whole: Boolean
}

/** An owned or installed game. A store's installs come first; an owned game is listed again when it is installed. */
external interface Game {
    /** The store, such as `steam`, `gog` or `epic`. */
    val store: String
    /** The game's ID in that store; for Steam its app ID. */
    val id: String
    val title: String
    val installed: Boolean
    /** Where it is installed; a granted folder while the add-on runs. */
    val folder: String?
    /** In bytes, when the store says. */
    val size: Double
    val cover: String?
}

external interface SteamBranch {
    val name: String
    val description: String
    val buildId: Double
}

/** What exporting a Steam game's build would take. */
external interface SteamPlan {
    val downloadBytes: Double
    val installBytes: Double
    val buildId: Double
    val branches: Array<SteamBranch>
    /** Why Steam did not answer, in the user's language; the branches may still be listed. */
    val error: String?
}

external interface ExportedGame {
    val path: String
}

/** The game a page shows, passed to the manifest's `gameActions` function. */
external interface GamePage {
    val store: String?
    val id: String?
    val title: String?
    val steamAppId: Int?
}

/** A button on a game's page; it opens [screen] of the package with [params]. Build one with [gameAction]. */
external interface GameAction {
    val label: String
    val screen: String
    val params: dynamic
}

fun gameAction(label: String, screen: ScreenPath, vararg params: Pair<String, Any?>): GameAction =
    obj("label" to label, "screen" to screen.path, "params" to obj(*params)).unsafeCast<GameAction>()

/**
 * The argument of an export a screen action calls: the action's `args`, plus [value] and [valid] from the input that
 * fired it. Extend it with the args an action passes.
 */
external interface ActionEvent {
    val value: dynamic
    val valid: Boolean?
}

/** Absolute folders for [Processes]: the add-on's files, its programs' home outside the files quota, and the launcher's. */
external interface ProcessPaths {
    /** Where `app.files` reads and writes. */
    val files: String
    /** For what programs keep and the files quota should not count, such as a database. */
    val home: String
    val cache: String
    /** The launcher's folder on shared storage. */
    val external: String
    /** The launcher's own storage: its private folder, then its folder on each storage volume. */
    val storage: Array<String>
    /** The add-ons' own folder, which [Folders.pick] never offers. */
    val addons: String
}

external interface ProcessResult {
    /** Null when the program ran past its timeout. */
    val code: Int?
    val output: String
    val timedOut: Boolean
}

/** An answer of [Processes.request]. */
external interface LocalResponse {
    val status: Int
    /** Header names in lower case. */
    val headers: dynamic
    val body: String
}

external interface Mount {
    val path: String
    val guest: String
}

external interface Emulator {
    val id: String
    val name: String
    /** The systems it plays, such as `PS2`. */
    val system: String
    /** Its path inside the session. */
    val program: String
    val installed: Boolean
    /** The file extensions of the games it starts, without the dot. */
    val extensions: Array<String>
    /** The ROM folder's subfolders DroidDeck looks for its games in, such as `ps2`. */
    val folders: Array<String>
    val atPanel: Boolean
}

external interface DesktopPackage {
    val id: String
    val version: String
    /** Its path inside the session, for [Session.run]. */
    val program: String
}

external interface DesktopProgress {
    val id: String
    val stage: String
    /** 0–100, or -1 while busy without a measure. */
    val percent: Int
}

