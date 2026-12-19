# DroidDeck plugin system

**Implementation plan** based on `feature/emulators-roms` at `2934f5b96`, including the uncommitted local changes. In this plan, “latest changes” refers to the emulator and ROM features on this branch.

## Goals and scope

**All five plugins compile with DroidDeck as Kotlin modules and ship in the same APK.** Users can turn each plugin on or off under **Settings → Plugins** without rebuilding or restarting the app. The plugin manager is part of the core and remains accessible at all times. New plugins and code updates ship with an app build. Disabling a plugin stops its background work. The APK size stays the same. Decky for Steam remains independent.

| Plugin ID | Features | Behavior on first upgrade |
| --- | --- | --- |
| `emulators` | Emulators on the Desktop page, ROMs in the library, folders, cover art, installation, updates, and game launching | Enabled. Existing folders and favorites carry over. |
| `recomps` | Catalog, detection of installed ports, game data imports, downloads, and updates | Enabled. The `recomps` tab keeps its position. |
| `music` | Steam soundtracks, local music, collections, search, and playback | Enabled. The `soundtracks` tab keeps its visibility setting. |
| `syncthing` | Synchronization, devices and folders, web interface, and background service | Enabled. The service follows the existing `SyncPrefs.enabled` setting. |
| `example` | A small “Hello DroidDeck” page with a setting and a local counter | Disabled. Users can enable it in the plugin manager. |

**Hiding a tab and disabling a plugin are separate actions.** Users who hide the Music tab can still find Steam soundtracks under Games, as they do today. Disabling the Music plugin stops playback and removes music entries from both views. Collections, files, and the saved tab position remain intact. The same principle applies to the other plugins.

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

In [settings.gradle](../../settings.gradle), include the new modules only in the existing `!xrCoreOnly` branch. Add direct project dependencies on the API and all five Android library modules to [app/build.gradle](../../app/build.gradle). Plugins must never import `:app` or another plugin. During migration, a small adapter in `:app` can call the existing UI. Move shared Compose components into a UI library as needed. Keep `FrontEndActivity`, `FrontEndState`, `FrontEndActions`, and global store state internal to the app.

Start with three types in `:plugin-api`.

| Type | Responsibility |
| --- | --- |
| `PluginDescriptor` | Provides the ID, name, description, default state, existing routes, and a function that creates the plugin instance. The descriptor remains readable while the plugin is disabled. |
| `DroidDeckPlugin` | `register(host)` registers pages and actions. An optional `suspend fun stop()` stops ongoing work and releases resources. |
| `PluginHost` | Provides navigation, settings, storage scoped to the plugin ID, and a dedicated coroutine scope. The registry automatically associates each registration with its plugin instance. |

### Registration and lifecycle

1. An explicit `BundledPlugins` list in `:app` passes the five descriptors to `PluginRegistry`. Reading the list must never start scans, services, or network requests. Building the app and plugins together checks the Kotlin interfaces at compile time.
2. On startup in the main process, the host checks IDs and reserved routes. Keep the existing process checks in [App.kt](../../app/src/main/java/com/droiddeck/launcher/App.kt). The registry must be ready before the app loads the tab layout or restores downloads.
3. For each plugin ID, the host stores the requested state separately from the plugin’s own data. It serializes state changes per plugin and exposes Off, Starting, Active, Stopping, and Error through `StateFlow`. All registered items become visible together once their keys pass validation. A new Activity binds to the same instance.
4. When a user disables a plugin, first save that choice and block new jobs. Let ongoing installations and noninterruptible copy operations finish. Keep mounts in use until the session ends. While waiting, show “Will turn off when finished” in the plugin manager. Pause interruptible work, stop services, unregister callbacks, remove registered items, and cancel the coroutine scope. Late results must never reactivate the old instance.
5. If disabling a plugin removes the current page, return to the plugin manager. Existing links, notifications, and download destinations should take users there and offer to enable the plugin. Android entry points must check the saved state even on a cold start. They may still record pending installation results.
6. If initialization fails, undo registrations and display the error with the plugin ID. Let users retry from the plugin manager. Provide a way to start the app with plugins disabled if startup fails. Bundled plugins share the app process, so a plugin crash can bring down the app.

### Host interfaces

Introduce each interface with the first plugin that needs it. For services, receivers, and providers, `:plugin-api` provides a shared way to check a plugin’s saved state. This check must work before the UI initializes so Android components can stay in their plugin modules without importing the host Activity.

