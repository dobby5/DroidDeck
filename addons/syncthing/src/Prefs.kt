import com.droiddeck.addon.app
import com.droiddeck.addon.randomToken

/** What the add-on keeps between starts: whether Syncthing is on and paused, and the web UI's password. */
object Prefs {
    fun enabled() = app.storage.get<Boolean>("enabled") == true
    fun setEnabled(on: Boolean) = app.storage.set("enabled", on)

    fun paused() = app.storage.get<Boolean>("paused") == true
    fun setPaused(on: Boolean) = app.storage.set("paused", on)

    /** Whether Syncthing's devices were paused for the user or the auto-pause and are still. */
    fun pauseApplied() = app.storage.get<Boolean>("pauseApplied") == true
    fun setPauseApplied(on: Boolean) = app.storage.set("pauseApplied", on)

    fun guiPassword(): String = app.storage.get<String>("guiPassword") ?: randomToken().also { app.storage.set("guiPassword", it) }
    fun clearIdentity() = app.storage.remove("guiPassword")

    fun background() = app.settings.get(Settings.run) == "background"
    fun wifiOnly() = app.settings.get(Settings.wifiOnly) == true
    fun pauseInGames() = app.settings.get(Settings.pauseInGames) == true
}
