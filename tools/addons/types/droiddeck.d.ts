// The DroidDeck add-on API, version 1: the global `app` an add-on's scripts talk to.
//
// `dlc.py build` type-checks src/ against this file and against the declarations it generates in .droiddeck/ from
// manifest.json, storage/schema.json and the default locale. Those fill in the interfaces of `DroidDeckAddon`, so setting
// keys, table rows, locale keys and screen paths are checked. Without them the same names are plain strings.

declare namespace DroidDeckAddon {
  /** The API version this file describes, as `apiVersion` in manifest.json names it. */
  type ApiVersion = 1;

  /** Values that cross between an add-on and the host are copied as JSON values. */
  type Json = null | boolean | number | string | Json[] | { [key: string]: Json };

  /** Settings declared in manifest.json, by key. Generated. */
  interface Settings {}

  /** Tables declared in storage/schema.json and their rows. Generated. */
  interface Tables {}

  /** Keys of the default locale. Generated. */
  interface Locale {}

  /** Screens in the package (`ui/main.json`, …). Generated. */
  interface Screens {}

  /** Events the manifest declares under `events`. Generated. */
  interface Events {}

  /** The names of [T], or any string while nothing was generated. */
  type Key<T> = [keyof T] extends [never] ? string : Extract<keyof T, string>;

  type SettingKey = Key<Settings>;
  type SettingValue<K extends string> = K extends keyof Settings ? Settings[K] : Json;
  type TableName = Key<Tables>;
  type Row<T extends string> = T extends keyof Tables ? Tables[T] : { id: number; [column: string]: Json };
  type LocaleKey = Key<Locale>;
  type ScreenPath = Key<Screens>;
  type EventName = Key<Events>;

  type Permission =
    | "notifications"
    | "network"
    | "downloads"
    | "packages.query"
    | "packages.launch"
    | "packages.install"
    | "folders"
    | "files.share"
    | "media.playback"
    | "library.read"
    | "library.manage"
    | "library.entries"
    | "session.mounts"
    | "background.service"
    | "web.view"
    | "process.native";

  /** A comparison in a `where` object. Several in one object must all hold. */
  interface Condition<T> {
    "="?: T | null;
    "!="?: T | null;
    "<"?: T;
    "<="?: T;
    ">"?: T;
    ">="?: T;
    /** SQL LIKE with `%` and `_`; `\` escapes them. */
    like?: string;
    in?: T[];
  }

  /** Rows whose columns all match: a value means equality, an object a set of comparisons. */
  type Where<R> = { [C in keyof R]?: R[C] | Condition<Exclude<R[C], null>> };

  interface Query<R> {
    where?: Where<R>;
    orderBy?: Extract<keyof R, string>;
    desc?: boolean;
    /** At most this many rows, 100 when left out. */
    limit?: number;
    offset?: number;
  }

  interface FileEntry {
    name: string;
    folder: boolean;
    size: number;
    /** Milliseconds since 1970. */
    modified: number;
  }

  interface Dialog {
    title?: string;
    text?: string;
    /** The confirming button's label, "OK" when left out. Text may be `@locale:key`. */
    confirm?: string;
    /** The other button; without it the dialog has only one. */
    dismiss?: string;
  }

  interface Notification {
    /** Showing the same id again replaces that notification; "main" when left out. */
    id?: string;
    title?: string;
    text?: string;
    /** 0 to 1 for a bar, true for an indeterminate one. */
    progress?: number | boolean;
    ongoing?: boolean;
  }

  interface Request {
    /** An https URL whose host is listed under network.hosts. */
    url: string;
    method?: "GET" | "POST" | "PUT" | "PATCH" | "DELETE" | "HEAD";
    headers?: { [name: string]: string };
    body?: string;
    /** Milliseconds, 1,000 to 60,000; 15,000 when left out. */
    timeout?: number;
    /**
     * Reads a successful answer of up to 64 MiB as JSON, keeping only what the shape names, into `json`; `body` is then
     * empty. For feeds too large to parse whole.
     */
    json?: JsonShape;
  }

  /**
   * `true` keeps a value whole. An object keeps the keys it lists, `"*"` every other key, and with `"$if"` only objects
   * whose kept fields hold one of the listed values. A one-element array shapes each element. Values of another kind
   * than the shape expects are left out.
   */
  type JsonShape = true | JsonShape[] | { $if?: { [field: string]: Json[] }; [key: string]: JsonShape | { [field: string]: Json[] } | undefined };

