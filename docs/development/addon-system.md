# DroidDeck add-on system (`.dlc`)

This document covers the inventory, the architecture, the migration plan, and the status of the add-on system. It replaces the compiled plugin modules described in [plugin-system-plan.md](plugin-system-plan.md).

An add-on is a `.dlc` archive. It carries a manifest, Lua scripts, JSON screens, translations, assets, and a storage schema. The app discovers, verifies, and runs add-ons at runtime and knows only the generic add-on API. Add-on authors find the API reference, schemas, and tools under [docs/addons](../addons/README.md).

## 1. Inventory (phase 1)

### Plugin system before this work

The branch `feature/plugin-system` introduced compiled plugin modules:

- `:plugin-api` holds `PluginDescriptor`, `DroidDeckPlugin`, `PluginHost`, and `PluginGate`.
- `PluginRegistry` and `PluginHostImpl` in `:app` handle the lifecycle and registrations. The lifecycle is serialized per plugin, with phases, a crash marker, and a snapshot of live registrations.
- Each of the five plugin modules (`:plugins:example`, since replaced by the `example` add-on, `recomps`, `emulators`, `music`, and `syncthing`) holds a descriptor, its lifecycle, and its strings. The feature code stayed in `:app` behind a `*Feature` interface, implemented by a `*Bridge` object.

| Plugin | Feature code in `:app` | Android components | Core files that reference it |
| --- | --- | --- | --- |
| `example` | none | none | 1 (`BundledPlugins`) |
| `recomps` | `ports/` (2,100 lines) and `PortsPage` (1,100) | `PortInstallReceiver` | 9 |
| `emulators` | `emulators/` (1,660), `EmulatorPage`, `EmulatorsUi`, and `RomDetail` (800) | `RomDocumentProvider`, `RomFileProvider`, and `EmulatorInstallReceiver` | 20, including the library, sessions, the explorer, and the Epic client |
| `music` | `playback/` (680), `frontend/Soundtrack*` (800), and soundtrack UI (1,300) | `SoundtrackService` (Media3) | 21, including the library page and the activity |
| `syncthing` | `sync/` (1,330) and its pages (580) | `SyncthingService` and `SyncthingWebActivity`; `libsyncthingnative.so` ships in the APK | 13 |

### Hardcoded plugin knowledge in the core

- `BundledPlugins` lists the five descriptors. `settings.gradle` and `app/build.gradle` name each module.
- Bridges and gates: `RecompsBridge`, `EmulatorsBridge`, `MusicBridge`, `SyncthingBridge`, `emulatorsEnabled`, and `musicEnabled`.
- `SettingsIndex` marks the Syncthing tab entry with `plugin = "syncthing"`. `NavTabs` keeps migration lists that name plugin tabs.
- Special cases in `LibraryPage`, `ManageStores`, `FrontEndActivity`, `SessionService`, `AddedGames`, `EpicClientLibrary`, `Explorer`, and `FileManagerScreen`.

### Existing safeguards worth keeping

- The per-plugin lifecycle lock, the crash marker, the route and download-origin conflict checks, and the work tickets.
- The download gate that pauses a plugin's rows and holds saved jobs while the plugin is off.
- The package and signature checks of the Recomps and emulator catalogs, and the path checks of `SyncthingGuard`.

## 2. Target architecture (phase 2)

```text
Android app (:app)
├── Core: navigation, design system, data, settings, permissions UI
├── Add-on host (com.droiddeck.launcher.addons)
│   ├── AddonManager: discovery, install, update, uninstall, bundled sync, developer mode
│   ├── LuaAddon: one running add-on, bridged into PluginRegistry
│   ├── Host capabilities: navigation, settings, notifications, network, downloads, …
│   ├── AddonScreen: JSON → Compose renderer on the launcher's design system
│   └── Manager and store UI (Settings → Plugins)
└── Add-on engine (:addon-engine, com.droiddeck.addons), no :app dependency
    ├── format: manifest, archive reader, digests, signatures, trust store
    ├── lua: sandboxed LuaJ globals, budgets, value conversion
    ├── ui: screen model, validation, expressions, bindings
    ├── storage: key-value, schema database, sandboxed files, quotas
    └── events: event bus with per-add-on subscriptions
addons/<id>/          sources of the add-ons this repository ships
tools/addons/dlc.py   template, validate, pack, sign, keygen, inspect
```

The lifecycle machinery of `PluginRegistry` stays and becomes the runtime for add-ons. A `.dlc` becomes a `PluginDescriptor` at runtime. Its `DroidDeckPlugin` is a `LuaAddon` that loads the scripts and screens, so the phases, the crash marker, the route checks, the tab layout, and the download gate keep working unchanged. The registry gains runtime add and remove, and text and icons that come from an archive instead of `R`.

### Decisions

