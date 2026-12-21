# DroidDeck add-on system (`.dlc`)

This document covers the inventory, the architecture, the migration plan, and the status of the add-on system. It replaces the compiled plugin modules described in [plugin-system-plan.md](plugin-system-plan.md).

An add-on is a `.dlc` archive. It carries a manifest, JavaScript compiled from the add-on's Kotlin sources, JSON screens, translations, assets, and a storage schema. The app discovers, verifies, and runs add-ons at runtime and knows only the generic add-on API. Add-on authors find the API reference, the API library, the schemas, and the tools under [docs/addons](../addons/README.md).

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
│   ├── ScriptAddon: one running add-on, bridged into PluginRegistry
│   ├── Host capabilities: navigation, settings, notifications, network, downloads, …
│   ├── AddonScreen: JSON → Compose renderer on the launcher's design system
│   ├── AddonStore: the user's repositories, cached indexes, downloads into the import path
│   └── Manager and store UI (Settings → Plugins)
└── Add-on engine (:addon-engine, com.droiddeck.addons), no :app dependency
    ├── format: manifest, archive reader, digests, signatures, trust store
    ├── script: sandboxed Rhino scopes, module loader, budgets, Promise jobs, value conversion
    ├── ui: screen model, validation, expressions, bindings
    ├── storage: key-value, schema database, sandboxed files, quotas
    ├── events: event bus with per-add-on subscriptions
    └── store: repository index, offer selection, verified download