  interface Response {
    /** True for a status from 200 to 299. */
    ok: boolean;
    status: number;
    /** Header names in lower case. */
    headers: { [name: string]: string };
    body: string;
    /** The URL that answered, after redirects. */
    url: string;
    /** With the request's `json` shape: what it kept, or null for an answer that is not a success. */
    json?: Json;
  }

  /** An installed app, from `app.packages.info`. */
  interface PackageInfo {
    name: string;
    versionName: string | null;
    versionCode: number;
    /** When it was installed or last updated, in milliseconds since 1970. */
    updatedAt: number;
    /** SHA-256 digests of its signing certificates, in lower case. */
    signers: string[];
    targetSdk: number;
    /** The Android permissions it asks for. */
    permissions: string[];
    /** Those of `permissions` it holds now. */
    granted: string[];
    /** Whether it has a launcher entry that `app.packages.launch` opens. */
    launchable: boolean;
  }

  /**
   * A row of the Downloads tab. Every job of an add-on has a key of its own; `app.downloads.status`, `list` and `cancel`
   * cover copies and exports too.
   */
  interface Job {
    /** 1–64 letters, digits, '.', '_' or '-'; a key whose row is still active cannot be queued again. */
    key: string;
    /** What the row shows. */
    label?: string;
    /** In bytes, for the row's progress. */
    size?: number;
    /** An https image for the row. */
    cover?: string;
  }

  interface DownloadJob extends Job {
    /** An https URL whose host is listed under network.hosts; redirects may lead elsewhere. */
    url: string;
    /** Checked once the file has arrived. */
    sha256?: string;
  }

  interface ApkJob extends DownloadJob {
    /** The URL serves a ZIP archive; this picks the APK in it: its `path`, else the first whose name matches `entry`. */
    zip?: { path?: string; entry?: string; sha256?: string };
    /** Refuses the APK unless it is this package and is signed by one of these keys. */
    expect?: { package?: string; signers?: string[] };
  }

  interface FetchJob extends DownloadJob {
    /** Where the file goes, in the add-on's files. */
    to: string;
  }

  /** Copies a folder, or the named files and folders in it, from one granted folder into another. */
  interface CopyJob extends Job {
    source: string;
    /** A folder, or with `zip` the path of the archive, ending in .zip. */
    target: string;
    /** Names (relative paths, matched without case up to five folders deep) to take; all of `source` when left out. */
    only?: string[];
    zip?: boolean;
    /** A new archive goes beside an existing one, numbered, instead of replacing it. Not with `move`. */
    keepExisting?: boolean;
    /** Each source file is removed once its copy is in place; a stopped move resumes where it stopped. */
    move?: boolean;
    /** Relative paths a move leaves in the source. */
    keep?: string[];
    /** `only` names one file, which lands in `target`, even while a stopped move has already taken it from `source`. */
    oneFile?: boolean;
  }

  /**
   * What a copy made. `origin` is the store install a move took its files from; with `whole`, the move took the whole
   * install, whose record `app.library.uninstall` then removes.
   */
  interface Copied {
    path: string;
    size: number;
    origin: { store: string; id: string; whole: boolean } | null;
  }

  /** What a file or folder is, from `app.folders.stat` and `list`. */
  interface FileStat {
    kind: "file" | "folder";
    /** In bytes; 0 for a folder (`app.folders.size` adds one up). */
    size: number;
    /** Milliseconds since 1970. */
    modified: number;
  }

  /** An owned or installed game. A store's installs come first; an owned game is listed again when it is installed. */
  interface Game {
    /** The store's ID, such as "steam", "gog" or "epic". */
    store: string;
    /** The game's ID in that store; for Steam its app ID. */
    id: string;
    title: string;
    installed: boolean;
    /** Where it is installed; a granted folder while the add-on runs. */
    folder?: string;
    /** In bytes, when the store says. */
    size: number;
    cover?: string | null;
  }

  interface SteamBranch {
    name: string;
    description: string;
    buildId: number;
  }

  /** The game a page shows, passed to the manifest's `gameActions` function. */
  interface GamePage {
    store: string | null;
    id: string | null;
    title: string | null;
    steamAppId: number | null;
  }

  /** A button on a game's page; it opens `screen` of the package with `params`. */
  interface GameAction {
    label: string;
    screen: ScreenPath;
    params?: { [key: string]: Json };
  }

  /** What exporting a Steam game's build would take, from `app.library.steamPlan`. */
  interface SteamPlan {
    downloadBytes: number;
    installBytes: number;
    buildId: number;
    branches: SteamBranch[];
    /** Why Steam did not answer, in the user's language; the branches may still be listed. */
    error: string | null;
  }