1. **Lua engine: LuaJ 3.0.1** (`org.luaj:luaj-jse`, MIT). It is pure Java, so the sandbox contains no native code, and the same engine runs in JVM unit tests on every host.
   - LuaJ's interpreter calls a debug hook every N instructions. The host uses that hook for instruction and wall-clock budgets without exposing `debug` to scripts.
   - Native Lua through JNI (LuaJava) was rejected. It would add a native library to the sandbox's trusted base and does not run in Robolectric tests on Windows.
2. **One thread per add-on.** All Lua of an add-on runs on its own single-thread executor, so no Lua call ever blocks the UI thread.
   - Screens are data: Compose draws them from the add-on's state store without calling Lua.
   - Callbacks such as `onClick`, timers, and network results are queued on the add-on's thread.
3. **Budgets.** Every entry into Lua (a lifecycle hook, a callback, or a timer) gets an instruction budget and a time budget. Running past either raises a Lua error at the next hook. An add-on that fails a lifecycle hook goes to Error. An add-on that fails five callbacks in a row is stopped and goes to Error.
4. **Sandbox.** Scripts get `base`, `table`, `string`, `math`, and `bit32`, and no other library:
   - Removed: `load`, `loadstring`, `dofile`, `loadfile`, `require` from LuaJ, `collectgarbage`, `io`, `os`, `debug`, `luajava`, `package`, and `coroutine`. LuaJ implements coroutines with Java threads, so they are a resource risk.
   - `require` loads only text modules from the add-on's own `scripts/`, compiled from source. Binary chunks are refused.
   - `string.rep` is capped. `getmetatable` refuses strings, because LuaJ shares the string metatable across all add-ons.
   - Only the `app` table reaches the host, and every function in it checks the caller's permissions.
5. **Screens are JSON rendered with the app's own components.** The renderer maps the 19 node types onto the launcher's theme, rows, buttons, and focus handling, so add-on pages look native in dark and light mode and work with the controller.
   - Values can be literals, `@locale:key`, `@asset:path`, or `${expression}`.
   - Expressions are a small, side-effect-free language: paths, literals, arithmetic, comparisons, `&&`, `||`, `!`, `?:`, and a few functions.
6. **Archive format.** A `.dlc` is a ZIP archive. `signature.json` lists the SHA-256 of every other file.
   - A signed package also carries an ECDSA P-256 signature of that list and the signer's public key. Minimum SDK 26 rules out Ed25519 without an extra library.
   - The reader refuses absolute paths, `..`, backslashes, links, duplicate entries, files missing from the list or not in the archive, more than 4,000 entries, more than 256 MiB uncompressed, and a compression ratio above 200.
7. **Trust.**
   - Add-ons bundled in the APK are trusted through the APK's signature and need digests only.
   - An imported add-on must be signed by a key in the trust store (`assets/addons/trusted-keys.json`) or by a key the user trusts in developer mode.
   - Updates must be signed by the installed version's signer.
   - Unsigned packages and unpacked directories are accepted only in developer mode.
8. **Bundled add-ons without a list.** A Gradle task packs every directory under `addons/` into `assets/addons/<id>.dlc`. On start, the manager installs or updates each bundled package whose version is newer than the installed one, unless the user uninstalled it. Removing a directory removes the add-on from the next build, and no Kotlin changes.
9. **Storage per add-on** under `files/addons/data/<id>/`:
   - a key-value store (`kv.json`);
   - an SQLite database whose tables and versioned migrations the add-on declares in `storage/schema.json`, used through a structured API without SQL text;
   - a file sandbox, with quotas.
   - Uninstalling deletes this data or keeps it for a reinstall.
10. **Permissions.** The manifest lists the permissions. The user grants them at install and can revoke them in the manager. Every host function checks them on each call.
    - Dangerous permissions (network hosts, installing packages, native processes, and sharing files with other apps) are shown separately.
    - A privileged capability, such as running native programs, also requires a package signed by a key that the trust store marks as privileged.
11. **Events.**
    - Host events: `app.foreground`, `app.session`, `addon.enabled`, `addon.disabled`, `settings.changed`, and `storage.changed`.
    - Add-on events are namespaced by their sender's ID. An add-on may call another add-on's functions only if that add-on lists them under `exports` and the caller declares it in `dependencies`. Arguments are copied as JSON values.
    - Subscriptions belong to the add-on instance and end with it.
12. **Store.** A store reads repositories that the user adds, in the spirit of the companion catalog, which pins each package by SHA-256. A repository is a JSON index that lists packages, their categories, versions, changelogs, download URLs, digests, and signers. Installing from a store downloads the file, checks its digest, and then runs the same import as a local file. No repository and no offer is built in.

### Lua API, version 1