| Area | Host changes | First consumers |
| --- | --- | --- |
| Navigation | `NavTabs`, `FrontEndRail`, `FrontEndScreen`, and `FrontEndContent` read pages, icons, badges, parent routes, and back destinations from the registry. Filter inactive entries only for display. Keep them in the saved layout even when users reorder tabs. | Example, Recomps, Music, Syncthing |
| Settings | `SettingsIndex` and `FrontEndSetup` resolve sections using stable keys in place of `enum.ordinal`. Search and deep links use the same destinations. | Example, Emulators |
| Library and Desktop | `LibraryPage`, `ManageStores`, `StoreChips`, and `DesktopPage` receive entries with a key, source, platform, cover art, and an action to open the entry. Plugin-specific models such as `Library.Rom` stay in the plugin. | Emulators, Music |
| Downloads and APKs | `DownloadQueue` continues to handle progress, pausing, and cancellation. A registered provider supplies the label, action, return destination, and optional resume behavior for each `origin`. Extract shared Android installation functions from `PortApk`. | Recomps, Emulators |
| Files and sessions | The file explorer and folder picker accept additional locations, file types, and access rules. The host validates and applies mounts and uses the same list to translate between guest and device paths. | Emulators, Music, Syncthing |
| Events | Let plugins subscribe to app visibility changes, session events, and game launches. Each plugin manages its own services, including startup, shutdown, and status. | Music, Syncthing |

## The example plugin as the first functional test

The planned `plugins/example/` directory includes a build file, German and English resources, the implementation, a test, and brief instructions for copying the plugin. The following example illustrates the proposed API.

```kotlin
val example = PluginDescriptor(
    id = "example",
    title = R.string.example_title,
    description = R.string.example_description,
    enabledByDefault = false,
    create = ::ExamplePlugin
)

class ExamplePlugin : DroidDeckPlugin {
    override fun register(host: PluginHost) {
        val name = host.settings.text("name", default = "DroidDeck")
        val count = host.settings.integer("count", default = 0)
        host.settings.field("name", R.string.example_name, name)
        host.navigation.page("hello", R.string.example_title, placement = Placement.MORE) {
            Text(stringResource(R.string.example_greeting, name.value))
            Button(onClick = { count.value += 1 }) {
                Text(stringResource(R.string.example_count, count.value))
            }
        }
    }
}
```

The host stores both values under the `example` plugin ID. To test it, enable the plugin, open **More → Hello DroidDeck**, increment the counter, and change the name. Disabling the plugin should remove its page and setting. Both values should survive reactivation and an app restart. Creating a copy should require only a new module with its own ID, Gradle setup, and an entry in `BundledPlugins`. If copying the plugin requires changes to navigation, the search index, or the Activity, the API needs more work.

## Migration in seven steps

Each step should build and pass its tests independently. Keep exactly one active entry point for each feature. Remove the direct integration in the same step that registers the plugin.

### 1. Establish a baseline

Save the local changes, including new files, then bring the branch up to date with `origin/main` before starting implementation. The local snapshot at `e7109334f` is 193 commits ahead of the branch base. It already includes navigation and Recomps changes, particularly download recovery in `SavedQueue` and handling of incomplete copies in `PortPartial`. Cover these changes in the baseline tests. Before the migration, create a test profile with manually reordered tabs, a hidden Music tab, favorite ROMs, a paused download, and synchronization configured.

### 2. Deliver the host and the example plugin together

Start with just `:plugin-api`, the registry, the plugin manager, and `:plugins:example`. Each row in the manager shows the plugin name, description, a toggle, and the reason for any delay or error. Keep the four existing features working until each one moves into its own module. The first milestone is complete when users can toggle the example repeatedly without duplicate pages, lost values, or an app restart.

### 3. Decouple shared functionality

- Extract the general-purpose folder picker from [SyncFolderPicker.kt](../../app/src/main/java/com/droiddeck/launcher/ui/SyncFolderPicker.kt). The caller supplies the initial path, visible locations, and rules for navigation and selection. Music retains access to its existing locations. Syncthing also checks paths with `SyncthingGuard` to keep its configuration directory protected.
- Move the cancellation, error reporting, and uninstallation functions that `AndroidEmulatorInstaller` and `EmulatorsMenu` use from [PortApk.kt](../../app/src/main/java/com/droiddeck/launcher/ports/PortApk.kt) into a shared service. Preserve each catalog’s checks for allowed packages and signatures.
- Keep the file explorer, file manager, EXE picker, general library layout, and new game language support through `DD_GAME_LANG` in the core. The Emulators plugin provides ROM shortcuts, ROM file detection, and the display order of console platforms.

### 4. Migrate Recomps first

Move `ports/`, `PortsPage`, `PortsView`, the update badge, and `PortInstallReceiver` into `:plugins:recomps`. Call `PortsState.checkInBackground` only while the plugin is registered and active. In `StoresDownloads`, `DownloadModels`, and `SavedQueue`, replace direct references to Recomps with the registered download provider.

**Acceptance criteria**

- `recomps:<portId>` opens the correct port. Existing job IDs, `ports/delivered.json`, and copy records remain readable.
- While the plugin is disabled, the queue holds saved jobs and preserves them whenever it writes to disk. On activation, the queue restores each job at most once and respects any pause requested by the user.
- A copy counts as successful only after it finishes.

