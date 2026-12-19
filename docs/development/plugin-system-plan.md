# DroidDeck plugin system

**Implementation plan and status.** The plan was written against `feature/emulators-roms` at `2934f5b96`, including the uncommitted local changes. In this plan, “latest changes” refers to the emulator and ROM features on that branch. All seven steps are implemented on `feature/plugin-system`. The [status](#status) section lists each step's commit, and every step ends with an **As built** note on where the code differs from the plan and why. The [follow-ups](#follow-ups) section lists the open work.

## Goals and scope

**All five plugins compile with DroidDeck as Kotlin modules and ship in the same APK.** Users can turn each plugin on or off under **Settings → Plugins** without rebuilding or restarting the app. The plugin manager is part of the core and remains accessible at all times. New plugins and code updates ship with an app build. Disabling a plugin stops its background work. The APK size stays the same. Decky for Steam remains independent. Loading plugins that are not part of the app build is out of scope.

| Plugin ID | Features | Behavior on first upgrade |
| --- | --- | --- |
| `emulators` | Emulators on the Desktop page, ROMs in the library, folders, cover art, installation, updates, and game launching | Enabled. Existing folders and favorites carry over. |
| `recomps` | Catalog, detection of installed ports, game data imports, downloads, and updates | Enabled. The `recomps` tab keeps its position. |
| `music` | Steam soundtracks, local music, collections, search, and playback | Enabled. The `soundtracks` tab keeps its visibility setting. |
| `syncthing` | Synchronization, devices and folders, web interface, and background service | Enabled. The service follows the existing `SyncPrefs.enabled` setting. |
| `example` | A small “Hello DroidDeck” page with a setting and a local counter | Disabled. Users can enable it in the plugin manager. |

**Hiding a tab and disabling a plugin are separate actions.** Users who hide the Music tab can still find Steam soundtracks under Games, as they do today. Disabling the Music plugin stops playback and removes music entries from both views. Collections, files, and the saved tab position remain intact. The same principle applies to the other plugins.

## Status

| Step | State | Commit |
| --- | --- | --- |
| 1. Baseline | Done, except the device test profile | `b5f7a88ba`, `9da81f273` |
| 2. Host and example plugin | Done | `87bdf8ae4` |
| 3. Shared functionality | Done | `ed9c6f647` |
| 4. Recomps | Done | `fdd68eddc` |
| 5. Emulators and ROMs | Done | `f52ec3d09` |
| 6. Music | Done | `15fa0628a` |
| 7. Syncthing | Done | `efc030968` |
| Upgrade and device tests | Open | — |

Every plugin is a module with its own descriptor, lifecycle, and strings. The feature code itself still lives in `:app` behind a bridge; see [Bridges](#bridges-between-app-and-the-plugin-modules).

## Architecture

The `:app` Android module hosts the plugins. It starts them, manages their state, and provides shared functionality. Dependencies flow in one direction.

```text
:app ──→ :plugin-api
  ├────→ :plugins:example   ──→ :plugin-api
  ├────→ :plugins:recomps   ──→ :plugin-api
  ├────→ :plugins:emulators ──→ :plugin-api
  ├────→ :plugins:music     ──→ :plugin-api
  └────→ :plugins:syncthing ──→ :plugin-api
```

In [settings.gradle](../../settings.gradle), include the new modules only in the existing `!xrCoreOnly` branch. Add direct project dependencies on the API and all five Android library modules to [app/build.gradle](../../app/build.gradle). Every module applies `gradle/droiddeck-module.gradle`. Plugins must never import `:app` or another plugin. During migration, a small adapter in `:app` can call the existing UI. Move shared Compose components into a UI library as needed. Keep `FrontEndActivity`, `FrontEndState`, `FrontEndActions`, and global store state internal to the app.

The build uses `nonTransitiveRClass`, so each module has its own `R` class. When a string moves into a plugin, `:app` refers to it as `com.droiddeck.plugins.<id>.R.string.<name>`. Assets of a library module are merged into the APK.

`:plugin-api` holds these types.

| Type | Responsibility |
| --- | --- |
| `PluginDescriptor` | Provides the ID, name, description, default state, tabs (`PluginTab`), further routes, an optional settings section (`PluginSettingsSection`), search entries (`PluginSearchEntry`), download origins, and a function that creates the plugin instance. The descriptor remains readable while the plugin is disabled. |
| `DroidDeckPlugin` | `register(host)` registers pages and actions. An optional `suspend fun stop()` stops ongoing work and releases resources. |
| `PluginHost` | Provides navigation, settings, downloads, events, work tickets, storage scoped to the plugin ID (`dataDir()`), a dedicated coroutine scope, `onStop` and `onCrash`. The registry automatically associates each registration with its plugin instance. |
| `PluginGate` | Reads and saves each plugin's on/off choice in the `plugins` preferences (`enabled.<id>`). Android components can read it before any UI or registry exists. |
| `PluginPhase`, `PluginStatus` | Off, Starting, Active, Stopping, and Error, with the error text and the labels of the work a turn-off is waiting for. |

### Registration and lifecycle

1. An explicit `BundledPlugins` list in `:app` passes the five descriptors to `PluginRegistry`. Reading the list must never start scans, services, or network requests. Building the app and plugins together checks the Kotlin interfaces at compile time.
2. On startup in the main process, the host checks IDs and reserved routes. Keep the existing process checks in [App.kt](../../app/src/main/java/com/droiddeck/launcher/App.kt). The registry must be ready before the app loads the tab layout or restores downloads.
3. For each plugin ID, the host stores the requested state separately from the plugin’s own data. It serializes state changes per plugin and exposes Off, Starting, Active, Stopping, and Error through `StateFlow`. All registered items become visible together once their keys pass validation. A new Activity binds to the same instance.
4. When a user disables a plugin, first save that choice and block new jobs. Let ongoing installations and noninterruptible copy operations finish. Keep mounts in use until the session ends. While waiting, show “Will turn off when finished” in the plugin manager. Pause interruptible work, stop services, unregister callbacks, remove registered items, and cancel the coroutine scope. Late results must never reactivate the old instance.
5. If disabling a plugin removes the current page, return to the plugin manager. Existing links, notifications, and download destinations should take users there and offer to enable the plugin. Android entry points must check the saved state even on a cold start. They may still record pending installation results.
6. If initialization fails, undo registrations and display the error with the plugin ID. Let users retry from the plugin manager. Provide a way to start the app with plugins disabled if startup fails. Bundled plugins share the app process, so a plugin crash can bring down the app.

**As built**

- The registry runs every state change of a plugin under that plugin's own mutex on `Dispatchers.Main.immediate`. Each start creates a new instance through `PluginHostImpl`, and `Live` holds a snapshot of the current registrations. A route counts as live only while its owner is active (`routeLive`).
- Before `register` runs, the registry writes a `starting.<id>` marker. If the app dies before the marker is cleared, the next launch leaves that plugin in Error (“crashed while starting”) until the user retries it. This is the way to start the app without a plugin whose start crashes. A crash later in a plugin's life is not traced back to that plugin.
- `PluginWork.begin(label)` hands out a ticket for work that must finish before the plugin can turn off. Its label appears in the plugin manager while the turn-off waits. A failed `stop()` leaves the plugin off and shows the error.
- `PluginHost.onCrash(cleanup)` lets a plugin end child processes before the app dies. `CrashHandler` runs these cleanups before Android's handler, and the host removes each one when its instance stops.
- When a plugin is off, a route it owns shows `PluginOffPage`. Links and notifications open the plugin manager with an offer to turn the plugin on (`PluginOffer`). If the open page belongs to a plugin that stops, the launcher switches to the plugin manager.

### Bridges between `:app` and the plugin modules

The feature code depends on the launcher's design system (colors, rows, dialogs, focus handling) and on state internal to the app: `FrontEndState`, `FrontEndActions`, `StoresState`, `DownloadQueue`, `LinuxRuntime`, and `SessionService`. Moving the code into the modules would have meant extracting a shared UI library and several new host interfaces first. Instead, each plugin module defines a `*Feature` interface for what it needs, and `:app` implements it.

| Plugin | Interface in the module | Implementation in `:app` |
| --- | --- | --- |
| `recomps` | `RecompsFeature` | `ports/RecompsBridge.kt` |
| `emulators` | `EmulatorsFeature` | `ui/EmulatorsBridge.kt` |
| `music` | `MusicFeature` | `playback/MusicBridge.kt` |
| `syncthing` | `SyncthingFeature` | `sync/SyncthingBridge.kt` |

`BundledPlugins` builds each descriptor from its bridge, for example `recompsDescriptor { RecompsBridge }`. The plugin decides when the feature runs, and its descriptor declares everything the host needs to know. Pages drawn by `:app` reach the launcher's state through `LocalPluginFrontEnd` (state, actions, and tab selection), and plugin settings reach the menu host through `LocalPluginMenuHost`. Dependencies still flow one way: no module imports `:app` or another plugin. Moving the feature code into the modules is the first [follow-up](#follow-ups).

### Host interfaces

Introduce each interface with the first plugin that needs it. For services, receivers, and providers, `:plugin-api` provides a shared way to check a plugin’s saved state. This check must work before the UI initializes so Android components can stay in their plugin modules without importing the host Activity.

| Area | Host changes | First consumers | As built |
| --- | --- | --- | --- |
| Navigation | `NavTabs`, `FrontEndRail`, `FrontEndScreen`, and `FrontEndContent` read pages, icons, badges, parent routes, and back destinations from the registry. Filter inactive entries only for display. Keep them in the saved layout even when users reorder tabs. | Example, Recomps, Music, Syncthing | Done. Descriptors declare tabs with a placement (`BAR`, `MORE`, `HIDDEN`) and the tab they follow (`after`). `navigation.page` takes a badge, a count, and `padded`. `navigation.detail` covers routes under a prefix, with a parent tab, a back destination, and `padded`. `navigation.intercept` handles an owned route before the host opens it, and `navigation.open` opens a route. A plugin route with no registered page or detail falls through to the core's drawing. |
| Settings | `SettingsIndex` and `FrontEndSetup` resolve sections using stable keys in place of `enum.ordinal`. Search and deep links use the same destinations. | Example, Emulators | Done. `SettingsSection` is keyed by string. Plugins add a section (`settings:<key>`, `droiddeck://settings/<key>`), host-drawn fields and toggles, and their own content. Search lists a plugin's entries, and core entries marked with its ID, only while the plugin is active. |
| Library and Desktop | `LibraryPage`, `ManageStores`, `StoreChips`, and `DesktopPage` receive entries with a key, source, platform, cover art, and an action to open the entry. Plugin-specific models such as `Library.Rom` stay in the plugin. | Emulators, Music | Not generalized. The library code in `:app` still builds ROM and soundtrack entries. It skips them, and the Emulators library tab, while the plugin is off. |
| Downloads and APKs | `DownloadQueue` continues to handle progress, pausing, and cancellation. A registered provider supplies the label, action, return destination, and optional resume behavior for each `origin`. Extract shared Android installation functions from `PortApk`. | Recomps, Emulators | Done. Descriptors declare origins, and `downloads.provider` registers a `DownloadProvider`. See step 4 for the queue gate. `ApkSessions` holds the shared installation functions. |
| Files and sessions | The file explorer and folder picker accept additional locations, file types, and access rules. The host validates and applies mounts and uses the same list to translate between guest and device paths. | Emulators, Music, Syncthing | Partly done. The folder picker is generic (`FolderRules`). ROM mounts, ROM providers, and explorer locations still live in core code, which checks `emulatorsEnabled` or `EmulatorsBridge.active`. |
| Events | Let plugins subscribe to app visibility changes, session events, and game launches. Each plugin manages its own services, including startup, shutdown, and status. | Music, Syncthing | `foreground` and `session` are `StateFlow`s. Syncthing uses `foreground`. Game launches are not part of the API because no plugin needs them yet. |

## The example plugin as the first functional test

The `plugins/example/` directory includes a build file, German and English resources, the implementation, a test, and a [README](../../plugins/example/README.md) with brief instructions for copying the plugin. The following example illustrates the API.

```kotlin
val ExampleDescriptor = PluginDescriptor(
    id = "example",
    title = R.string.example_title,
    description = R.string.example_description,
    enabledByDefault = false,
    tabs = listOf(PluginTab("hello", R.string.example_title, Icons.Filled.EmojiPeople, Placement.MORE)),
    search = listOf(PluginSearchEntry(R.string.example_name, listOf("hello", "example", "greeting"))),
    create = ::ExamplePlugin,
)

class ExamplePlugin : DroidDeckPlugin {
    override fun register(host: PluginHost) {
        val name = host.settings.text("name", default = "DroidDeck")
        val count = host.settings.integer("count", default = 0)
        host.settings.field("name", R.string.example_name, name)
        host.navigation.page("hello") { modifier ->
            Column(modifier) {
                Text(stringResource(R.string.example_greeting, name.value))
                Text(pluralStringResource(R.plurals.example_count, count.value, count.value))
                Button(onClick = { count.value += 1 }) { Text(stringResource(R.string.example_press)) }
            }
        }
    }
}
```

The host stores both values under the `example` plugin ID. To test it, enable the plugin, open **More → Hello DroidDeck**, increment the counter, and change the name. Disabling the plugin should remove its page and setting. Both values should survive reactivation and an app restart. Creating a copy should require only a new module with its own ID, Gradle setup, and an entry in `BundledPlugins`. If copying the plugin requires changes to navigation, the search index, or the Activity, the API needs more work.

**As built:** the tab moved from `navigation.page` into the descriptor. The host then knows the tab's place in the layout, and the tab keeps that place while the plugin is off. `page` gets the page's modifier for its root. `ExamplePluginTest` drives the plugin against a fake host, and the registry tests toggle it repeatedly.

## Migration in seven steps

Each step should build and pass its tests independently. Keep exactly one active entry point for each feature. Remove the direct integration in the same step that registers the plugin.

### 1. Establish a baseline

Save the local changes, including new files, then bring the branch up to date with `origin/main` before starting implementation. The local snapshot at `e7109334f` is 193 commits ahead of the branch base. It already includes navigation and Recomps changes, particularly download recovery in `SavedQueue` and handling of incomplete copies in `PortPartial`. Cover these changes in the baseline tests. Before the migration, create a test profile with manually reordered tabs, a hidden Music tab, favorite ROMs, a paused download, and synchronization configured.

**As built:** the emulator and ROM work, uncommitted files included, is one snapshot commit (`b5f7a88ba`) rebased onto `origin/main`. `9da81f273` removes a German string that the rebase duplicated. `backup/emulators-roms-wip` keeps the state from before the rebase. The device test profile has not been created yet; it belongs to the open upgrade test.

### 2. Deliver the host and the example plugin together

Start with just `:plugin-api`, the registry, the plugin manager, and `:plugins:example`. Each row in the manager shows the plugin name, description, a toggle, and the reason for any delay or error. Keep the four existing features working until each one moves into its own module. The first milestone is complete when users can toggle the example repeatedly without duplicate pages, lost values, or an app restart.

**As built:** the plugin manager is the Plugins section under Settings (`PluginsPage`). Each row also shows the plugin ID. `PluginRegistryTest` covers repeated toggling, values that survive a turn-off and a restart, and the crash marker.

### 3. Decouple shared functionality

- Extract the general-purpose folder picker from [SyncFolderPicker.kt](../../app/src/main/java/com/droiddeck/launcher/ui/SyncFolderPicker.kt). The caller supplies the initial path, visible locations, and rules for navigation and selection. Music retains access to its existing locations. Syncthing also checks paths with `SyncthingGuard` to keep its configuration directory protected.
- Move the cancellation, error reporting, and uninstallation functions that `AndroidEmulatorInstaller` and `EmulatorsMenu` use from [PortApk.kt](../../app/src/main/java/com/droiddeck/launcher/ports/PortApk.kt) into a shared service. Preserve each catalog’s checks for allowed packages and signatures.
- Keep the file explorer, file manager, EXE picker, general library layout, and new game language support through `DD_GAME_LANG` in the core. The Emulators plugin provides ROM shortcuts, ROM file detection, and the display order of console platforms.

**As built**

- [FolderPicker.kt](../../app/src/main/java/com/droiddeck/launcher/ui/FolderPicker.kt) takes `FolderRules`: the start folder, the locations, which folders can be browsed, and which can be picked.
- `SyncFolderPicker` adds the Syncthing folder and `SyncthingGuard`, and keeps its test tag and view key.
- `SoundtrackFolderPicker` allows the app's storage roots, and shows the Syncthing folder only when it exists, so Music does not depend on Syncthing.
- [ApkSessions.kt](../../app/src/main/java/com/droiddeck/launcher/update/ApkSessions.kt) holds the session results, the confirmation prompt, waiting, abandoning, failure text, launching, and uninstalling. `PortApk`, `PortsState`, `AndroidEmulatorInstaller`, and `EmulatorsMenu` use it. Each catalog keeps its own package and signature checks.

### 4. Migrate Recomps first

Move `ports/`, `PortsPage`, `PortsView`, the update badge, and `PortInstallReceiver` into `:plugins:recomps`. Call `PortsState.checkInBackground` only while the plugin is registered and active. In `StoresDownloads`, `DownloadModels`, and `SavedQueue`, replace direct references to Recomps with the registered download provider.

**Acceptance criteria**

- `recomps:<portId>` opens the correct port. Existing job IDs, `ports/delivered.json`, and copy records remain readable.
- While the plugin is disabled, the queue holds saved jobs and preserves them whenever it writes to disk. On activation, the queue restores each job at most once and respects any pause requested by the user.
- A copy counts as successful only after it finishes.

**As built**

- The module holds the descriptor (tab `recomps` in More after `stores`, download origin `recomps`), the plugin, and the strings. The plugin registers the page with its update badge and the download provider. It checks the catalogs whenever the launcher comes to the front.
- `ports/`, the page, and `PortInstallReceiver` stay in `:app` behind `RecompsBridge`. The receiver keeps its manifest entry and only records installation results. A session that finishes while the plugin is off is then not left pending.
- `DownloadQueue.enqueue` and `resume` refuse rows whose origin belongs to an inactive plugin. Turning a plugin off pauses its interruptible rows. It waits while a row runs a step that cannot stop (“an install or copy in Downloads”). Turning the plugin on again resumes the rows the host paused.
- `SavedQueue` stores each job's origin. Older rows take their origin from the ID prefix. While no provider exists for an origin, the queue holds the row and writes it back unchanged. `resumeHeld` restores it once the provider registers.
- `StoresDownloads` finds a row's label and destination through the provider. Without one, it uses the owner's entry route (`PluginRoutes.entry`). `DownloadEntry.verb` comes from the job kind, so the queue no longer has to know Recomps.

### 5. Bring emulators and ROMs together

Move `emulators/`, `EmulatorsMenu`, `EmulatorPage`, `EmulatorsUi`, `RomDetail`, ROM models, scanning, cover art, and the emulator-specific parts of `DesktopCatalog` into `:plugins:emulators`. The same plugin handles launches and updates for Android and container emulators. The host retains general desktop package installation.

- Preserve the existing keys `emulators`, `emu:<id>`, `rom:<emulatorId>:<romId>`, `app:rom:<romId>`, and `droiddeck://settings/emulators`. Match the specific `app:rom:` route before the general `app:` route. Keep the existing ROM ID calculation so favorites continue to work.
- Continue using `romFolders` with `romsDir` as a fallback. [SessionService.kt](../../app/src/main/java/com/droiddeck/launcher/session/SessionService.kt), `AddedGames`, and `EpicClientLibrary` share the same mappings for `/root/ROMs` and `/mnt/roms/…`. A running session keeps the paths it received at startup.
- Declare both ROM providers and the installation receiver in the module manifest. Preserve the existing authorities `${applicationId}.roms` and `${applicationId}.romdocuments` and the existing installation action. While the plugin is disabled, the providers must neither list folders nor open files. Keep the existing Android component names so saved references still work.
- Move `android-emulators.json`, `desktop-emulators.json`, `switch-titles.tsv.gz`, and the license files together. Check all path references in tests, `tools/switch-titles`, and the index and release workflows. The final APK must contain exactly one copy of each file.

**Acceptance criteria**

- Users can launch the same ROM from both the library and the Desktop page. Android installation and cancellation work with Recomps disabled.
- Disabling Emulators stops ROM scans, new ROM mounts, and emulator updates. The Desktop page, EXE picker, and regular games remain usable.

**As built**

- The module holds the descriptor, the plugin, the strings, and the assets.
  - Routes: `emu:`, `rom:`, and `app:rom:`.
  - The `emulators` settings section and three search entries.
  - Download origin `emulators`.
  - The assets moved to `plugins/emulators/src/main/assets/`, and `release.yml`, `switch-titles.yml`, and `tools/switch-titles/build_index.py` use the new path. Gradle merges them into the APK once.
- The plugin registers the `emu:` and `rom:` detail pages under the Desktop tab, unpadded, with back from a ROM to its emulator. It also registers the settings content and the download provider.
- The code stays in `:app` behind `EmulatorsBridge`, so the providers and the receiver keep their manifest entries, names, and authorities in `:app`.
- While the plugin is off:
  - `RomDocumentProvider` lists no roots, and `RomFileProvider` returns empty results and opens no files.
  - `SessionService` adds no ROM mounts, and `AddedGames` and `EpicClientLibrary` no longer translate paths under the ROM folders.
  - The library and the Desktop page drop emulators and ROMs, and library scans, cover art fetches, and emulator update checks do not run.
  - The explorer and file manager hide the ROM locations.
- The Desktop page, the EXE picker, and other games do not depend on the plugin.

### 6. Extract Music from the library and Activity

Move `playback/`, `AddedSoundtracks`, the `Soundtrack*` classes from the frontend and UI, Media3 dependencies, and `SoundtrackService` into `:plugins:music`. The host provides Steam library data and the game launch event. The plugin manages tracks, collections, the search index, deletions, and the option to keep playing music during games. Preserve the existing safeguards against late scan results.

**Acceptance criteria**

- The routes `soundtracks`, `sound:<id>`, and `droiddeck://soundtrack/<id>` work as before. Preserve `added-soundtracks.json`, `soundtrack-collections.json`, and `soundtrack_settings`.
- Users can add music folders with Syncthing disabled.
- Disabling Music releases the player, controller, and MediaSession and dismisses the notification. The exported service must keep playback off even when it receives external requests.

**As built**

- The module holds the descriptor (tab `soundtracks` in More after `recomps`, routes `sound:`), the plugin, `SoundtrackIcon`, and the strings.
- The plugin registers no page: the soundtrack tab is still drawn by the library, and the route falls through to the core. The library code, `playback/`, Media3, and `SoundtrackService` stay in `:app` behind `MusicBridge`.
- Turning Music off calls `SoundtrackController.shutDown`. It stops playback, clears the queue, releases the controller, and stops the service, which removes the notification. `SoundtrackService.onGetSession` returns no session while the plugin is off, so external controllers cannot start playback.
- While the plugin is off, the launcher shows no soundtracks and does not scan for them. Turning it on scans again.

### 7. Extract Syncthing and support a clean shutdown

Move `sync/`, `SyncTabPage`, `SyncPanel`, `SyncAdvancedPage`, the web Activity, and the service into `:plugins:syncthing`. Replace the direct call to `Syncthing.init` in `App.kt` with a lifecycle that supports repeated starts and stops. The app manages the global crash handler. Syncthing registers a cleanup action that it can unregister later. Shutdown must unregister network and Activity callbacks and fully stop timers, the proxy, workers, and the child process.

The plugin toggle controls availability. `SyncPrefs.enabled` determines whether synchronization should run when the plugin is active. Preserve the existing rules for runtime readiness, background mode, Wi-Fi, and pausing during games. Initially, keep the existing process for packaging the native `libsyncthingnative.so` in the APK through [build_local.sh](../../tools/build_local.sh) and the [build workflow](../../.github/workflows/build.yml).

**Acceptance criteria**

- Verify that disabling the plugin stops both the service and the native process. A later service restart must leave the plugin disabled. If shutdown fails, the error remains visible.
- Preserve the device identity, folders, `filesDir/syncthing`, password, and pause state. Re-enabling the plugin honors the previous configuration.
- The `sync` tab and the `setup:sync` notification destination remain valid.

**As built**

- The module holds the descriptor (tab `sync` in More after `storage`, route `setup:sync`), the plugin, and the strings.
- The plugin registers:
  - the page with the attention badge;
  - an intercept that opens the tab for the notification's `setup:sync`;
  - a crash cleanup that ends the native process;
  - a forwarder from the launcher's visibility to `Syncthing.foreground`.
- `Syncthing.init` is gone. `attach` starts following the run mode and Wi-Fi.
  - The plugin's `foreground` event replaces Syncthing's own Activity callbacks.
  - `PluginHost.onCrash` replaces its own crash handler.
- Turning the plugin off:
  - `detach` unregisters the network callback, stops the service, and stops the process.
  - `awaitStopped` waits on an IO thread until the worker has run the shutdown.
  - If the process is still running, the plugin shows “Syncthing did not exit” as its error.
  - The identity, folders, settings, and pause state stay on disk.
- `SyncthingService` stops at once while Syncthing is not attached. A sticky restart while the plugin is off starts nothing, and neither does one after the plugin crashed during its start.
- The Syncthing code and its pages stay in `:app` behind `SyncthingBridge`. The native library is packaged as before.

## Testing and release plan

| Test | Success criteria |
| --- | --- |
| Registry with all 32 combinations of plugin toggles | Only active plugins contribute actions and pages. The host creates no instances of disabled plugins. Settings, Games, and Desktop remain accessible. |
| Duplicate ID, route conflict, or failure in `register` or `stop` | The affected plugin displays the error. Other plugins remain usable. No partially registered page appears. |
| Rapid toggling, Activity recreation, and process restart | Each active plugin has exactly one instance. Late callbacks leave the new instance untouched. Links, receivers, and services cannot start new work for a disabled plugin. |
| Upgrade using the test profile from step 1 | Tab order, favorites, file paths, downloads, collections, and sync identity survive disabling and re-enabling the plugins. |
| Device testing | Disable each plugin separately during music playback, active synchronization, APK installation, and a ROM session. The UI shows “Off” only after all work stops. Check focus, back navigation, and notifications. |
| APK and module boundaries | All five modules are present. Manifest entries and native files appear only once. No plugin depends on `:app` or another plugin. |

Move existing tests with the code they cover. These include `NavTabsTest`, `SettingsMapTest`, `LibraryEntriesTest`, `LibraryHiddenTest`, `ExplorerListingTest`, `PortsTest`, the download tests, `DesktopCatalogTest`, `CoverArtNintendoTest`, the tests under `emulators/` and `sync/`, and all `Soundtrack*Test` classes. At each step, run only the affected test classes and the new contract tests. Add the Gradle test task for each new module to CI.

The current [SettingsMapTest](../../app/src/test/java/com/droiddeck/launcher/ui/SettingsMapTest.kt) reads resources only from `:app`. Generate the documentation from a fixed catalog of all bundled production plugins and their module resources. At runtime, search should reflect the current plugin state. Regenerate the [settings map](../settings-map.md) after changing the index.

```sh
./gradlew -PskipRust=true :app:testDebugUnitTest --tests '*Plugin*Test' --tests '*NavTabs*' --tests '*SavedQueuePluginTest'
./gradlew -PskipRust=true :plugins:example:testDebugUnitTest
./gradlew -PskipRust=true :app:testDebugUnitTest --tests '*NavTabsTest' --tests '*LibraryEntriesTest'
UPDATE_SETTINGS_MAP=1 ./gradlew -PskipRust=true :app:testDebugUnitTest --tests '*SettingsMapTest*'
./gradlew -PskipRust=true :app:testDebugUnitTest --tests '*PreviewRenderTest'
python3 -m unittest discover -s tools/tests -p 'test_emulators*.py'
python3 -m unittest discover -s tools/tests -p 'test_game_locale*.py'
```

Check the plugin manager and the example page in handheld, portrait, and 21:9 layouts. Use `tools/quick_deploy.sh` and `tools/droiddeckctl input gamepad` for device testing. Run `./gradlew :app:lintVitalRelease` before opening a PR that changes resources and `tools/pre_pr.sh` before pushing.

**As built**

- `PluginRegistryTest` covers:
  - all 32 combinations of five plugins;
  - duplicate IDs, taken routes, and download origins;
  - a failed `register` or `stop`, and rapid toggling;
  - values that survive a turn-off and a restart, and the crash marker;
  - a disabled default that never creates an instance, and tabs that keep their place;
  - downloads that pause and wait, and providers for undeclared origins.
- `PluginRoutesTest` covers route conflicts between plugins and with core routes. `SavedQueuePluginTest` covers held and restored jobs, and `ExamplePluginTest` drives the example against a fake host.
- `BundledPluginsTest` checks that the real catalog is valid and in order. It also starts each bundled plugin against a fake feature and checks its routes, pages, badges, settings, providers, and turn-off. This includes a Syncthing process that does not exit.
- The tests of code that stayed in `:app` stay there. `SettingsMapTest` reads every plugin module's resources and `R` class, and takes plugin tab titles from the bundled catalog.
- `PreviewRenderTest` has `plugin-manager`, `plugin-example`, and `plugin-emulators-settings` cases in all three sizes.
- CI runs `testReleaseUnitTest` for every module and uploads the results of `plugin-api` and `plugins/*`. `tools/pre_pr.sh` maps changed files under `plugins/<id>/` to that module.
- No plugin module imports `:app` or another plugin, and each one depends only on `:plugin-api`.
- Some tests fail on a Windows host because they need symbolic links or `/` paths: `PortsTest`, one test each in `SyncthingGuardTest` and `SyncthingConfigTest`, three in `SoundtrackOrderTest`, `DesktopRemovalTest`, and the `recomps-port-*` and `recomps-sa2-*` preview cases. The `frozen-tab` preview case already fails at `9da81f273`, before any plugin work.

**Release criteria**

Release once the upgrade test passes and the app works with all plugins disabled. Preserve existing storage files and keys so any individual migration step can be rolled back without converting data.

## Follow-ups

1. **Move the feature code into the modules.** First extract a UI library with the launcher's colors, rows, dialogs, and focus helpers. Then move `ports/`, `emulators/`, `playback/`, and `sync/` behind the `*Feature` interfaces, step by step, together with their tests, Android components, and manifest entries.
2. **Files and sessions interface.** ROM mounts, the ROM providers, and the explorer's ROM locations should come from the Emulators plugin through a host interface instead of core checks of `emulatorsEnabled`.
3. **Library and Desktop entries.** Give the library and the Desktop page entries from plugins, so ROMs and soundtracks no longer need special cases in `LibraryPage`, `ManageStores`, and `FrontEndActivity`.
4. **Translations.** The plugin descriptions exist in English and German only. So do the emulator strings, which the snapshot added in those two languages.
5. **Rows paused by a turn-off across a restart.** The queue remembers in memory which rows it paused when a plugin turned off. After a process restart, those rows come back paused, like a pause by the user.
6. **Game launch events.** Add them to `PluginEvents` once a plugin needs them, together with a single launch point in the host that emits them.
7. **Crashes after start.** Only a crash during a plugin's start turns that plugin off on the next launch. If later crashes need the same protection, the host needs a way to trace them back to a plugin.
8. **Upgrade and device tests.** Create the test profile from step 1 and run the upgrade and device rows of the test table on hardware.
