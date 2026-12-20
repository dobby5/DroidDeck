# Writing DroidDeck add-ons

An add-on adds pages, settings, and background work to DroidDeck without changing the app. It is a `.dlc` package: a manifest, JavaScript compiled from TypeScript, JSON screens, translations, assets, and an optional database schema. DroidDeck checks the package's files and signature before anything runs, runs its scripts in a sandbox, and keeps its data apart from other add-ons.

This guide covers what an add-on author needs. The design and its decisions are in [addon-system.md](../development/addon-system.md).

- The API: [`tools/addons/types/droiddeck.d.ts`](../../tools/addons/types/droiddeck.d.ts)
- JSON schemas for editors: [`schemas/`](schemas/)
- The tool: [`tools/addons/dlc.py`](../../tools/addons/dlc.py)
- A complete add-on: [`addons/example`](../../addons/example)

## Quick start

You need Python 3.10 or newer and Node.js 18 or newer. The first build installs the pinned TypeScript compiler into `tools/addons/node_modules`.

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
├── tsconfig.json        extends tools/addons/tsconfig.base.json
├── src/main.ts          the entry module and further modules (not packed)
├── tests/*.test.ts      tests that dlc.py test runs in Node (not packed)
├── scripts/             build output: main.js and source maps (packed, not committed)
├── ui/main.json         screens
├── locales/en.json      translations, one file per language
├── storage/schema.json  database tables (optional)
├── assets/              icons and images
└── .droiddeck/          generated declarations and schemas (not packed, not committed)
```

`dlc.py pack` leaves out `src/`, `tests/`, `tsconfig.json`, `node_modules/`, and every hidden entry. DroidDeck leaves out the same entries when it loads a folder.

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
| `apiVersion` | The API version the scripts use: `1`. |
| `minAppVersion` | The oldest DroidDeck version the add-on runs on. |
| `entryPoint` | The compiled entry module under `scripts/`, normally `scripts/main.js`. |
| `icon` | An image in the package, shown in the manager. |
| `permissions` | See [Permissions](#permissions). |
| `network.hosts` | The hosts `app.net.request` may reach, such as `api.example.com` or `*.example.com`. Required with the `network` permission. |
| `dependencies` | Other add-ons, as `"id@range"` (`com.example.base@^1.2.0`) or `{ "id", "version", "optional" }`. |
| `exports` | Functions of the entry module that other add-ons may call. |
| `events` | Events the add-on may emit; others receive them as `<id>:<event>`. |
| `settings` | Settings that DroidDeck draws under Settings › Plugins. |
| `navigation` | Tabs. `placement` is `bar`, `more` (default), or `hidden`; `after` names the route the tab follows. `icon` is a Material icon name. |
| `settingsScreen` | A screen that replaces the settings rows with a section of its own. |
| `gameActions` | A function under `exports` that a game's page calls with `{ store, id, title, steamAppId }` (each may be null). It returns, or resolves with, up to three `{ label, screen, params }`, and each becomes a button that opens that screen. It needs `library.read` and must answer within 3 seconds. |
| `storage` | The database schema. |
| `enabledByDefault` | Whether a bundled add-on starts on. |
| `defaultLocale` | The language used when no translation matches, `en` by default. |

Settings have a `key`, a `type`, a `title`, and optionally a `summary` and a `default`:

- `text`: a string.
- `toggle`: true or false.
- `number`: with optional `min` and `max`.
- `choice`: `options` of `{ "value", "label" }`.

## Scripts

The entry module exports the functions DroidDeck calls:

- The lifecycle hooks `onInstall`, `onUpdate(previous)`, `onLoad`, `onEnable`, `onDisable`, `onUnload`, and `onUninstall`. All are optional.
- The actions that screens name.
- The functions listed under `exports`.

```ts
import * as notes from "./notes";

export function onLoad(): void {
  app.state.update({ count: app.storage.get<number>("count") ?? 0, notes: notes.all() });
}

export function press(): void {
  const count = (app.storage.get<number>("count") ?? 0) + 1;
  app.storage.set("count", count);
  app.state.set("count", count);
}

export async function refresh(): Promise<void> {
  const r = await app.net.request({ url: "https://api.example.com/items" });
  if (r.ok) app.state.set("items", JSON.parse(r.body));
}
```

A hook may be `async`, and its phase ends when its Promise settles. Turning an add-on off runs `onDisable` and `onUnload`. DroidDeck then ends every subscription, timer, and pending callback the add-on holds, whether or not the hooks clean up.

### The `app` object

`droiddeck.d.ts` documents every function. In short:

| Object | Functions |
| --- | --- |
| `app.addon` | `id`, `version`, `apiVersion` |
| `app.log` | `debug`, `info`, `warn`, `error`; `console.log` and its siblings write here too |
| `app.locale` | `get(key, ...args)`, `language()` |
| `app.state` | `get(path)`, `set(path, value)`, `update(values)`: the values screens bind to |
| `app.settings` | `get(key)`, `set(key, value)`, `all()` |
| `app.storage` | `get`, `set`, `remove`, `keys`: a key-value store |
| `app.db` | `insert`, `query`, `update`, `delete`, `count` on the tables of the storage schema |
| `app.files` | `read`, `write`, `append`, `list`, `exists`, `delete`, `size` in the add-on's own folder |
| `app.events` | `on(name, fn)`, `off(handle)`, `emit(name, payload)` |
| `app.tasks` | `after(ms, fn)`, `every(ms, fn)`, `cancel(handle)`; `setTimeout` and `setInterval` use them |
| `app.ui` | `open(screen, params)`, `back()`, `toast(text)`, `dialog({ title, text, confirm, dismiss })`, `copy(text)`, `browse(url)` |
| `app.navigation` | `open(route)`, `badge(id, value)` |
| `app.permissions` | `has(name)`, `list()` |
| `app.addons` | `installed(id)`, `call(id, fn, ...args)` |
| `app.notify` | `show({ id, title, text, progress, ongoing })`, `cancel(id)` |
| `app.net` | `request({ url, method, headers, body, timeout })` |
| `app.packages` | `info(names)`, `digest(name)`, `abis()`, `sdk()`, `launch(name)`, `openSettings(name, page)`, `canInstall()`, `allowInstalls()`, `uninstall(name)` |
| `app.downloads` | `installApk(job)`, `fetch(job)`, `status(key)`, `list()`, `cancel(key)`: rows in the Downloads tab |
| `app.folders` | `granted()`, `storageRoot()`, `pick({ title, suggested })`, `release(path)`, `stat`, `writable`, `locate(folder, name)`, `holds(folder, names)`, `list`, `size`, `zipEntries`, `remove`, `copy(job)`, `access()`, `askAccess()` |
| `app.library` | `games()`, `refresh()`, `steamPlan(appId, os, branch)`, `export(job)`, `install(store, id)`, `uninstall(store, id)` |

`app.ui.dialog`, `app.net.request`, `app.addons.call`, `app.packages.info` and `digest`, the `app.downloads` jobs, `app.folders` calls that read folders, and `app.library` calls that reach a store return Promises. They reject rather than throw, for a bad call as well as a failed one. `app.net.request` fulfills for every HTTP answer, including error statuses, so check `ok`. For a feed too large to parse whole, pass a `json` shape: DroidDeck streams an answer of up to 64 MiB and puts only the parts the shape names in `json`. `true` keeps a value. An object keeps the keys it lists, and `"*"` keeps every other key. `"$if": { "console": ["PC"] }` keeps an object only when that kept field holds one of the values. `[shape]` shapes each element of an array. In tests, `testing.shape(fixture, shape)` gives the same result.

Host events are `app.foreground`, `app.session`, `addon.enabled`, `addon.disabled`, `settings.changed`, `storage.changed`, and `downloads.changed`, which delivers a row's status each time it changes.

A download job's Promise settles when its row ends: installed, failed, or cancelled. A paused row keeps the Promise open, and the job starts over when the user resumes it. Its URL must be https on a host under `network.hosts`, so downloads also need `network`. `installApk` refuses an APK that is not the expected package, is not signed by a listed key, or has no code for the device, before Android shows its install prompt.

`app.folders` takes absolute paths, and each must lie in a granted folder. The user grants one in a launcher dialog that `pick` opens: a `suggested` folder on shared storage is offered first, and the user may choose another. DroidDeck keeps that grant until the add-on calls `release` or is uninstalled with its data. Installed games' folders that `app.library.games()` reports are granted while the add-on runs. A copy or move is a row of the Downloads tab and resumes after a stop. A move removes each source file only once its copy is in place. `app.library.export` takes a Steam or GOG game's files straight into a granted folder, without installing the game.

A host function that has no value returns `null`.

Use `JSON` for encoding and `Date.now()` for the clock.

### Generated types

`dlc.py build` writes `.droiddeck/addon.d.ts` from the manifest, the storage schema, the default locale, and the screens. With it, these mistakes fail at build time:

- a misspelled setting key, table, column, locale key, screen path, or event name;
- a value of the wrong type for a setting or a column.

`DroidDeckAddon.Row<"notes">` is the row type of a table. Every row has an `id`, and the other columns may be `null`.

### What the engine runs

Scripts run on Rhino 1.7.15. `tsc` lowers classes, `async`/`await`, destructuring, spread, and `for…of` to ES5, so all of them work. `tsconfig.base.json` lists only the built-ins Rhino has.

- **Available:** ES2015 apart from the exceptions below, plus `includes`, `Object.values`, `Object.entries`, `padStart`, `Promise.prototype.finally`, `flat`, `Object.fromEntries`, `trimStart`, `Promise.allSettled`, `replaceAll`, `at`, and `Object.hasOwn`.
- **Missing:** `Proxy`, `Reflect`, lookbehind (`(?<=`, `(?<!`), named groups and the `y` and `u` flags in regular expressions, `matchAll`, `Promise.any`, `WeakRef`, `findLast`, and `Intl`. Node, where tests run, has these, so `dlc.py build` and `dlc.py test` refuse scripts whose regular expressions use them.

An add-on imports only its own modules, by relative path. npm packages are not bundled.

### Limits

| What | Limit |
| --- | --- |
| A lifecycle hook | 10 seconds and 200 million instructions, then its Promise must settle within the same 10 seconds |
| A callback, action, timer, or result | 2 seconds and 50 million instructions |
| Failures in a row before the add-on is turned off | 5, counting thrown errors and Promises rejected with nothing to handle them |
| A call to another add-on | answered within 30 seconds |
| Timers, subscriptions, modules | 64, 200, 200 |
| Interval of `every` and `setInterval` | at least 100 ms |
| Strings built by `repeat`, `padStart`, `padEnd` | 1,048,576 characters |
| A value crossing to the host | JSON only, at most 100,000 elements and 32 levels deep |

`try`/`catch` cannot catch a budget stop. The sandbox has no Java access, no `eval`, no `Function` constructor, no `fetch`, and no file or process API outside `app`.

### Errors and the log

Uncaught errors, rejected hook Promises, and budget stops go to the add-on's log with the TypeScript file and line, mapped through the source maps. The manager shows the log on the add-on's details page. A failing lifecycle hook puts the add-on into an error state, and the manager shows the reason.

### Tests

```sh
python tools/addons/dlc.py test my-counter
```

`dlc.py test` compiles `src/` and `tests/` together and runs every `tests/**/*.test.ts` in Node. Each `test(name, fn)` gets a fresh in-memory `app`: state, settings with their defaults, storage, files, the database, events, and timers work as in DroidDeck. Host functions such as `app.net.request`, `app.packages.info` and `app.folders.pick` throw until the test assigns them. `assert` is Node's strict assert. `testing.deliver(name, payload)` calls event listeners as the host would, and `testing.log()` returns the log lines.

```ts
import * as main from "../src/main";