### 5. Bring emulators and ROMs together

Move `emulators/`, `EmulatorsMenu`, `EmulatorPage`, `EmulatorsUi`, `RomDetail`, ROM models, scanning, cover art, and the emulator-specific parts of `DesktopCatalog` into `:plugins:emulators`. The same plugin handles launches and updates for Android and container emulators. The host retains general desktop package installation.

- Preserve the existing keys `emulators`, `emu:<id>`, `rom:<emulatorId>:<romId>`, `app:rom:<romId>`, and `droiddeck://settings/emulators`. Match the specific `app:rom:` route before the general `app:` route. Keep the existing ROM ID calculation so favorites continue to work.
- Continue using `romFolders` with `romsDir` as a fallback. [SessionService.kt](../../app/src/main/java/com/droiddeck/launcher/session/SessionService.kt), `AddedGames`, and `EpicClientLibrary` share the same mappings for `/root/ROMs` and `/mnt/roms/…`. A running session keeps the paths it received at startup.
- Declare both ROM providers and the installation receiver in the module manifest. Preserve the existing authorities `${applicationId}.roms` and `${applicationId}.romdocuments` and the existing installation action. While the plugin is disabled, the providers must neither list folders nor open files. Keep the existing Android component names so saved references still work.
- Move `android-emulators.json`, `desktop-emulators.json`, `switch-titles.tsv.gz`, and the license files together. Check all path references in tests, `tools/switch-titles`, and the index and release workflows. The final APK must contain exactly one copy of each file.

**Acceptance criteria**

- Users can launch the same ROM from both the library and the Desktop page. Android installation and cancellation work with Recomps disabled.
- Disabling Emulators stops ROM scans, new ROM mounts, and emulator updates. The Desktop page, EXE picker, and regular games remain usable.

### 6. Extract Music from the library and Activity

Move `playback/`, `AddedSoundtracks`, the `Soundtrack*` classes from the frontend and UI, Media3 dependencies, and `SoundtrackService` into `:plugins:music`. The host provides Steam library data and the game launch event. The plugin manages tracks, collections, the search index, deletions, and the option to keep playing music during games. Preserve the existing safeguards against late scan results.

**Acceptance criteria**

- The routes `soundtracks`, `sound:<id>`, and `droiddeck://soundtrack/<id>` work as before. Preserve `added-soundtracks.json`, `soundtrack-collections.json`, and `soundtrack_settings`.
- Users can add music folders with Syncthing disabled.
- Disabling Music releases the player, controller, and MediaSession and dismisses the notification. The exported service must keep playback off even when it receives external requests.

### 7. Extract Syncthing and support a clean shutdown

Move `sync/`, `SyncTabPage`, `SyncPanel`, `SyncAdvancedPage`, the web Activity, and the service into `:plugins:syncthing`. Replace the direct call to `Syncthing.init` in `App.kt` with a lifecycle that supports repeated starts and stops. The app manages the global crash handler. Syncthing registers a cleanup action that it can unregister later. Shutdown must unregister network and Activity callbacks and fully stop timers, the proxy, workers, and the child process.

The plugin toggle controls availability. `SyncPrefs.enabled` determines whether synchronization should run when the plugin is active. Preserve the existing rules for runtime readiness, background mode, Wi-Fi, and pausing during games. Initially, keep the existing process for packaging the native `libsyncthingnative.so` in the APK through [build_local.sh](../../tools/build_local.sh) and the [build workflow](../../.github/workflows/build.yml).

**Acceptance criteria**

- Verify that disabling the plugin stops both the service and the native process. A later service restart must leave the plugin disabled. If shutdown fails, the error remains visible.
- Preserve the device identity, folders, `filesDir/syncthing`, password, and pause state. Re-enabling the plugin honors the previous configuration.
- The `sync` tab and the `setup:sync` notification destination remain valid.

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
./gradlew -PskipRust=true :app:testDebugUnitTest --tests '*NavTabsTest' --tests '*LibraryEntriesTest'
UPDATE_SETTINGS_MAP=1 ./gradlew -PskipRust=true :app:testDebugUnitTest --tests '*SettingsMapTest*'
./gradlew -PskipRust=true :app:testDebugUnitTest --tests '*PreviewRenderTest'
python3 -m unittest discover -s tools/tests -p 'test_emulators*.py'
python3 -m unittest discover -s tools/tests -p 'test_game_locale*.py'
```

Check the plugin manager and the example page in handheld, portrait, and 21:9 layouts. Use `tools/quick_deploy.sh` and `tools/droiddeckctl input gamepad` for device testing. Run `./gradlew :app:lintVitalRelease` before opening a PR that changes resources and `tools/pre_pr.sh` before pushing.

**Release criteria**

Release once the upgrade test passes and the app works with all plugins disabled. Preserve existing storage files and keys so any individual migration step can be rolled back without converting data.
