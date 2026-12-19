# Example plugin

The smallest working DroidDeck plugin: a page under **More → Hello DroidDeck** that greets a configurable name and
counts button presses, and a **Name to greet** setting under **Settings → Plugins**. It is off by default; turn it on in
the plugin manager.

## Copying it

1. Copy this directory to `plugins/<your-id>/` and change `namespace` in `build.gradle` to
   `com.droiddeck.plugins.<your_id>`.
2. Rename the package, give the descriptor a new `id`, and give every tab and route a name nothing else uses. The host
   refuses a plugin whose ID or routes are taken and shows why in the plugin manager.
3. Add `':plugins:<your-id>'` to the `include` line in `settings.gradle`, `implementation project(':plugins:<your-id>')`
   to `app/build.gradle`, and the descriptor to `BundledPlugins` in `:app`.

Nothing else in the app needs to change: tabs, settings, search and the plugin manager read the descriptor. If a copy
needs more than these three steps, the plugin API is missing something.

## What the host provides

- `register(host)` runs on the main thread each time the plugin turns on. Everything it registers belongs to that one
  instance and disappears when the plugin turns off.
- `host.settings` stores values under the plugin's ID; they survive turning the plugin off and restarting the app.
- `host.scope` is cancelled when the plugin stops, and `host.work.begin(...)` holds a turn-off until the job ends.
- Services, receivers and providers check `PluginGate.enabled(context, id, default)` before they start work.

Run its test with `./gradlew -PskipRust=true :plugins:example:testDebugUnitTest`.