test("add counts", () => {
  main.add();
  assert.equal(app.state.get("count"), 1);
});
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
| `Text` | `text`, `style`, `color`, `maxLines` |
| `Button` | `text`, `onClick`, `enabled`, `style` (`primary`, `secondary`, `compact`, `text`), `icon` |
| `Chip` | `text`, `selected`, `tone` (`ok`, `busy`, `warn`), `onClick`, `enabled`: a filter tab with `onClick`, a status label without |
| `Icon` | `name`, `size`, `color`, `description` |
| `Image` | `src`, `size`, `scale`, `description` |
| `Tile` | `title`, `image` (tall), `wide`, `shape` (`capsule` or `wide`), `subtitle`, `badge`, `badgeTone`, `corner`, `onClick`: a cover card as in the library |
| `TextField` | `value` (binding), `label`, `placeholder`, `onChange`, `onSubmit`, `validate`, `keyboard`, `singleLine`, `enabled` |
| `Checkbox` | `checked` (binding), `label`, `onChange`, `enabled` |
| `Switch` | `checked` (binding), `label`, `summary`, `onChange`, `enabled` |
| `Slider` | `value` (binding), `label`, `min`, `max`, `steps`, `onChange`, `enabled` |
| `Dropdown` | `selected` (binding), `options`, `label`, `onChange`, `enabled` |
| `LazyColumn` | `items`, `key`, `spacing`, `item` (template), `empty` |
| `LazyGrid` | `items`, `key`, `spacing`, `minWidth`, `item` (template), `empty`: follows the library's tile size setting |
| `Group` | `title`, `detail`, `children`: a settings section |
| `Setting` | `title`, `summary`, `stacked`, `children` (its controls) |
| `Readiness` | `passing`, `total`, `open` (binding), `line`, `title`, `ready`, `children`: a checklist card that opens and closes |
| `Check` | `state` (`ok`, `busy`, or anything else for a warning), `title`, `detail`, `divider`, `children` (its buttons) |
| `Choice` | `label`, `status`, `selected`, `enabled`, `onClick`, `copy` (text a copy button puts on the clipboard) |
| `Spacer` | `size` |
| `Divider` | none |
| `Dialog` | `visible`, `title`, `text`, `confirm`, `dismiss` (`{ "text", "onClick" }`), `onDismiss`, `children` |
| `ProgressIndicator` | `progress`, `style` |

