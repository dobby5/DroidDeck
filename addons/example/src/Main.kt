// Hello DroidDeck: a page that greets you, counts presses and keeps notes.
import com.droiddeck.addon.ActionEvent
import com.droiddeck.addon.app

@JsExport
fun onInstall() {
    app.log.info("installed")
}

@JsExport
fun onUpdate(previous: String) {
    app.log.info("updated from $previous")
}

@JsExport
fun onLoad() {
    app.state.update("count" to count(), "notes" to Notes.all(), "draft" to "")
}

@JsExport
fun onEnable() {
    app.log.info("greeting ${app.settings.get(Settings.name)}")
}

@JsExport
fun onDisable() {
    app.log.info("turned off")
}

@JsExport
fun onUninstall() {
    app.log.info("uninstalling")
}

@JsExport
fun opened() {
    app.state.set("notes", Notes.all())
}

@JsExport
fun press() {
    val next = count() + 1
    app.storage.set("count", next)
    app.state.set("count", next)
    if (next % 10 == 0 && app.permissions.has("notifications")) {
        app.notify.show(id = "milestone", title = app.locale.get(Strings.title), text = app.locale.get(Strings.count, next))
    }
}

@JsExport
fun reset() {
    app.storage.set("count", 0)
    app.state.set("count", 0)
}

@JsExport
fun addNote() {
    val text = app.state.get<String>("draft")
    if (text.isNullOrBlank()) return
    Notes.add(text)
    app.state.update("draft" to "", "notes" to Notes.all())
}

/** What the note screen's actions pass. */
external interface NoteAction : ActionEvent {
    val id: Int
}

@JsExport
fun openNote(e: NoteAction) {
    app.state.set("note", Notes.get(e.id))
}

@JsExport
fun deleteNote(e: NoteAction) {
    Notes.remove(e.id)
    app.state.set("notes", Notes.all())
}

private fun count(): Int = app.storage.get<Int>("count") ?: 0