addons/<id>/                       Kotlin sources of the add-ons this repository ships
tools/addons/dlc.py                template, build, test, validate, pack, sign, keygen, inspect, index, schemas
tools/addons/kotlin/               the Gradle plugin every add-on applies: the Kotlin/JS compiler and its settings
tools/addons/kotlin/api/           the add-on API library: external declarations of app and its objects, and testing
```

The lifecycle machinery of `PluginRegistry` stays and becomes the runtime for add-ons. A `.dlc` becomes a `PluginDescriptor` at runtime. Its `DroidDeckPlugin` is a `ScriptAddon` that loads the compiled scripts and the screens, so the phases, the crash marker, the route checks, the tab layout, and the download gate keep working unchanged. The registry gains runtime add and remove, and text and icons that come from an archive instead of `R`.

### Sources and package

```text
addons/<id>/            a source folder, in this repository or a developer folder
├── manifest.json       "entryPoint": "scripts/main.js"
├── settings.gradle.kts includes the build tools/addons/kotlin; not packed
├── build.gradle.kts    applies the plugin com.droiddeck.addon; not packed
├── src/                Main.kt and further Kotlin files; not packed
├── tests/              Kotlin tests that dlc.py test runs; not packed
├── scripts/            build output: main.js and main.js.map; packed, ignored by git
├── ui/  locales/  assets/  storage/
```

The two Gradle files make the folder a project that an IDE opens as it is; `dlc.py new` writes them, and they hold only the plugin and the path to it. `dlc.py build` runs the folder's Gradle build with the repository's wrapper. It compiles `src/` into `scripts/main.js`, removes files an earlier build left there, and keeps Gradle's own output under `.droiddeck/`. `dlc.py pack` builds first and packs everything except `src/`, `tests/`, the two Gradle files, and hidden entries such as `.droiddeck/` and `.gradle/`. A developer folder is loaded with its compiled `scripts/` and leaves out the same entries. `dlc.py build --watch` runs Gradle continuously, so it recompiles on every save and regenerates the declarations when the manifest, the schema, the screens, or the locales change.

### Decisions

1. **Language: Kotlin, compiled to JavaScript when the package is built.** Add-ons are written in Kotlin under `src/`. `dlc.py build` compiles them with the Kotlin/JS compiler against the API library into one ES5 CommonJS module, `scripts/main.js`. The archive carries only that JavaScript and its source map, so the device never runs a compiler.
   - The compiler is the Kotlin version the app builds with (2.1.0, set in the root `build.gradle`), so local builds and CI emit the same JavaScript. A Kotlin upgrade changes the JavaScript of every add-on, so it lands only with a passing `ScriptSandboxTest`. If a later Kotlin release drops the ES5 target, an engine with native ES2015 support has to come first.
   - The Gradle task that packs bundled add-ons runs `dlc.py pack`, so bundled packages are byte for byte what the tool writes.
   - The production build keeps only the parts of the standard library an add-on uses. It adds no browser or Node.js declarations, and the API library declares only built-ins the engine provides, so a call to a built-in the engine lacks fails at build time, not on the device. Rhino 1.7.15 has ES2015 apart from `Proxy`, `Reflect`, and the `u` regular expression flag; the `y` flag works. `ScriptSandboxTest` checks that list and runs compiled standard-library code (collections, text, `Long`, and coroutines) on the engine.
   - Rhino's regular expressions also lack lookbehind and named groups. Kotlin's `Regex` adds the `u` flag to every JavaScript pattern it builds, so the engine's `RegExp` leaves the flag out wherever a pattern means the same without it. That keeps `Regex` usable. For a pattern that needs the flag, it throws a `SyntaxError` naming what is missing: Unicode property or code point escapes, or characters outside the Basic Multilingual Plane in a class or before a quantifier. The Node test runner applies the same rules. `dlc.py build` reports lookbehind, named groups and both escapes in the compiled module, with their Kotlin file and line.
   - `dlc.py build` also generates Kotlin declarations from the manifest's settings and events, `storage/schema.json`, the default locale, and the screens, so setting keys, table rows, locale keys, screen paths, and event names are typed.
   - The API library wraps the host's plain JavaScript `app`. Its functions convert Kotlin arguments into the JSON values the host takes: lists, sets and arrays become arrays, maps become objects, `Long` becomes a number, and an enum becomes its name. They type results as external interfaces. An instance of any other Kotlin class, a data class included, makes the call throw, because its compiled fields are not a stable shape. Values for screens are maps, `jso { }` objects, or external interfaces.
   - An add-on depends only on the Kotlin standard library and the API library. Other Kotlin libraries, `kotlinx.coroutines` and `kotlinx.serialization` among them, are not bundled in version 1, because their JavaScript has not been checked against the engine.
   - The manager's log maps stack positions back to Kotlin files and lines through the source map.
   - Interpreted Kotlin is slow where the standard library loops in script.
     - The build's copy step gives `getStringHashCode` and `CharSequence.trim()` a native path. It adds one line to each function's first line: a call to the engine's read-only `__droiddeck` object. A function qualifies only when its compiled body matches what the step expects, so a Kotlin upgrade that changes one leaves it as compiled, only slower. `ScriptSandboxTest` checks that the fixture got both and that the natives return what Kotlin's own code returns.
     - The engine's `Array.prototype.sort` is a stable merge sort in Java, as ES2019 requires. Rhino's own is not stable, so Kotlin's `sortedWith` fell back to a merge sort in script.
     - The API library's `toJs` passes plain objects of JSON values through without copying them.
     - Measured on an AYN Thor (Snapdragon 8 Gen 2) with the 503-port Recomps catalog: before these changes, a slice of the first catalog build ran past the 2-second callback budget. With them, and with the add-on's own slices and memo, every callback stays under 0.45 s, and the list draws in 0.1 s, or 0.4 s after a state change.
2. **JavaScript engine: Mozilla Rhino 1.7.15** (`org.mozilla:rhino-runtime`, MPL 2.0, the engine without its shell and debugger), always in interpreted mode. It is pure Java, so the sandbox contains no native code, and the same engine runs in JVM unit tests on every host.
   - Android cannot load the JVM bytecode that Rhino's optimizer generates, so the engine never compiles to classes. The interpreter calls an instruction observer every N instructions, and the host uses that observer for the budgets.
   - Rhino implements ES5 fully and later editions only in part. The compiler emits ES5 for classes, lambdas, and `suspend` functions, so authors can use the whole language. The API library's `await()` suspends on a host Promise, and its `promise { }` turns a `suspend` block into a Promise. Both are built on the standard library's coroutine support and run on Rhino's own `Promise`.
   - QuickJS through JNI was rejected. It runs modern JavaScript natively and faster, but it adds a native library to the sandbox's trusted base and needs a native build for every device ABI and every test host.
   - Android's JavaScriptSandbox (`androidx.javascriptengine`) was rejected. It depends on the installed WebView, reaches the host only through asynchronous messages from another process, and does not run in JVM tests.
3. **One thread per add-on.** All JavaScript of an add-on runs on its own single-thread executor, which also holds its Rhino context, so no script ever blocks the UI thread.
   - Screens are data: Compose draws them from the add-on's state store without calling scripts.
   - Callbacks such as `onClick`, timers, network results, and dialog answers are queued on the add-on's thread.
4. **Budgets.** Every entry into JavaScript (a lifecycle hook, a callback, a timer, or a host result such as a network response) gets an instruction budget and a time budget. The Promise jobs that an entry queues run inside the same budget.
   - Running past either budget throws a Java `Error` at the next observer call, which a script's `try`/`catch` and `finally` cannot catch. The interpreter's stack depth is capped as well. Regular expressions report to the observer too, so a pattern that backtracks forever is stopped.
   - A built-in that loops inside Java, such as `join` on an array of millions of elements, runs to its end before the next observer call. The time budget is overrun by that call's length, not without bound.
   - A hook may return a Promise, such as one from `promise { }`, and it finishes when its Promise settles. Waiting uses no instructions, but a lifecycle phase whose Promise does not settle within the phase's time limit fails.
   - An add-on that fails a lifecycle hook goes to Error. An add-on that fails five callbacks in a row is stopped and goes to Error. A rejected Promise that nothing handles counts as a failed callback.
5. **Sandbox.** Each add-on gets its own global scope, built from Rhino's safe standard objects, with its own built-in prototypes, so a patched `Array.prototype` affects only that add-on.
   - No Java access: `Packages`, `java`, `JavaAdapter`, and `JavaImporter` do not exist, and a class shutter refuses every Java class. Host objects are plain script objects, never wrapped Java objects.
   - Disabled: `eval` and the `Function` constructor, including through a function's `constructor` property. Every line of code that runs comes from the signed archive.
   - `require` loads only `.js` modules from the add-on's own `scripts/`, compiled from source. Bare module names and paths outside `scripts/` are refused.
   - Added: `console`, which writes to the add-on's log, `setTimeout`, `setInterval`, `clearTimeout`, and `clearInterval`, which run on `app.tasks`, and `crypto.getRandomValues` on `SecureRandom`. There is no `fetch`, no `XMLHttpRequest`, and no file or process API.
   - `String.prototype.repeat`, `padStart`, and `padEnd` are capped in the length they build. Running out of memory counts as a failure of the add-on.
   - The JVM cannot limit the memory of one thread. The observer stops a script once the app's heap is 90 % full, so a script that allocates step by step fails before the app does. One built-in call that allocates a huge result at once can still exhaust the heap; packages from unknown signers install only in developer mode.
   - Caught errors carry no Java objects: the class shutter also hides Rhino's `rhinoException` and `javaException` properties.
   - Only the `app` object reaches the host, and every function in it checks the caller's permissions. Values that cross the boundary are copied as JSON values.
6. **Screens are JSON rendered with the app's own components.** The renderer maps the 19 node types onto the launcher's theme, rows, buttons, and focus handling, so add-on pages look native in dark and light mode and work with the controller.
   - Values can be literals, `@locale:key`, `@asset:path`, or `${expression}`.
   - Expressions are a small, side-effect-free language, not JavaScript: paths, literals, arithmetic, comparisons, `&&`, `||`, `!`, `?:`, and a few functions.
   - An action such as `"onClick": "press"` names an export of the entry module.
7. **Archive format.** A `.dlc` is a ZIP archive. `signature.json` lists the SHA-256 of every other file.
   - A signed package also carries an ECDSA P-256 signature of that list and the signer's public key. Minimum SDK 26 rules out Ed25519 without an extra library.
   - The reader refuses absolute paths, `..`, backslashes, links, duplicate entries, files missing from the list or not in the archive, more than 4,000 entries, more than 256 MiB uncompressed, and a compression ratio above 200.
8. **Trust.**
   - Add-ons bundled in the APK are trusted through the APK's signature and need digests only.
   - An imported add-on must be signed by a key in the trust store (`assets/addons/trusted-keys.json`) or by a key the user trusts in developer mode.
   - Updates must be signed by the installed version's signer.
   - Unsigned packages and unpacked directories are accepted only in developer mode.
9. **Bundled add-ons without a list.** A Gradle task builds and packs every directory under `addons/` into `assets/addons/<id>.dlc`. On start, the manager installs or updates each bundled package whose version is newer than the installed one, unless the user uninstalled it. Removing a directory removes the add-on from the next build, and the app's code does not change.
10. **Storage per add-on** under `files/addons/data/<id>/`:
    - a key-value store (`kv.json`);
    - an SQLite database whose tables and versioned migrations the add-on declares in `storage/schema.json`, used through a structured API without SQL text;
    - a file sandbox, with quotas.
    - Uninstalling deletes this data or keeps it for a reinstall.
11. **Permissions.** The manifest lists the permissions. The user grants them at install and can revoke them in the manager. Every host function checks them on each call.
    - Dangerous permissions (network hosts, installing packages, native processes, and sharing files with other apps) are shown separately.
    - A privileged capability, such as running native programs, also requires a package signed by a key that the trust store marks as privileged.
12. **Events.**
    - Host events: `app.foreground`, `app.session`, `addon.enabled`, `addon.disabled`, `settings.changed`, and `storage.changed`.
    - Add-on events are namespaced by their sender's ID. An add-on may call another add-on's functions only if that add-on lists them under `exports` and the caller declares it in `dependencies`. Arguments are copied as JSON values.
    - A call runs on the other add-on's thread and returns a Promise, so two add-ons that call each other cannot deadlock.
    - Subscriptions belong to the add-on instance and end with it.
13. **Store.** A store reads repositories that the user adds, in the spirit of the companion catalog, which pins each package by SHA-256. A repository is a JSON index that lists packages, their categories, versions, changelogs, download URLs, digests, and signers. Installing from a store downloads the file, checks its size and digest, and then runs the same import as a local file. No repository and no offer is built in. The engine side is `com.droiddeck.addons.store` (index parser, offer selection, verified download), the app side is `AddonStore`, and `dlc.py index` writes the index. The format is in the [author's guide](../addons/README.md#publishing-in-a-repository).

### Kotlin API, version 1

The host calls the module's exports, the top-level functions marked `@JsExport`: the lifecycle hooks `onInstall`, `onUpdate(previous)`, `onLoad`, `onEnable`, `onDisable`, `onUnload`, and `onUninstall`, every action a screen names, and the functions listed under `exports`. Files with exports have no `package` line, so each export keeps its plain name. The host itself is the global `app`. Add-ons reach it through the API library's `com.droiddeck.addon.app`, which reads the global on every call.

Functions that return a Promise reject it instead of throwing, for a bad call as well as for a failed one, so a `try` around `await()` or the Promise's `catch` handles both. Where the host takes an object of options, the API library takes named arguments and builds the object, and `app.state.update` takes pairs.

```kotlin
import com.droiddeck.addon.ActionEvent
import com.droiddeck.addon.app