Every node also takes:

- `id`, which names it for tests;
- `visible`, `padding` (a number, or sides), `width` and `height` (`fill` or `wrap`), `weight`, and `align`.

An image source (`Image.src`, `Tile.image`, `Tile.wide`) is `@asset:path`, or an expression whose value is a package path, `file:path` for a file in the add-on's storage, or an `https` URL. A URL is shown only when the add-on holds the `network` permission and lists the host under `network.hosts`; every redirect is checked the same way.

### Values

- **Text properties** take plain text, `@locale:key`, or text with `${expression}` parts.
- **Other values** take a JSON literal, or a string that is an expression, such as `"state.count > 0"`.
- **Bindings** are paths under `state.` or `settings.` that the input reads and writes.
- **Expressions** are a small language, not JavaScript:
  - paths (`state.items[0].name`), literals, `+ - * / %`, comparisons, `&& || !`, and `a ? b : c`;
  - the functions `t(key, …)`, `len`, `empty`, `str`, `num`, `contains`, `lower`, `upper`, `round(x, digits)`, `join(list, separator)`, `min`, and `max`.
- **Roots** are `state`, `settings`, `params` (from `navigate` or `app.ui.open`), `item` and `index` inside a `LazyColumn` or `LazyGrid`, and `addon`.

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

