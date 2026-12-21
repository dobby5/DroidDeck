# Writing DroidDeck add-ons

An add-on adds pages, settings, and background work to DroidDeck without changing the app. It is a `.dlc` package: a manifest, JavaScript compiled from Kotlin, JSON screens, translations, assets, and an optional database schema. DroidDeck checks the package's files and signature before anything runs, runs its scripts in a sandbox, and keeps its data apart from other add-ons.

This guide covers what an add-on author needs. The design and its decisions are in [addon-system.md](../development/addon-system.md).

- The API library: [`tools/addons/kotlin/api/`](../../tools/addons/kotlin/api/)
- JSON schemas for editors: [`schemas/`](schemas/)
- The tool: [`tools/addons/dlc.py`](../../tools/addons/dlc.py)
- A complete add-on: [`addons/example`](../../addons/example)

## Quick start

You need Python 3.10 or newer and JDK 17 or newer. `dlc.py` builds through the repository's Gradle wrapper, which fetches the Kotlin compiler the app builds with on first use.

```sh
python tools/addons/dlc.py new my-counter --id com.example.counter   # from the template, built once
python tools/addons/dlc.py build my-counter --watch                  # recompile on every save
python tools/addons/dlc.py pack my-counter -o counter.dlc            # build, check, and pack
```

To try it on a device:

1. In DroidDeck, open Settings › Plugins and turn on **Developer mode** under *Add-on development*.
2. Either copy `counter.dlc` to the device and choose **Install from file**, or copy the whole folder and enter its path under **Load a folder**.
3. A loaded folder runs in place. After `dlc.py build`, press **Reload** on the add-on's details page. The same page shows the add-on's log.

