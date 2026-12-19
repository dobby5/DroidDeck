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
  }

  interface Response {
    /** True for a status from 200 to 299. */
    ok: boolean;
    status: number;
    /** Header names in lower case. */
    headers: { [name: string]: string };
    body: string;
    /** The URL that answered, after redirects. */
    url: string;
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
     * `settings.changed`, `storage.changed`) or another add-on's `<id>:<event>`.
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