  /** A game's files straight from its store into a granted folder, without installing it. */
  interface ExportJob extends Job {
    store: "steam" | "gog";
    id: string;
    target: string;
    /** For Steam: the build to take; "windows" by default. */
    os?: "windows" | "linux" | "macos";
    /** For Steam: "public" by default. */
    branch?: string;
  }

  interface DownloadStatus {
    key: string;
    state: "queued" | "running" | "paused" | "installed" | "failed" | "cancelled";
    stage: "manifest" | "download" | "verify" | "install" | "done";
    done: number;
    total: number;
    /** Place in the queue while it waits. */
    position: number;
    /** Bytes a second, 0 when not moving. */
    speed: number;
    /** Seconds left, or -1 when unknown. */
    eta: number;
    /** False once a job can no longer be stopped, as while Android's install prompt is open. */
    stoppable: boolean;
    error: string | null;
  }

  /** What a host event or another add-on's event delivers. */
  type Listener = (payload: Json, name: string, sender: string | null) => void;

  /** A timer or subscription handle. */
  type Handle = number;
}

/**
 * The argument of an export a screen action calls: the action's `args`, plus `value` (and `valid`) from the input that
 * fired it.
 */
type ActionEvent<T extends object = {}> = T & { value?: DroidDeckAddon.Json; valid?: boolean };