| Table | Functions |
| --- | --- |
| `app.addon` | `id`, `version`, `apiVersion` |
| `app.now` | the time in milliseconds since 1970 |
| `app.log` | `debug`, `info`, `warn`, `error` (the manager shows each add-on's log) |
| `app.locale` | `get(key, ...)`, `language()` |
| `app.navigation` | `open(route)`, `badge(id, value)`, for the entries the manifest declares under `navigation` |
| `app.ui` | `open(screen, params)`, `back()`, `dialog{ … }`, `toast(text)` |
| `app.state` | `get(path)`, `set(path, value)`, `update(table)`: the values that screens bind to |
| `app.settings` | `get(key)`, `set(key, value)`, `all()`, for settings declared in the manifest and drawn by the host |
| `app.storage` | `get`, `set`, `remove`, `keys` |
| `app.db` | `insert`, `query`, `update`, `delete`, `count` on tables declared in `storage/schema.json` |
| `app.files` | `read`, `write`, `append`, `list`, `exists`, `delete`, `size`, inside the add-on's sandbox |
| `app.events` | `on(name, fn)`, `off(handle)`, `emit(name, payload)` |
| `app.tasks` | `after(ms, fn)`, `every(ms, fn)`, `cancel(handle)` |
| `app.notify` | `show{ id, title, text, progress, ongoing }`, `cancel(id)` (permission `notifications`) |
| `app.net` | `request{ url, method, headers, body, timeout }`, with the result delivered to a callback (permission `network`, limited to the hosts listed in the manifest) |
| `app.permissions` | `has(name)`, `list()` |
| `app.addons` | `installed(id)`, `call(id, fn, args)` |
| `app.json` | `encode`, `decode` |

Later capabilities extend this table under new permissions, and the API version rises only when existing behavior changes.

Navigation entries are declared in the manifest, not registered from Lua. The host can then list an add-on's tabs, routes and search entries before any of its scripts run, which the tab layout, the settings search and the route checks need.

### How an add-on appears in the app

- Each `navigation` entry is a tab. Its ID is the route, its `screen` the page, and `placement` (`bar`, `more` or `hidden`) and `after` decide where it first appears. The user can move it like any tab.
- Screens opened with `app.ui.open` or a `navigate` action get the route `<id>:s<n>`. Back returns to the screen they were opened from.
- Settings declared in the manifest appear as rows under Settings › Plugins, below the add-on's toggle. An add-on that sets `settingsScreen` gets its own section in Settings instead, drawn from that screen.
- Notifications use one channel per add-on, named after it, so the user can silence each add-on separately in Android's settings.

## 3. Migration plan (phase 8)

The order follows the dependencies: the example first as the MVP, then the features whose host capabilities are the smallest.

| Add-on | Moves into the `.dlc` | Generic capabilities it needs | Known limits |
| --- | --- | --- | --- |
| `example` | everything | the core API | none |
| `recomps` | catalogs, matching, the page, update checks | network, downloads into the shared queue, installed-package queries, APK installs through `ApkSessions`, picked folders (list, hash, and copy) | none in the API. The screens are rebuilt from JSON nodes, so their layout follows the node set. |
| `syncthing` | configuration, status polling, pages, pause rules | native processes (privileged), a host foreground service whose notification the add-on describes, Wi-Fi state, local HTTP over a Unix socket, an in-app web view | The binary moves from the APK's `lib/` into the `.dlc` and runs through the host's executable loader. That makes it a privileged add-on signed by a trusted key. |
| `music` | collections, the search index, track lists, pages | a host media player service (Media3) fed with queues, audio metadata, read access to the Steam library's soundtracks, picked folders | Playback controls and the notification come from the generic player, not from the add-on. |
| `emulators` | catalogs, ROM scans, platforms, cover art, pages, Switch titles | library entries contributed by add-ons, sharing picked folders with other apps through a host documents provider and file provider, session mounts of picked folders, launching Android activities with a content URI, desktop packages in the container | The largest migration. It changes the library, sessions, and the explorer at the same time. |

Rules for each migration:

1. Build the generic capability with tests that do not mention the add-on.
2. Rebuild the feature as a `.dlc` under `addons/<id>/` and test it against the capability.
3. Delete the Kotlin module, its bridge, its gates, and its special cases, but only once the `.dlc` covers the feature.
4. Search the core for the add-on's ID, its class names, and its strings. Nothing may remain.

## 4. Status

| Phase | State |
| --- | --- |
| 1–2. Inventory, architecture, migration plan | Done (this document) |
| 3. Engine and runtime | Done: `:addon-engine` (format, Lua, screens, storage, events, installation) and the host in `com.droiddeck.launcher.addons` |
| 4. Lua | Done: the API above, budgets, lifecycle hooks |
| 5. Screens | Done: all 19 node types on the launcher's components |
| 6. Manager | Done: install from a file or a developer folder, update with rollback, permissions, log, uninstall with or without data |
| 7. Security and storage | Done: digests, signatures, trust store, sandbox, per-add-on storage |
| 8. Migrations | `example` done (MVP); `recomps`, `syncthing`, `music` and `emulators` open |
| 9. Tools and documentation | Open |
| 10. Tests and cleanup | Open |

## 5. Clean up

Remove Plugin system completly