external interface NoteEvent : ActionEvent {
    val id: Int
}

@JsExport
fun onLoad() {
    app.state.update("count" to (app.storage.get<Int>("count") ?: 0), "notes" to Notes.all(), "draft" to "")
}

@JsExport
fun press() {
    val count = (app.storage.get<Int>("count") ?: 0) + 1
    app.storage.set("count", count)
    app.state.set("count", count)
}

@JsExport
fun openNote(e: NoteEvent) {
    app.state.set("note", Notes.get(e.id))
}
```

| Object | Functions |
| --- | --- |
| `app.addon` | `id`, `version`, `apiVersion` |
| `app.log` | `debug`, `info`, `warn`, `error` (the manager shows each add-on's log; `console` writes here too) |
| `app.locale` | `get(key, vararg args)`, `language()` |
| `app.navigation` | `open(route)`, `badge(id, value)`, for the entries the manifest declares under `navigation` |
| `app.ui` | `open(screen, params)`, `back()`, `dialog(title, text, confirm, dismiss)` returning a Promise of the chosen button, `toast(text)` |
| `app.state` | `get(path)`, `set(path, value)`, `update(vararg pairs)`: the values that screens bind to |
| `app.settings` | `get(key)`, `set(key, value)`, `all()`, for settings declared in the manifest and drawn by the host |
| `app.storage` | `get`, `set`, `remove`, `keys` |
| `app.db` | `insert`, `query`, `update`, `delete`, `count` on tables declared in `storage/schema.json` |
| `app.files` | `read`, `write`, `append`, `list`, `exists`, `delete`, `size`, inside the add-on's sandbox |
| `app.events` | `on(name, fn)`, `off(handle)`, `emit(name, payload)` |
| `app.tasks` | `after(ms, fn)`, `every(ms, fn)`, `cancel(handle)` |
| `app.notify` | `show(id, title, text, progress, ongoing)`, `cancel(id)` (permission `notifications`) |
| `app.net` | `request(url, method, headers, body, timeout)` returning a Promise of the response (permission `network`, limited to the hosts listed in the manifest) |
| `app.permissions` | `has(name)`, `list()` |
| `app.addons` | `installed(id)`, `call(id, fn, vararg args)` returning a Promise of the result; the caller gives up after 30 seconds |

The engine's `JSON` and `Date.now()`, which the standard library declares as `kotlin.js.JSON` and `kotlin.js.Date`, cover encoding and the clock, so the API has no functions for them.

Later capabilities extend this object under new permissions, and the API version rises only when existing behavior changes. The API library carries the API version it describes.

Navigation entries are declared in the manifest, not registered from scripts. The host can then list an add-on's tabs, routes and search entries before any of its scripts run, which the tab layout, the settings search and the route checks need.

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
| `syncthing` | configuration, status polling, pages, pause rules | native processes (privileged), a host foreground service whose notification the add-on describes, Wi-Fi state, local HTTP over a Unix socket, an in-app web view | The binary moved from the APK's `lib/` into the `.dlc` (`bin/arm64-v8a/syncthing`) and runs through the host's executable loader, so the add-on is privileged: bundled through the APK's signature, otherwise only when signed by a privileged key. |
| `music` | collections, the search index, track lists, pages | a host media player service (Media3) fed with queues, audio metadata, read access to the Steam library's soundtracks, picked folders | Playback controls and the notification come from the generic player, not from the add-on. |
| `emulators-plus` | this fork's changes to the emulators: Android emulators (catalog, install, updates, versions, launch templates), more ROM folders, platform detection, Switch titles and their updates and DLC, the ROM library and ROM pages, cover art, Eden, Flycast and Azahar in the container, and the per-platform choices | library and Desktop entries, the core's emulators (listed, started, installed and removed as the core does) and ROM folder, programs in sessions, folders mounted in sessions, desktop packages in the container, starting Android activities with content URIs, folders shared through host providers, reading bytes of picked files, package files as text | The core keeps the emulators as upstream DroidDeck ships them: the container emulators on the Desktop page, one ROM folder at `/root/ROMs`, and their ROM pages. The add-on adds to them and replaces none of them: where it knows an Android app for one, its single Desktop card takes the place of the core's and offers both builds. |

Rules for each migration:

1. Build the generic capability with tests that do not mention the add-on.
2. Rebuild the feature as a `.dlc` under `addons/<id>/` and test it against the capability.
3. Delete the compiled plugin module, its bridge, its gates, and its special cases, but only once the `.dlc` covers the feature.
4. Search the core for the add-on's ID, its class names, and its strings. Nothing may remain.

### Capabilities for the migrations

Each capability is a `Capability` in `com.droiddeck.launcher.addons`, declared in the API library, and tested from a script in `AddonCapabilitiesTest`. Long work runs as rows of the shared Downloads queue, whose Promise settles when the row ends.

| Capability | Permission | Functions | State |
| --- | --- | --- | --- |
| `app.packages` | `packages.query`, `packages.launch`, `packages.install` | `info`, `digest`, `abis`, `sdk`, `launch`, `openSettings`, `canInstall`, `allowInstalls`, `uninstall` | Done |
| `app.downloads` | `downloads` and `network` | `installApk` (package, signer, and ABI checks before Android's prompt), `fetch`, `status`, `list`, `cancel`; event `downloads.changed` | Done |
| `app.library` | `library.read`, `library.manage` | `games()`: owned and installed games of every store, with Steam app IDs and, for installs, their folders, granted while the add-on runs. `steamPlan(appId, os, branch)`: sizes and branches. `export(job)`: a Steam or GOG game's files into a granted folder, as a queue row (needs `downloads` and `folders` too). `install(store, id)` and `uninstall(store, id)` need `library.manage` | Done |
| `app.folders` | `folders` | Absolute paths, each checked against the add-on's granted folders (`FolderGrants`): game folders `app.library` reported, and folders the user confirmed in a launcher dialog (`AddonPrompts`) that offers a suggested folder first and the in-app picker for another. Confirmed folders are kept in `folders.json` beside the add-on's files, out of the script's reach. `stat`, `writable`, `locate`, `holds`, `list`, `size`, `zipEntries`, `remove`, `copy(job)` (folder or ZIP, resumable, moves, through `FolderCopy`; a job holds its folders, and a move out of a store install is guarded as an uninstall is), `access()` and `askAccess()` for all-files access | Done |
| `app.player` | `media.playback` | Queues for a host Media3 service with its session and notification; `audio.metadata(handle)` | Open |
| `app.process` | `process.native` | Programs from the package's `bin/<abi>/` that the manifest lists under `programs`, extracted into the add-on's data and started through `HostProcess.dataExecutable` (Android 10 and newer refuse to execute app data files for targetSdk 29 and newer, but the system linker still loads them). `start` with a log and output lines as events, `run`, `wait`, `stop`, `kill`, `has`, `remove`, `freePort`, and `request` over a Unix socket in the add-on's files or home. Programs end with the add-on and with a crash of the app | Done |
| `app.service` | `background.service` | `AddonService`, a host foreground service whose notification the add-on describes, with up to three actions as `service.action` and a tap that opens one of its tabs | Done |
| `app.launcher` | none | `foreground`, `session`, `runtime`, and Wi-Fi state with the event `launcher.network` | Done |
| `app.web` | `web.view` | `AddonWebActivity`: an https page of a listed host, or the page a program serves on a Unix socket, reached through `LocalProxy`, a loopback port that answers only requests with the secret cookie the web view holds, with the add-on's headers added | Done |
| `app.ui.share`, `app.folders.pick(launcher)` | none, `process.native` | The share sheet for text or a copy of an add-on file, only while one of its screens is open; folders in the launcher's own storage (`LauncherFolders`), never in the add-ons' folder | Done |
| `app.entries` | `library.entries` | `set(shelf, entries)`: entries of the `library` shelf (in All, Favorites, search and the add-on's own Library tab, grouped by their `group` when the Library groups by platform; opening one shows an add-on screen in the detail pane) and of the `desktop` shelf (Desktop dock cards with a badge or progress; an `available` card sorts after the separator; a card can stand for one of the core's emulators, whose card it then replaces) | Done |
| `app.emulators` | none; `folders` for `romsFolder`; `desktop.packages` for `install` and `remove` | `list()`: the core's container emulators (ID, name, system, program, installed, extensions); `start(id, path)` with the core's arguments; `romsFolder()`: the core's ROM folder, granted while the add-on runs; `install(id)` and `remove(id)` from the core's package list, as the core's Desktop card does, with event `emulators.progress` | Done |
| `app.session` | `session.run`, `session.mounts` | `run(program, args, name, atPanel)` in a game session, only while a screen is shown; `mount(path, guest)`, `unmount(guest)`, `mounts()`: granted folders under `/mnt/` in every session, also used to map paths for added games and the Epic client | Done |
| `app.desktop` | `desktop.packages` | `installed()`, `install(package)` (an AppImage from an https URL on a listed host, with its SHA-256), `remove(id)`, `busy()`; event `desktop.progress`. Refused while a session runs; IDs the core's catalog uses are refused | Done |
| `app.packages.start`, `libraries`, `openStore` | `packages.launch` | An activity intent from a template (component, action, categories, data, typed extras, flags), only while a screen is shown; content URIs of the host's providers are checked against the add-on's shared folders and granted to the target. The native libraries an APK ships. The app's store page. The image source `package:<name>` draws an app's icon | Done |
| `app.folders.share`, `uri`, `bytes`, `extract` | `files.share`, `folders` | Granted folders shared through `AddonDocumentsProvider` (as roots of Android's file picker) and `AddonFileProvider`, and shown as places in the explorer; content URIs for their files; up to 1 MiB of a file as a binary string; a byte range copied into the add-on's files | Done |
| `app.files.asset` | none | A package file as text, checked against the package's digests | Done |
| `app.folders.walk` | `folders` | A granted folder's tree up to 8 levels and 10,000 entries, leaving out hidden entries, links and named folders; a folder holding a marker file is listed and not entered | Done |
| `app.packages.info` `label`, `installer` | `packages.query` | The app's name, and who installed it (`launcher` for DroidDeck) | Done |
| Screen images `package:`, SVG | `packages.query` for `package:` | `Image` and `Tile` show an installed app's icon and SVG files, as Library entries do | Done |

## 4. Status

| Phase | State |
| --- | --- |
| 1–2. Inventory, architecture, migration plan | Done (this document) |
| 3. Engine and runtime | Done: `:addon-engine` (format, screens, storage, events, installation) and the host in `com.droiddeck.launcher.addons` |
| 4. Kotlin | Done: the Rhino sandbox, the API above, budgets in CPU time, lifecycle hooks, the module loader, Promise jobs, and source maps in the log. The Kotlin/JS build in `tools/addons/kotlin` (a Gradle plugin, the API library, and the Node test runner), generated Kotlin declarations, `dlc.py build`, `build --watch`, and `test`, and the engine's `RegExp` for Kotlin's `u` patterns |
| 5. Screens | Done: all 28 node types on the launcher's components, including library tiles, settings groups and checklists |
| 6. Manager | Done: install from a file, a developer folder or a repository the user added, update with rollback, update detection, permissions, log, uninstall with or without data |
| 7. Security and storage | Done: digests, signatures, trust store, sandbox, per-add-on storage |
| 8. Migrations | `example` (MVP), `recomps`, `syncthing` and `emulators-plus` run as add-ons written in Kotlin. The compiled Recomps and Syncthing plugins, their bridges, receivers, services, activities, pages and strings are gone, and `PluginData` moves their saved data into the add-ons once: Syncthing's configuration and keys into the add-on's files, its database into the programs' home, and its choices into its storage and settings. The emulators stay in the core as upstream ships them; `emulators-plus` holds this fork's changes to them, and `PluginData` moves what the core kept for those changes (the added ROM folders, the emulator choices, update state, covers, and the AppImages it installed) into it. Capabilities: `packages`, `downloads`, `folders`, `library`, `launcher`, `process`, `service`, `web`, `entries`, `emulators`, `session`, `desktop` and the additions to `packages`, `folders` and `files` done; `player` open, as is `music` |
| 9. Tools and documentation | Done: `dlc.py` (new, build, test, validate, pack, sign, keygen, inspect, index, schemas), the Gradle task, the [author's guide](../addons/README.md), and JSON schemas generated from the validator's rules, the Kotlin template, and the guide's chapters on the language and the build |
| 10. Tests and cleanup | Started: Kotlin is the only source language, and no other compiler, script runtime, or entry-point format is left in the engine, `dlc.py`, the Gradle task, CI, the template, the guide, or the add-ons. Open: removing the plugin system once the other migrations are done |

## 5. Clean up

- Remove the plugin system completely.
- Once `example` and `recomps` are built from Kotlin, remove every other source language, compiler setup, script runtime, and entry-point format from `:addon-engine`, `Manifest`, `dlc.py`, the Gradle task, the CI workflows, the template, the author's guide, and the add-ons.