declare const app: {
  readonly addon: { readonly id: string; readonly version: string; readonly apiVersion: DroidDeckAddon.ApiVersion };

  /** Writes to the add-on's log, which the manager shows. */
  readonly log: {
    debug(...values: unknown[]): void;
    info(...values: unknown[]): void;
    warn(...values: unknown[]): void;
    error(...values: unknown[]): void;
  };

  readonly locale: {
    /** The text of [key] in the user's language; `{1}`, `{2}`, … take [args]. Keys ending in .one/.other pick by the first number. */
    get(key: DroidDeckAddon.LocaleKey, ...args: unknown[]): string;
    /** The user's language tag, such as `de-DE`. */
    language(): string;
    /** [value] with [digits] decimals (0 by default, at most 6), written as the device writes numbers: `81,3` in German. */
    number(value: number, digits?: number): string;
  };

  /** The values screens bind to as `state.…`. Paths are dot-separated, such as `user.name`. */
  readonly state: {
    get<T = DroidDeckAddon.Json>(path?: string): T | null;
    set(path: string, value: unknown): void;
    /** Sets several top-level values at once. */
    update(values: { [key: string]: unknown }): void;
  };

  /** Settings declared in manifest.json; the host draws them under Settings › Plugins. */
  readonly settings: {
    get<K extends DroidDeckAddon.SettingKey>(key: K): DroidDeckAddon.SettingValue<K>;
    /** Stores [value], or the default for null. */
    set<K extends DroidDeckAddon.SettingKey>(key: K, value: DroidDeckAddon.SettingValue<K> | null): void;
    all(): { [K in DroidDeckAddon.SettingKey]: DroidDeckAddon.SettingValue<K> };
  };

  /** A key-value store kept with the add-on's data. */
  readonly storage: {
    get<T = DroidDeckAddon.Json>(key: string): T | null;
    set(key: string, value: unknown): void;
    remove(key: string): void;
    keys(): string[];
  };

  /** The tables of storage/schema.json. Every row has an `id`; other columns may be null. */
  readonly db: {
    /** Adds a row and returns its id. */
    insert<T extends DroidDeckAddon.TableName>(table: T, row: Partial<Omit<DroidDeckAddon.Row<T>, "id">>): number;
    query<T extends DroidDeckAddon.TableName>(table: T, query?: DroidDeckAddon.Query<DroidDeckAddon.Row<T>>): DroidDeckAddon.Row<T>[];
    /** Changes the rows [where] matches, all rows for null, and returns how many changed. */
    update<T extends DroidDeckAddon.TableName>(table: T, where: DroidDeckAddon.Where<DroidDeckAddon.Row<T>> | null, values: Partial<Omit<DroidDeckAddon.Row<T>, "id">>): number;
    /** Deletes the rows [where] matches, all rows for null, and returns how many went. */
    delete<T extends DroidDeckAddon.TableName>(table: T, where: DroidDeckAddon.Where<DroidDeckAddon.Row<T>> | null): number;
    count<T extends DroidDeckAddon.TableName>(table: T, where?: DroidDeckAddon.Where<DroidDeckAddon.Row<T>> | null): number;
  };

  /** Text files in the add-on's own folder, within its quota. Paths are relative, such as `cache/list.json`. */
  readonly files: {
    read(path: string): string;
    write(path: string, text: string): void;
    append(path: string, text: string): void;
    list(folder?: string): DroidDeckAddon.FileEntry[];
    exists(path: string): boolean;
    delete(path: string): boolean;
    size(path: string): number;
  };

  readonly events: {
    /**
     * Calls [listener] for [name]: a host event (`app.foreground`, `app.session`, `addon.enabled`, `addon.disabled`,
     * `settings.changed`, `storage.changed`, `downloads.changed`) or another add-on's `<id>:<event>`.
     */
    on(name: string, listener: DroidDeckAddon.Listener): DroidDeckAddon.Handle;
    off(handle: DroidDeckAddon.Handle): void;
    /** Sends `<this id>:<name>` to every add-on that listens; [name] must be declared under `events`. */
    emit(name: DroidDeckAddon.EventName, payload?: unknown): void;
  };

  /** Timers on the add-on's thread; they end when the add-on stops. `setTimeout` and `setInterval` use them too. */
  readonly tasks: {
    after(ms: number, fn: () => void): DroidDeckAddon.Handle;
    /** At least every 100 ms. */
    every(ms: number, fn: () => void): DroidDeckAddon.Handle;
    cancel(handle: DroidDeckAddon.Handle): void;
  };

  readonly ui: {
    /** Shows a screen of the package; it reads [params] as `params.…`. */
    open(screen: DroidDeckAddon.ScreenPath, params?: { [key: string]: unknown }): void;
    back(): void;
    toast(text: string): void;
    /** Puts text on the clipboard, such as a path for the user to paste into another app's picker. */
    copy(text: string): void;
    /** Opens an https URL in the browser; only while one of the add-on's screens is open. */
    browse(url: string): void;
    /** Resolves with the button the user chose. A newer dialog dismisses an open one. */
    dialog(dialog: DroidDeckAddon.Dialog): Promise<"confirm" | "dismiss">;
  };

  /** The tabs the manifest declares under `navigation`. */
  readonly navigation: {
    /** Opens a launcher route, such as one of this add-on's tabs. */
    open(route: string): void;
    /** A dot for true, a number for a count; false, 0 or null removes it. */
    badge(id: string, value: boolean | number | null): void;
  };

  readonly permissions: {
    /** Whether [name] is declared in manifest.json and granted by the user. */
    has(name: DroidDeckAddon.Permission): boolean;
    list(): DroidDeckAddon.Permission[];
  };

  readonly addons: {
    /** The installed version of another add-on, or null. */
    installed(id: string): string | null;
    /** Calls a function the other add-on lists under `exports`; it must be under `dependencies` here. */
    call<T = DroidDeckAddon.Json>(id: string, fn: string, ...args: unknown[]): Promise<T>;
  };

  /** Needs the `notifications` permission. */
  readonly notify: {
    show(notification: DroidDeckAddon.Notification): boolean;
    cancel(id?: string): void;
  };

  /** Needs the `network` permission; reaches only the hosts under network.hosts. */
  readonly net: {
    /** Fulfills for every HTTP answer, error statuses included, and rejects when there is none. */
    request(request: DroidDeckAddon.Request): Promise<DroidDeckAddon.Response>;
  };

  readonly packages: {
    /** The installed apps among `names`; others are left out. Needs `packages.query`. */
    info(names: string[]): Promise<DroidDeckAddon.PackageInfo[]>;
    /** The SHA-256 of an installed app's APK, or null when it is not installed. Needs `packages.query`. */
    digest(name: string): Promise<string | null>;
    /** The CPU types this device runs, preferred first. */
    abis(): string[];
    /** Android's API level, such as 34 for Android 14. */
    sdk(): number;
    /** Opens an app; false when it has no launcher entry. Needs `packages.launch`. */
    launch(name: string): boolean;
    /** Opens Android's page for an app: its details, or its all-files access switch. Needs `packages.launch`. */
    openSettings(name: string, page?: "details" | "allFiles"): boolean;
    /** Whether Android lets DroidDeck install apps. Needs `packages.install`. */
    canInstall(): boolean;
    /** Opens Android's setting that lets DroidDeck install apps. Needs `packages.install`. */
    allowInstalls(): boolean;
    /** Asks Android to uninstall an app; the user confirms. Needs `packages.install`. */
    uninstall(name: string): void;
  };

  /**
   * Jobs in the Downloads tab. Needs `downloads` and `network`. A job's Promise settles when its row ends; a paused row
   * keeps it open and starts over when resumed. `downloads.changed` delivers a `DownloadStatus` each time a row changes.
   */
  readonly downloads: {
    /** Downloads an APK, checks it and installs it through Android, which may ask the user. Needs `packages.install` too. */
    installApk(job: DroidDeckAddon.ApkJob): Promise<{ package: string; versionName: string | null; versionCode: number }>;
    /** Downloads a file into the add-on's files. */
    fetch(job: DroidDeckAddon.FetchJob): Promise<{ path: string; size: number }>;
    status(key: string): DroidDeckAddon.DownloadStatus | null;
    list(): DroidDeckAddon.DownloadStatus[];
    /** False when no row has this key. */
    cancel(key: string): boolean;
  };

  /**
   * Files outside the add-on's own, by absolute path, in granted folders: those the user confirmed through `pick`, and
   * installed games' folders `app.library.games` reported while the add-on runs. Needs `folders`.
   */
  readonly folders: {
    granted(): string[];
    /** Shared storage's top folder, such as /storage/emulated/0. */
    storageRoot(): string;
    /**
     * Asks the user for a folder in a launcher dialog. A `suggested` folder on shared storage is offered first, and need
     * not exist yet; the user may choose another. Resolves with the folder, kept granted, or null when they cancel.
     */
    pick(options?: { title?: string; suggested?: string }): Promise<string | null>;
    /** Gives up a granted folder; false when it was not granted. */
    release(path: string): boolean;
    stat(path: string): DroidDeckAddon.FileStat | null;
    /** Whether the folder could be created or written, as far as Android's rules and the folder's rights tell. */
    writable(path: string): boolean;
    /** `name`, a relative path matched without case, in the folder or up to five folders below it; null when absent. */
    locate(folder: string, name: string): Promise<string | null>;
    /** Which of `names` `locate` finds. */
    holds(folder: string, names: string[]): Promise<string[]>;
    /** The first 2000 entries, by name. */
    list(folder: string): Promise<(DroidDeckAddon.FileStat & { name: string })[]>;
    /** The files in a ZIP archive, at most 50,000, with their uncompressed sizes. */
    zipEntries(path: string): Promise<{ name: string; size: number }[]>;
    /** The bytes of a file, or of all files under a folder. */
    size(path: string): Promise<number>;
    /** Deletes a file or folder inside a granted folder, without following links. */
    remove(path: string): Promise<boolean>;
    /**
     * A row of the Downloads tab. It fails while another job writes the same folder, or one inside or around it. A
     * move out of a store install waits for the store to leave the game alone, and fails while Steam runs.
     */
    copy(job: DroidDeckAddon.CopyJob): Promise<DroidDeckAddon.Copied>;
    /** Whether DroidDeck has all-files access, which writing most of shared storage takes. */
    access(): boolean;
    /** Opens Android's all-files access switch for DroidDeck; false when it already has it. */
    askAccess(): boolean;
  };

  /** The game library of every store. Needs `library.read`; installs and uninstalls need `library.manage`. */
  readonly library: {
    games(): Promise<DroidDeckAddon.Game[]>;
    /** Reloads the libraries of the stores the user is signed in to; call `games` again later. */
    refresh(): void;
    /** A Steam game's build sizes and branches. Answers are kept until DroidDeck restarts. */
    steamPlan(appId: number | string, os?: "windows" | "linux" | "macos", branch?: string): Promise<DroidDeckAddon.SteamPlan>;
    /** A row of the Downloads tab. Needs `downloads` and `folders` too; Steam must not be running. */
    export(job: DroidDeckAddon.ExportJob): Promise<{ path: string }>;
    /** Opens the store's install for an owned game; the launcher may ask where. */
    install(store: string, id: string): void;
    /** Uninstalls an installed game as its store does. Resolves when the store is done. */
    uninstall(store: string, id: string): Promise<void>;
  };
};

/** Writes to the add-on's log. */
declare const console: {
  log(...values: unknown[]): void;
  info(...values: unknown[]): void;
  debug(...values: unknown[]): void;
  warn(...values: unknown[]): void;
  error(...values: unknown[]): void;
};

declare function setTimeout<A extends unknown[]>(fn: (...args: A) => void, ms?: number, ...args: A): number;
declare function setInterval<A extends unknown[]>(fn: (...args: A) => void, ms?: number, ...args: A): number;
declare function clearTimeout(handle: number | undefined): void;
declare function clearInterval(handle: number | undefined): void;