An input's `onChange` and `onSubmit` add `value`, and a text field's also add `valid`. In TypeScript the event is `ActionEvent<{ id: number }>`.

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
| `background.service` | dangerous | working in the background with a notification |
| `web.view` | normal | web pages from the add-on or its hosts |
| `process.native` | privileged | native programs shipped in the package |

Capabilities beyond `app.notify`, `app.net`, `app.packages`, `app.downloads`, `app.folders`, and `app.library` arrive with the add-ons that need them. Their permissions are reserved now so manifests stay valid. A privileged permission also needs a package signed by a key that DroidDeck trusts as privileged.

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

## Editor support

Open the add-on folder in an editor that reads `tsconfig.json`, such as VS Code, for completion and type errors from `droiddeck.d.ts` and the generated declarations.

The manifest and storage schema validate through their `$schema` fields. For screens and translations, map the schemas in the editor's settings:

```json
{
  "json.schemas": [
    { "fileMatch": ["ui/*.json"], "url": "./.droiddeck/schemas/screen.schema.json" },
    { "fileMatch": ["locales/*.json"], "url": "./.droiddeck/schemas/locale.schema.json" }
  ]
}
```

The schemas help while editing. `dlc.py validate`, and DroidDeck itself, still check what the schemas cannot, such as missing locale keys, files the manifest names, and expressions.