Developer mode accepts unsigned packages and folders. Without it, DroidDeck installs only packages signed by a key it trusts (see [Signing](#signing-and-trust)).

## Folder layout

```text
my-counter/
├── manifest.json        what the add-on is, needs, and shows
├── settings.gradle.kts  includes the build tools/addons/kotlin (not packed)
├── build.gradle.kts     applies the plugin com.droiddeck.addon (not packed)
├── src/Main.kt          the exported functions, and further Kotlin files (not packed)
├── tests/*Test.kt       tests that dlc.py test runs (not packed)
├── tools/               scripts that build the add-on's assets (optional, not packed)
├── scripts/             build output: main.js and its source map (packed, not committed)
├── ui/main.json         screens
├── locales/en.json      translations, one file per language
├── storage/schema.json  database tables (optional)
├── assets/              icons and images
├── bin/<abi>/<name>     native programs the manifest lists under programs (optional)
└── .droiddeck/          generated declarations, schemas, and Gradle's output (not packed, not committed)
```

`dlc.py new` writes the two Gradle files, and they need no changes. `dlc.py pack` leaves out `src/`, `tests/`, `tools/`, the Gradle files, and every hidden entry. DroidDeck leaves out the same entries when it loads a folder.

## The manifest

```json
{
  "$schema": ".droiddeck/schemas/manifest.schema.json",
  "id": "com.example.counter",
  "name": "@locale:title",
  "description": "@locale:description",
  "version": "1.0.0",
  "author": "Example",
  "apiVersion": 1,
  "minAppVersion": "0.8.0",
  "entryPoint": "scripts/main.js",
  "icon": "assets/icon.svg",
  "permissions": ["notifications"],
  "settings": [{ "key": "name", "type": "text", "title": "@locale:name", "default": "DroidDeck" }],
  "navigation": [{ "id": "counter", "title": "@locale:title", "icon": "Add", "screen": "ui/main.json", "placement": "more" }],
  "storage": "storage/schema.json",
  "defaultLocale": "en"
}
```

| Field | Meaning |
| --- | --- |
| `id` | 2–64 lowercase letters and digits, separated by `.`, `_`, or `-`. It never changes. |
| `name`, `description` | Text or `@locale:key`. At most 80 and 500 characters. |
| `version` | Up to four numbers and an optional suffix, such as `1.2.0` or `1.3.0-beta.1`. An update must have a higher version. |
| `apiVersion` | The API version the code uses: `1`. |
| `minAppVersion` | The oldest DroidDeck version the add-on runs on. |
| `entryPoint` | The compiled module under `scripts/`, normally `scripts/main.js`. |
| `icon` | An image in the package, shown in the manager. |
| `permissions` | See [Permissions](#permissions). |
| `network.hosts` | The hosts `app.net.request` may reach, such as `api.example.com` or `*.example.com`. Required with the `network` permission. |
| `dependencies` | Other add-ons, as `"id@range"` (`com.example.base@^1.2.0`) or `{ "id", "version", "optional" }`. |
| `exports` | Exported functions that other add-ons may call. |
| `events` | Events the add-on may emit; others receive them as `<id>:<event>`. |
| `settings` | Settings that DroidDeck draws under Settings › Plugins. |
| `navigation` | Tabs. `placement` is `bar`, `more` (default), or `hidden`; `after` names the route the tab follows. `icon` is a Material icon name. |
| `settingsScreen` | A screen that replaces the settings rows with a section of its own. |
| `programs` | Names of the native programs the package ships as `bin/<abi>/<name>`, which `app.process` may run. Needs `process.native`. |
| `gameActions` | A function under `exports` that a game's page calls with `{ store, id, title, steamAppId }` (each may be null). It returns, or resolves with, up to three `{ label, screen, params }`, and each becomes a button that opens that screen. It needs `library.read` and must answer within 3 seconds. |
| `storage` | The database schema. |
| `enabledByDefault` | Whether a bundled add-on starts on. |
| `defaultLocale` | The language used when no translation matches, `en` by default. |

Settings have a `key`, a `type`, a `title`, and optionally a `summary` and a `default`:

- `text`: a string.
- `toggle`: true or false.
- `number`: with optional `min` and `max`.
- `choice`: `options` of `{ "value", "label" }`.

## Kotlin code

DroidDeck calls the top-level functions marked `@JsExport`:

- The lifecycle hooks `onInstall`, `onUpdate(previous)`, `onLoad`, `onEnable`, `onDisable`, `onUnload`, and `onUninstall`. All are optional.
- The actions that screens name.
- The functions listed under `exports`.

Files with exports have no `package` line, so each export keeps its plain name. Other files may use packages. `app` and the API's types come from `com.droiddeck.addon`.

```kotlin
import com.droiddeck.addon.app
import com.droiddeck.addon.await
import com.droiddeck.addon.promise

@JsExport
fun onLoad() {
    app.state.update("count" to (app.storage.get<Int>("count") ?: 0), "notes" to Notes.all())
}

@JsExport
fun press() {
    val count = (app.storage.get<Int>("count") ?: 0) + 1
    app.storage.set("count", count)
    app.state.set("count", count)
}

@JsExport
fun refresh() = promise {
    val r = app.net.request(url = "https://api.example.com/items").await()
    if (r.ok) app.state.set("items", JSON.parse<Any>(r.body))
}
```

`promise { }` runs a `suspend` block and returns its Promise; inside it, `await()` waits for a host Promise. Both come with the API library and need no `kotlinx.coroutines`. A hook may return a Promise, and its phase ends when the Promise settles. Turning an add-on off runs `onDisable` and `onUnload`. DroidDeck then ends every subscription, timer, and pending callback the add-on holds, whether or not the hooks clean up.

### The `app` object

The API library's KDoc documents every function. In short:

| Object | Functions |
| --- | --- |
| `app.addon` | `id`, `version`, `apiVersion` |
| `app.log` | `debug`, `info`, `warn`, `error`; `console.log` (`kotlin.js.console`) and its siblings write here too |
| `app.locale` | `get(key, vararg args)`, `language()`, `number(value, digits)` (decimals as the device writes them) |
| `app.state` | `get(path)`, `set(path, value)`, `update(vararg pairs)`: the values screens bind to |
| `app.settings` | `get(key)`, `set(key, value)`, `all()` |
| `app.storage` | `get`, `set`, `remove`, `keys`: a key-value store |
| `app.db` | `insert`, `query`, `update`, `delete`, `count` on the tables of the storage schema |
| `app.files` | `read`, `write`, `append`, `list`, `exists`, `delete`, `size` in the add-on's own folder; `asset(path)`: a file of the package as text |
| `app.events` | `on(name, fn)`, `off(handle)`, `emit(name, payload)` |
| `app.tasks` | `after(ms, fn)`, `every(ms, fn)`, `cancel(handle)` |
| `app.ui` | `open(screen, params)`, `back()`, `toast(text)`, `dialog(title, text, confirm, dismiss)`, `copy(text)`, `browse(url)`, `share(text, file, type, title)`, `showing()` |
| `app.navigation` | `open(route)`, `badge(id, value)` |
| `app.permissions` | `has(name)`, `list()` |
| `app.addons` | `installed(id)`, `call(id, fn, vararg args)` |
| `app.notify` | `show(id, title, text, progress, ongoing)`, `cancel(id)` |
| `app.net` | `request(url, method, headers, body, timeout, json, save)` |
| `app.packages` | `info(names)`, `digest(name)`, `abis()`, `sdk()`, `launch(name)`, `openSettings(name, page)`, `canInstall()`, `allowInstalls()`, `uninstall(name)`, `start(…)`, `libraries(name)`, `openStore(name)` |
| `app.downloads` | `installApk(job)`, `fetch(job)`, `status(key)`, `list()`, `cancel(key)`: rows in the Downloads tab |
| `app.folders` | `granted()`, `storageRoot()`, `pick(title, suggested, launcher, start, name, place)`, `release(path)`, `stat`, `writable`, `locate(folder, name)`, `holds(folder, names)`, `list`, `walk(folder, depth, limit, skip, skipInside)`, `size`, `zipEntries`, `remove`, `copy(job)`, `bytes(path, offset, length)`, `extract(path, offset, length, to)`, `share(path, label)`, `unshare(path)`, `shared()`, `uri(path, kind)`, `access()`, `askAccess()` |
| `app.library` | `games()`, `refresh()`, `steamPlan(appId, os, branch)`, `export(job)`, `install(store, id)`, `uninstall(store, id)` |
| `app.launcher` | `foreground()`, `session()`, `runtime()`, `wifi()` |
| `app.process` | `paths()`, `canonical(path)`, `has(program)`, `remove(path)`, `start(program, …)`, `run(program, …)`, `wait(handle)`, `stop(handle)`, `kill(handle)`, `running()`, `request(socket, …)`, `freePort(from, …)` |
| `app.service` | `start(title, text, progress, busy, actions, route)`, `update(…)`, `stop()`, `running()` |
| `app.web` | `open(url, title, script)`, `openLocal(socket, headers, title, script)`, `close()` |
| `app.entries` | `library(entries, tab)`, `desktop(cards)`, `clear()` |
| `app.session` | `run(program, args, title, atPanel)`, `running()`, `mount(path, guest)`, `unmount(guest)`, `mounts()`, `guestPath(path)` |
| `app.emulators` | `list()`, `start(id, path)`, `romsFolder()`, `install(id)`, `remove(id)` |
| `app.desktop` | `installed()`, `busy()`, `install(…)`, `remove(id)` |

Where the host takes an object of options, the Kotlin function takes named arguments and builds the object: `app.net.request(url = "…", timeout = 5000)`. Arguments left out are not sent. Values cross as JSON: lists, sets, and arrays become arrays, maps become objects, `Long` becomes a number, and an enum becomes its name. An instance of any other Kotlin class, a data class included, cannot cross, and the call throws. Give screens maps, objects built with `jso { }`, or external interfaces.

`app.ui.dialog`, `app.net.request`, `app.addons.call`, `app.packages.info`, `digest` and `libraries`, `app.desktop.install` and `remove`, `app.emulators.install` and `remove`, the `app.downloads` jobs, `app.folders` calls that read folders, and `app.library` calls that reach a store return Promises. They reject rather than throw, for a bad call as well as a failed one, so a `try` around `await()` catches both. `app.net.request` fulfills for every HTTP answer, including error statuses, so check `ok`. For a feed too large to parse whole, pass a `json` shape: DroidDeck streams an answer of up to 64 MiB and puts only the parts the shape names in `json`. `true` keeps a value. An object keeps the keys it lists, and `"*"` keeps every other key. `"$if": { "console": ["PC"] }` keeps an object only when that kept field holds one of the values. `[shape]` shapes each element of an array. In tests, `testing.shape(fixture, shape)` gives the same result.

Host events are `app.foreground`, `app.session`, `addon.enabled`, `addon.disabled`, `settings.changed`, `storage.changed`, and `downloads.changed`, which delivers a row's status each time it changes. `launcher.network` reports `{ wifi }` on each change once `app.launcher.wifi()` has been called. `process.output` (`{ handle, line }`, for a program started with `lines`), `process.exit` (`{ handle, code, last }`), `service.action` (`{ id }`, a button of the service's notification) and `desktop.progress` (`{ id, stage, percent }`) come from the capabilities below.

A download job's Promise settles when its row ends: installed, failed, or cancelled. A paused row keeps the Promise open, and the job starts over when the user resumes it. Its URL must be https on a host under `network.hosts`, so downloads also need `network`. `installApk` refuses an APK that is not the expected package, is not signed by a listed key, or has no code for the device, before Android shows its install prompt.

`app.folders` takes absolute paths, and each must lie in a granted folder. The user grants one in a launcher dialog that `pick` opens: a `suggested` folder on shared storage is offered first, and the user may choose another. DroidDeck keeps that grant until the add-on calls `release` or is uninstalled with its data. Installed games' folders that `app.library.games()` reports are granted while the add-on runs. A copy or move is a row of the Downloads tab and resumes after a stop. A move removes each source file only once its copy is in place. `app.library.export` takes a Steam or GOG game's files straight into a granted folder, without installing the game.

`app.ui.share` and `app.ui.browse` work only while one of the add-on's screens is open, so a background task cannot open another app. `share` offers text, or a copy of a file from the add-on's files, through Android's share sheet. The same holds for `app.packages.start` and `openStore`, `app.session.run` and `app.emulators.start`.

`app.net.request` with `save`, a path in the add-on's files, writes a successful answer of up to 16 MiB there, such as a cover or an icon, without a row in the Downloads tab. `app.files.asset` reads a file the package ships, such as a catalog, after checking it against the package's digests.

`app.folders.bytes` reads up to 1 MiB of a granted file as a string with one character per byte (0–255), for headers of disc images and archives; `extract` copies up to 8 MiB of one into the add-on's files, as for an icon stored inside a game file. `share` (`files.share`) makes a granted folder available to other apps: it is listed as a place in Android's file picker and in DroidDeck's explorer, and `uri` gives a content URI for one of its files (`document`, or `file` for apps that take a plain content URI) or for a folder (`tree`). `app.packages.start` hands such a URI to another app's activity: it builds the intent from a component or package, an action, categories, data, typed extras and flags, and grants the app read and write access to each content URI, and to the whole shared folder of a document, so the other files of a disc image open too. Only URIs from `uri` can be handed over.

#### Native programs, the background service, and web pages

`app.process` runs the programs a package ships under `bin/<abi>/<name>` and lists under `programs`. It needs `process.native`, a privileged permission (see [Signing and trust](#signing-and-trust)); bundled add-ons get it through the APK's signature. `paths()` gives the folders a program may use: `files` is where `app.files` reads and writes, `home` holds what the files quota should not count, such as a database, and `cache`, `external` (the launcher's folder on shared storage) and `storage` (the launcher's own storage on each volume) complete it. Every path an add-on passes, as a working folder, a socket, or to `remove`, must lie in `files` or `home`.

- `start` resolves with a handle. A program's output goes to a log in the add-on's files, rotated with `rotate`; with `lines`, each line also arrives as `process.output`. Its end arrives as `process.exit`. `HOME` is the `home` folder, and `LD_` variables are refused.
- `run` waits for a program's end and resolves with its code and the last 64 KiB it wrote.
- `request` speaks HTTP/1.1 to a program listening on a Unix socket, so its API is reachable by the add-on and by no other app.
- `freePort` finds ports for a program to listen on.
- Every program ends when the add-on stops, is turned off, or the app crashes.

`app.service` (`background.service`) keeps the launcher running while it is in the background, with a notification the add-on describes: a title, a text, progress, and up to three buttons that arrive as `service.action`. A tap opens one of the add-on's tabs. `start` returns false when Android does not allow a start, as from the background. The service ends with the add-on.

`app.web` (`web.view`) opens a page in the launcher's web view: an https page of a host under `network.hosts`, or, with `openLocal` and `process.native`, the page a program serves on a Unix socket, with headers such as credentials added to every request. A `script` runs after each page loads.

`app.folders.pick` with `launcher = true` (needs `process.native`) picks a folder in the launcher's own storage, never in the add-ons' folder, for a program that works there. The picker opens in `start`, lists `place` among its places, and offers `name` for a new folder.

A host function that has no value returns `null`.

#### Library entries, Desktop cards, sessions and Linux packages

`app.entries` (`library.entries`) puts the add-on's own entries into the launcher. `library` replaces its Library entries: they sort into All, Favorites and search, into a Library tab named `tab` (which the user moves and hides under Manage library like the Library's own tabs), and open the entry's `screen` with its `params` in the detail pane. `group` names the platform an entry is listed under when the Library groups by platform, and `badge` is a short label on its tile. `desktop` replaces its cards on the Desktop page: an `available` card sorts after the separator, `progress` replaces the badge, and a card with `emulator` (an ID from `app.emulators.list()`) takes the place of that emulator's own card and shows its icon when it has no `image`. Images are `@asset:` or a package path, `file:` in the add-on's files, or `package:<name>` for an installed app's icon (`packages.query`); save a remote image with `app.net.request(save = …)` first. The entries go when the add-on stops, so set them again in `onLoad`, from a cache in `app.storage` when the scan behind them takes a while.

`app.session` starts a program in a game session (`session.run`) and mounts granted folders in every session that starts afterwards (`session.mounts`), each at a path under `/mnt/` that DroidDeck does not use itself. `guestPath` tells where a granted file appears inside a session, through a mount or as DroidDeck maps shared storage. `app.emulators` lists the emulators DroidDeck runs in its Linux session and starts a granted game in one with DroidDeck's own arguments; `romsFolder` grants DroidDeck's ROM folder. With `desktop.packages`, `install` and `remove` put one of them in or take it out as its own Desktop card does, from DroidDeck's package list, and `emulators.progress` reports the install; an add-on whose card takes an emulator's place offers that emulator this way. An add-on extends these emulators and replaces none of them. `app.desktop` (`desktop.packages`) installs AppImages into the Linux runtime through DroidDeck's package installer: the add-on names the build by an https URL on one of its hosts and its SHA-256, the program lands at `/opt/appimages/<id>.AppImage`, and `desktop.progress` reports the install. IDs of DroidDeck's own packages are refused, and an add-on removes only what it installed.

Use `kotlin.js.JSON` for encoding and `kotlin.js.Date.now()` for the clock.

### Generated declarations

`dlc.py build` writes Kotlin declarations into `.droiddeck/` from the manifest, the storage schema, the default locale, and the screens: a typed key for each setting, table, locale key, screen, and event, and a row interface for each table. Code that uses them fails at build time on:

- a misspelled setting key, table, column, locale key, screen path, or event name;
- a value of the wrong type for a setting or a column.

`NotesRow` is the row interface of the table `notes`. Every row has an `id`, and the other columns are nullable.

### What the engine runs

The code runs on Rhino 1.7.15. The Kotlin/JS compiler emits ES5, so classes, lambdas, `suspend` functions, and the rest of the language work. The engine's own built-ins are reached through the standard library's `kotlin.js` declarations, such as `JSON`, `Math`, `Date`, `Promise`, `RegExp`, and `console`. The build adds no browser or Node.js declarations.

- **Missing in the engine:** `Proxy`, `Reflect`, lookbehind (`(?<=`, `(?<!`) and named groups in regular expressions, `matchAll`, `Promise.any`, `WeakRef`, `findLast`, and `Intl`.
- Rhino has no `u` flag for regular expressions, and Kotlin's `Regex` adds it to every pattern. The engine leaves the flag out wherever the pattern means the same without it, so `Regex` works. It throws a `SyntaxError` for a pattern that needs the flag: Unicode property escapes (`\p{…}`), code point escapes (`\u{…}`), and emoji or other characters outside the Basic Multilingual Plane inside a character class or before a quantifier.
- Tests run under the same rules: the test runner refuses the patterns the engine refuses, although Node could run them. `dlc.py build` also refuses a compiled module whose regular expressions use lookbehind, named groups or either escape, and names the Kotlin file and line.

- **Added:** `crypto.getRandomValues` fills an integer typed array of up to 65,536 bytes from the device's secure random source. The API library's `randomBytes(count)` and `randomToken(length, alphabet)` use it for passwords and keys; `kotlin.random.Random` is not secure.

An add-on depends only on the Kotlin standard library and the API library. Other libraries, such as `kotlinx.coroutines` and `kotlinx.serialization`, are not bundled.

### Speed

The engine interprets the compiled code, so it runs several times slower than the same Kotlin compiled for a phone's JVM. Every call into the standard library also costs more than in a JIT. The build gives two hot standard-library functions a native path: string hashing, which `HashMap` and `HashSet` with `String` keys use, and `trim`. The engine's `Array.prototype.sort` is stable, as ES2019 requires, so `sortedBy` and its siblings sort natively.

- **Long loops:** a loop that does real work for each of hundreds of entries should give the thread back between parts. `Slices` from `com.droiddeck.addon` pauses once 150 ms have passed: `val slices = Slices(); for (x in items) { work(x); slices.next() }`. Each part then runs in a callback of its own with a fresh budget, so none reaches its 2 seconds on a slow device. `pause()` gives the thread back unconditionally.
- **Screens:** a screen whose state changes often, such as one that shows download progress, should keep what it worked out, such as a filtered and sorted list, until its inputs change. It should not rebuild everything on every change.
- **What crosses:** plain objects built with `jso { }` whose values are all strings, numbers, booleans or null cross without a copy. Kotlin lists and maps are converted element by element.

### Limits

| What | Limit |
| --- | --- |
| A lifecycle hook | 10 seconds and 200 million instructions, then its Promise must settle within the same 10 seconds |
| A callback, action, timer, or result | 2 seconds and 50 million instructions |
| Failures in a row before the add-on is turned off | 5, counting thrown errors and Promises rejected with nothing to handle them |
| A call to another add-on | answered within 30 seconds |
| Timers, subscriptions, modules | 64, 200, 200 |
| Interval of `every` | at least 100 ms |
| Strings built by `repeat`, `padStart`, `padEnd` | 1,048,576 characters |
| A value crossing to the host | JSON only, at most 100,000 elements and 32 levels deep |

The seconds of a script run count the CPU time of the add-on's thread, so a run is not stopped while Android holds back a background app. The seconds a hook's Promise has to settle are elapsed time. `try`/`catch` cannot catch a budget stop. The sandbox has no Java access, no `eval`, no `Function` constructor, no `fetch`, and no file or process API outside `app`.

### Errors and the log

Uncaught errors, rejected hook Promises, and budget stops go to the add-on's log with the Kotlin file and line, mapped through the source map. The manager shows the log on the add-on's details page. A failing lifecycle hook puts the add-on into an error state, and the manager shows the reason.

### Tests

```sh
python tools/addons/dlc.py test my-counter
```

`dlc.py test` compiles `src/` and `tests/` together and runs every `@Test` of `kotlin.test` under `tests/` in Node.js, which Gradle downloads on first use. Each test gets a fresh in-memory `app`: state, settings with their defaults, storage, files, the database, events, and timers work as in DroidDeck. Host functions such as `app.net.request`, `app.packages.info` and `app.folders.pick` throw until the test stubs them with `testing.stub("net.request") { … }`. Assertions come from `kotlin.test`. `testing.deliver(name, payload)` calls event listeners as the host would, and `testing.log()` returns the log lines; `testing` comes from `com.droiddeck.addon.testing`.

```kotlin
import com.droiddeck.addon.app
import kotlin.test.Test
import kotlin.test.assertEquals

class MainTest {
    @Test
    fun addCounts() {
        add()
        assertEquals(1, app.state.get<Int>("count"))
    }
}
```

The tests run in Node, not in DroidDeck's engine, so they check the add-on's logic, not the engine's limits. The repository's Python suite runs the tests of every add-on in `addons/`.

## Screens

A screen is a JSON tree of nodes that DroidDeck draws with its own components, so pages match the app in dark and light mode and work with a controller. Screens never call scripts while they are drawn; they bind to `state` and `settings`.

```json
{
  "type": "Screen",
  "title": "@locale:title",
  "onOpen": "opened",
  "children": [
    { "type": "Text", "text": "${t('count', state.count)}", "style": "title" },
    { "type": "Button", "id": "press", "text": "@locale:press", "style": "primary", "onClick": "press",
      "enabled": "state.count < 10" },
    { "type": "LazyColumn", "items": "state.notes", "key": "${item.id}",
      "item": { "type": "Card", "onClick": { "navigate": "ui/note.json", "params": { "id": "item.id" } },
                "children": [{ "type": "Text", "text": "${item.text}" }] },
      "empty": { "type": "Text", "text": "@locale:no_notes", "style": "caption" } }
  ]
}
```

| Node | Properties |
| --- | --- |
| `Screen` | `title`, `onOpen`, `scroll`, `spacing`, `children` |
| `Column` | `spacing`, `arrangement`, `children` |
| `Row` | `spacing`, `arrangement`, `scroll` (sideways), `children` |
| `Box` | `contentAlign`, `children` |
| `Card` | `onClick`, `spacing`, `children` |
| `Text` | `text`, `style` (`headline`, `title`, `body`, `label`, `caption`), `color` (`accent`, `muted`, `ok`, `warn`, `error`), `maxLines` |
| `Button` | `text`, `onClick`, `enabled`, `style` (`primary`, `secondary`, `compact`, `text`), `icon` |
| `Chip` | `text`, `selected`, `tone` (`ok`, `busy`, `warn`), `onClick`, `enabled`: a filter tab with `onClick`, an info chip without |
| `Icon` | `name`, `size`, `color`, `description` |
| `Image` | `src`, `size` (its width when framed), `scale`, `shape` (`capsule`, a cover; `wide`, 16:9), `description` |
| `Tile` | `title`, `image` (tall), `wide`, `shape` (`capsule` or `wide`), `subtitle`, `badge`, `badgeTone`, `corner`, `onClick`: a cover card as in the library |
| `TextField` | `value` (binding), `label`, `placeholder`, `onChange`, `onSubmit`, `validate`, `keyboard`, `singleLine`, `enabled` |
| `Checkbox` | `checked` (binding), `label`, `onChange`, `enabled` |
| `Switch` | `checked` (binding), `label`, `summary`, `onChange`, `enabled` |
| `Slider` | `value` (binding), `label`, `min`, `max`, `steps`, `onChange`, `enabled` |
| `Dropdown` | `selected` (binding), `options`, `label`, `icon`, `onChange`, `enabled`: with `icon`, a header button that opens the launcher's side list |
| `LazyColumn` | `items`, `key`, `spacing`, `resetOn`, `item` (template), `empty` |
| `LazyGrid` | `items`, `key`, `spacing`, `minWidth`, `resetOn`, `item` (template), `empty`: follows the library's tile size setting |
| `Header` | `title`, `count`, `query` (binding), `placeholder`, `onQuery`, `display`, `children` (its buttons): a tab's header, whose search field opens from a button; `display` adds the library's tile size button, which a `LazyGrid` follows |
| `Group` | `title`, `detail`, `children`: a settings section |
| `Setting` | `title`, `summary`, `stacked`, `children` (its controls) |
| `Readiness` | `passing`, `total`, `open` (binding), `line`, `title`, `ready`, `children`: a checklist card that opens and closes |
| `Check` | `state` (`ok`, `busy`, or anything else for a warning), `title`, `detail`, `divider`, `children` (its buttons) |
| `Choice` | `label`, `status`, `selected`, `enabled`, `onClick`, `copy` (text a copy button puts on the clipboard) |
| `Spacer` | `size` |
| `Divider` | none |
| `Dialog` | `visible`, `title`, `text`, `confirm`, `dismiss` (`{ "text", "onClick" }`), `onDismiss`, `wide` (up to 640 dp instead of Android's dialog width, for content side by side), `children`; content taller than the screen scrolls |
| `ProgressIndicator` | `progress`, `style` |
| `Qr` | `value`, `size` (default 200), `description`: a QR code of `value`, dark on white, for another device's camera |

Every node also takes:

- `id`, which names it for tests;
- `visible`, `padding` (a number, or sides), `width` and `height` (`fill` or `wrap`), `weight`, and `align`.

A lazy list that is at its top stays there when its items change; when the value of `resetOn` changes, such as the sort or the filter, it scrolls back to the top.

An image source (`Image.src`, `Tile.image`, `Tile.wide`) is `@asset:path`, or an expression whose value is a package path, `file:path` for a file in the add-on's storage, `package:<name>` for an installed app's icon (with `packages.query`), or an `https` URL. PNG, JPEG, WebP and SVG files are shown. A URL is shown only when the add-on holds the `network` permission and lists the host under `network.hosts`; every redirect is checked the same way.

### Values

- **Text properties** take plain text, `@locale:key`, or text with `${expression}` parts.
- **Other values** take a JSON literal, or a string that is an expression, such as `"state.count > 0"`. Text in an expression is quoted, so `{ "set": "state.mode", "value": "'open'" }` stores the text `open`; a bare word would be a path, and a path that does not start at one of the roots below is refused.
- **Bindings** are paths under `state.` or `settings.` that the input reads and writes.
- **Expressions** are a small language, not JavaScript:
  - paths (`state.items[0].name`), literals, `+ - * / %`, comparisons, `&& || !`, and `a ? b : c`;
  - the functions `t(key, …)`, `len`, `empty`, `str`, `num`, `contains`, `lower`, `upper`, `round(x, digits)`, `join(list, separator)`, `min`, and `max`.
- **Roots** are `state`, `settings`, `params` (from `navigate` or `app.ui.open`), `item` and `index` inside a `LazyColumn` or `LazyGrid`, `addon`, and `screen`: the page's `width` in dp and `narrow`, true below 640 dp, where the launcher's own pages stack their headers.

### Actions

| Action | Effect |
| --- | --- |
| `"name"` | Calls the export `name` with an event object. |
| `{ "call": "name", "args": { "id": "item.id" } }` | Calls with arguments; each argument is a value. |
| `{ "navigate": "ui/x.json", "params": { … } }` | Opens a screen of the package. |
| `{ "back": true }` | Leaves the screen. |
| `{ "set": "state.x", "value": … }`, `{ "toggle": "state.x" }` | Writes a binding without a script. |
| `{ "open": "route" }` | Opens a launcher route. |
| `[ … ]` | Runs several actions in order. |

An input's `onChange` and `onSubmit` add `value`, and a text field's also add `valid`. In Kotlin, an action takes an `external interface` that extends `ActionEvent` with its arguments, such as `external interface NoteEvent : ActionEvent { val id: Int }`.

## Translations

`locales/<language>.json` maps keys to text, such as `locales/en.json` and `locales/de.json`.

- `{1}`, `{2}`, … take the arguments of `app.locale.get` or `t()`.
- `key.one` and `key.other` choose by the first number: `t('count', state.count)`.
- DroidDeck looks a key up in each of the user's languages in order, each with and then without its region, and last in `defaultLocale`.
- `dlc.py validate` warns about keys that a translation has and the default language lacks.

## Storage

- **Key-value:** `app.storage` keeps JSON values in `kv.json`.
- **Files:** `app.files` works inside the add-on's own folder.
- **Database:** tables are declared in `storage/schema.json`:

```json
{
  "$schema": "../.droiddeck/schemas/storage.schema.json",
  "version": 2,
  "tables": {
    "notes": { "columns": { "text": "text", "created": "integer", "pinned": "boolean" }, "indexes": [["created"]] }
  },
  "migrations": [
    { "version": 2, "steps": [{ "addColumn": { "table": "notes", "column": "pinned", "type": "boolean", "default": false } }] }
  ]
}
```

- Column types are `integer`, `real`, `text`, `boolean`, and `json`. Every table has an `id` added to it.
- `tables` describes the current version. `migrations` bring older databases up to it with `createTable`, `addColumn`, `dropTable`, `addIndex`, and `dropIndex`.
- Queries take `where` (a value, or comparisons such as `{ ">": 3 }`, `{ "like": "a%" }`, `{ "in": [1, 2] }`), `orderBy`, `desc`, `limit` (100 by default), and `offset`.

Uninstalling asks the user whether to keep the add-on's data for a later reinstall.

## Permissions

The user grants permissions at install and can revoke them in the manager. Every host function checks them on each call. Use `app.permissions.has` before an optional feature.

| Permission | Level | Allows |
| --- | --- | --- |
| `notifications` | normal | `app.notify` |
| `network` | dangerous | `app.net.request` to `network.hosts` |
| `downloads` | dangerous | the shared download queue |
| `packages.query`, `packages.launch` | normal | seeing and opening Android apps |
| `packages.install` | dangerous | installing apps, each after a confirmation |
| `folders`, `files.share` | dangerous | folders the user picks, and sharing their files |
| `media.playback` | normal | the launcher's player |
| `library.read` | dangerous | reading the game library |
| `library.manage` | dangerous | installing and uninstalling store games |
| `library.entries` | normal | adding library entries |
| `session.mounts` | dangerous | picked folders inside game sessions |
| `session.run` | dangerous | starting programs in a game session |
| `desktop.packages` | dangerous | installing and removing programs in the Linux runtime |
| `background.service` | dangerous | working in the background with a notification |
| `web.view` | normal | web pages from the add-on or its hosts |
| `process.native` | privileged | native programs shipped in the package |

Capabilities beyond `app.notify`, `app.net`, `app.packages`, `app.downloads`, `app.folders`, `app.library`, `app.launcher`, `app.process`, `app.service`, `app.web`, `app.entries`, `app.session`, `app.emulators`, and `app.desktop` arrive with the add-ons that need them. Their permissions are reserved now so manifests stay valid. A privileged permission also needs a package signed by a key that DroidDeck trusts as privileged.

## Signing and trust

```sh
python tools/addons/dlc.py keygen ~/keys/example.json --name "Example"   # prints its trust-store entry
python tools/addons/dlc.py pack my-counter --key ~/keys/example.json
python tools/addons/dlc.py inspect my-counter-1.0.0.dlc --trust trusted-keys.json
```

- A `.dlc` is a ZIP archive. Its `signature.json` lists the SHA-256 of every file. A signed package adds an ECDSA P-256 signature of that list and the signer's public key.
- DroidDeck installs a package from a file only if a key in its trust store signed it, or in developer mode.
- An update must come from the same signer as the installed version.
- Keep the key file secret. Losing it means users must uninstall before they can install your next version.

Add-ons in this repository's `addons/` folder are built into the APK by the Gradle task `packAddons`. They are trusted through the APK's signature and need no key.

## Publishing in a repository

DroidDeck lists no add-ons of its own. Users add a repository under Settings › Plugins › *Add-on repositories* by the https address of its `index.json`. DroidDeck then lists what the repository offers and marks updates of installed add-ons.

```sh
python tools/addons/dlc.py pack my-counter -o site/packs/counter-1.1.0.dlc --key ~/keys/example.json
python tools/addons/dlc.py index site/index.json site/packs/counter-1.1.0.dlc --name "Example add-ons" --category tools --changelog "Counts faster"
```

`dlc.py index` creates or updates the index. It checks each package and records its version, size, SHA-256, signer, API version, and minimum app version. It takes the add-on's name and description from the manifest, one text per language when they are `@locale:` keys. A release with the same version replaces the old entry. Package URLs are relative to the index unless `--url-prefix https://…` names the folder that serves them. Serve the folder over https as it is.

```json
{
  "format": 1,
  "name": "Example add-ons",
  "addons": [{
    "id": "com.example.counter",
    "name": { "en": "Counter", "de": "Zähler" },
    "description": "Counts presses.",
    "author": "Example",
    "categories": ["tools"],
    "homepage": "https://example.org/counter",
    "releases": [{
      "version": "1.1.0", "url": "packs/counter-1.1.0.dlc", "sha256": "…", "size": 5591,
      "apiVersion": 1, "minAppVersion": "0.8.0", "signer": "…", "changelog": "Counts faster"
    }]
  }]
}
```

- Text fields hold plain text or one text per language tag.
- DroidDeck offers the newest release whose `apiVersion` and `minAppVersion` fit the installed app.
- If several repositories list the same add-on, the newest release wins. With equal versions, the repository added first wins.
- DroidDeck skips entries it cannot read: an ID that is not a manifest ID, a version that is not a version, a URL that is not https, or a digest that is not 64 hex digits. The rest of the index still loads.
- Limits: the index may be at most 2 MiB and list at most 1000 add-ons, with at most 50 releases each.
- The download must match the listed size and SHA-256, and its manifest must match the listed ID and version. Then DroidDeck installs it like a file the user picked, so the signature and trust rules above apply unchanged. An unsigned release from a repository installs only in developer mode.
- DroidDeck checks a repository when the page opens, if the last check is more than six hours old, and on **Check now**. When a check fails, it keeps showing the last index it read.

## Conventions for the add-ons in this repository

The add-ons under [`addons/`](../../addons/) follow one layout, so a new one reads like the others. [`addons/recomps`](../../addons/recomps) and [`addons/syncthing`](../../addons/syncthing) are the models, and [`addons/emulators-plus`](../../addons/emulators-plus) is the model for Library entries and Desktop cards.

**Identity.**

- The folder is `addons/<id>/`, and `<id>` is the manifest's `id`: lower-case letters, digits and `-`.
- `author` is `DroidDeck`.
- `minAppVersion` is the first release that has every capability the add-on calls.
- `name` and `description` are `@locale:title` and `@locale:description`.
- `$schema` points at `.droiddeck/schemas/manifest.schema.json`.

**Manifest.**

- List only the permissions the code calls, and every host under `network.hosts` by name. Use a `*.` pattern only for a CDN whose hosts change.
- A page in the navigation names `placement` and `after`, so it sits next to the pages it belongs with.
- `enabledByDefault` is `true` only for an add-on that replaces a feature DroidDeck used to have built in.

**Code.** Each file starts with a one-line comment that says what it holds.

| File | Holds |
| --- | --- |
| `src/Main.kt` | The `@JsExport` functions that the manifest and the screens name, and nothing else. Each one reads its arguments and hands the work to another file. |
| `src/State.kt` | What the add-on knows and keeps: the cached data in storage or files, and the jobs that are running. |
| `src/View.kt` | Plain values for the screens, built from `State`. |
| `src/Text.kt` | Text the user sees: formatting of numbers, sizes and times through `app.locale`, and host errors in the user's language. |
| `src/Util.kt` | Small helpers that fit nowhere else. |
| One file per outside source | A file for each source the add-on reads, such as `Catalog.kt` or `Api.kt`. It turns that source's format into the add-on's own types. |

A call on a `dynamic` value is itself dynamic, and that includes `.also { }` and `?.let { }`, so their lambdas get no `it`. Give the value a type first, with `.unsafeCast<Any?>()` or `val o: dynamic = …`, and build objects for the host with `obj(…)`.

**Tests.**

- Tests go in `tests/<Area>Test.kt`. Sample data in the source's own format goes in `tests/Fixtures.kt`, and stubs that stand in for a host service go in `tests/Fake.kt`.
- Each host function a test reaches is stubbed with `testing.stub`. A test never relies on the network.
- Logic that does not need `app` stays in plain functions, so a test calls it directly.

**Screens.** `ui/main.json` is the page in the navigation. Further pages are named after what they show, such as `ui/port.json` or `ui/advanced.json`. A page binds to `state` and calls an export through an action; it never builds text itself that `Text.kt` could build. A `color` is a literal, so text whose colour depends on the state is two nodes with opposite `visible` conditions.

**Translations.**

- `locales/en.json` is the default, and `locales/de.json` is always there too. Further languages are welcome.
- Keys are `snake_case`, and a plural uses `.one` and `.other`.
- A key names what the text says, not where it appears.

**Assets.** The icon is `assets/icon.svg`: a single-colour path in a 24 × 24 `viewBox`, like the Material icons DroidDeck draws.

**Data.**

- Remote data is cached in storage or files and shown from the cache first. A refresh replaces the cache only when it succeeds.
- A remote image is saved with `app.net.request(url, save = "covers/<name>")` and shown as `file:covers/<name>`. Screens and entries never load remote images themselves.
- Data that a built-in feature kept before the add-on replaced it is moved into the add-on's own storage on its first start. The data is moved only once, and the old copy is kept until the move has succeeded.

**What the core may know.** DroidDeck's code never names an add-on: no ID, no class name, and none of its text. When an add-on needs something DroidDeck cannot do yet, build it as a general capability first. Its tests do not mention the add-on. Document it in this guide and in [addon-system.md](../development/addon-system.md), then use it from the add-on.

## Editor support

Open the add-on folder as a Gradle project in IntelliJ IDEA or Android Studio. Its Gradle files make it one, so completion and type errors come from the API library and the generated declarations.

The manifest and storage schema validate through their `$schema` fields. For screens and translations, map the schemas in the editor's settings: in IntelliJ IDEA and Android Studio under Languages & Frameworks › Schemas and DTDs › JSON Schema Mappings, in VS Code like this:

```json
{
  "json.schemas": [
    { "fileMatch": ["ui/*.json"], "url": "./.droiddeck/schemas/screen.schema.json" },
    { "fileMatch": ["locales/*.json"], "url": "./.droiddeck/schemas/locale.schema.json" }
  ]
}
```

The schemas help while editing. `dlc.py validate`, and DroidDeck itself, still check what the schemas cannot, such as missing locale keys, files the manifest names, and expressions.
