// Syncthing: keeps folders in the launcher's storage in sync with the user's other devices.
import com.droiddeck.addon.ActionEvent
import com.droiddeck.addon.app
import com.droiddeck.addon.await
import com.droiddeck.addon.obj
import com.droiddeck.addon.promise
import kotlin.js.Promise

private var pending: Int? = null

/** Redraws at most every 150 ms: a running Syncthing reports every few seconds, and a pause changes several values. */
private fun draw() {
    if (pending != null) return
    pending = app.tasks.after(150) {
        pending = null
        render()
    }
}

private fun render() {
    app.state.update("sync" to View.main(), "advanced" to View.advanced())
    app.navigation.badge("sync", Sync.needsAttention)
    Service.refresh()
}

@JsExport
fun onLoad() {
    app.state.update("dialog" to "", "forget" to false, "enableOn" to false, "runningOn" to true, "share" to null)
    Sync.onChange = ::draw
    Sync.attach()
    render()
}

@JsExport
fun onUnload(): Promise<Any?> = promise {
    Sync.detach()
    null
}

external interface IdEvent : ActionEvent {
    val id: String
}

external interface IndexEvent : ActionEvent {
    val index: Int
}

/** The switch that turns Syncthing on. */
@JsExport
fun enable(e: ActionEvent) {
    app.state.set("enableOn", false)
    if (e.value == true) Sync.setEnabled(true)
    render()
}

/** The switch that shows Syncthing runs; turning it off asks first. */
@JsExport
fun running(e: ActionEvent) {
    app.state.set("runningOn", true)
    if (e.value == false) app.state.update("dialog" to "off", "forget" to false)
}

@JsExport
fun turnOff() {
    val forget = app.state.get<Boolean>("forget") == true
    closeDialog()
    Sync.setEnabled(false, forget)
}

@JsExport
fun closeDialog() {
    app.state.update("dialog" to "", "forget" to false, "share" to null)
}

@JsExport
fun retry() = Sync.restart()

@JsExport
fun pause() = Sync.setPaused(!Sync.userPaused)

@JsExport
fun webUi() {
    if (Sync.phase != Sync.Phase.RUNNING) {
        app.ui.toast(t(Strings.not_running))
        return
    }
    app.web.openLocal(Sync.paths.socket, mapOf("Authorization" to Sync.credential()), t(Strings.web_title), WebLock.script(t(Strings.web_path_locked)))
}

@JsExport
fun copyId() {
    Sync.snapshot?.let { app.ui.copy(it.myId) }
}

@JsExport
fun shareId() {
    Sync.snapshot?.let { app.ui.share(text = it.myId, title = t(Strings.device_id_title)) }
}

/** Picks a folder in the launcher's storage, then asks which devices get it. */
@JsExport
fun addFolder() = launch {
    val dir = app.folders.pick(t(Strings.add_folder), launcher = true, place = Sync.paths.folderRoot).await() ?: return@launch
    val devices = Sync.snapshot?.devices.orEmpty().map { obj("id" to it.id, "name" to it.name, "checked" to false) }
    app.state.update("dialog" to "share", "share" to obj("name" to dir.trimEnd('/').substringAfterLast('/'), "path" to dir, "devices" to devices))
}

@JsExport
fun toggleShare(e: IdEvent) {
    val share = app.state.get<dynamic>("share") ?: return
    for (d in records(share.devices)) {
        if (text(d, "id") == e.id) d.checked = !flag(d, "checked")
    }
    app.state.set("share", share)
}

@JsExport
fun addShared() = launch {
    val share = app.state.get<dynamic>("share") ?: return@launch
    closeDialog()
    val chosen = records(share.devices).filter { flag(it, "checked") }.map { text(it, "id") }
    if (!Sync.addFolder(text(share, "path"), text(share, "name"), chosen)) app.ui.toast(t(Strings.add_failed))
}

/** Accepts a folder another device offers, into a folder the user picks. */
@JsExport
fun accept(e: IndexEvent) = launch {
    val offer = Sync.snapshot?.pendingFolders?.getOrNull(e.index) ?: return@launch
    val dir = app.folders.pick(t(Strings.accept_title, offer.label), launcher = true, place = Sync.paths.folderRoot, name = offer.label).await()
        ?: return@launch
    if (!Sync.addFolder(dir, offer.label, listOf(offer.deviceId), offer.id)) app.ui.toast(t(Strings.add_failed))
}

@JsExport
fun removeFolder(e: IdEvent) = Sync.removeFolder(e.id)

@JsExport
fun repick() = Sync.restart()

@JsExport
fun regenerate() = Sync.regenerateApiKey()

@JsExport
fun reset() {
    closeDialog()
    Sync.reset()
}

@JsExport
fun shareLog() {
    if (!app.files.exists(Sync.LOG)) return
    app.ui.share(file = Sync.LOG, type = "text/plain", title = t(Strings.share_log_title))
}
