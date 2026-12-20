// Recomps: Android ports of PC games from the Recompa and Decomp Buddy catalogs, set up with the player's own game files.
import com.droiddeck.addon.ActionEvent
import com.droiddeck.addon.GameAction
import com.droiddeck.addon.GamePage
import com.droiddeck.addon.app

private val list = ListState()
private var shown: String? = null
private var pending: Int? = null

/** Redraws at most every 150 ms: download rows report many times a second. */
private fun draw() {
    if (pending != null) return
    pending = app.tasks.after(150) {
        pending = null
        render()
    }
}

private fun render() {
    State.withJobs {
        app.state.set("list", View.list(list))
        val id = shown
        if (id != null) app.state.set("port", View.detail(id))
    }
    app.navigation.badge("recomps", State.updates().size)
}

@JsExport
fun onLoad() {
    State.onChange(::draw)
    View.onRedraw(::draw)
    app.state.update("query" to "", "filter" to "all", "sort" to "suggested", "detailsOpen" to true, "list" to View.list(list), "port" to null)
    app.events.on("app.foreground") { on ->
        if (on != true) return@on
        State.resumeWaiting()
        View.forgetDisk()
        launch { State.refreshInstalled() }
        State.checkInBackground()
        draw()
    }
    app.events.on("downloads.changed") { s ->
        val state = if (s != null) stringOrNull(s.state) else null
        if (state == "installed" || state == "failed" || state == "cancelled") View.forgetDisk()
        draw()
    }
    launch {
        State.refresh(false, true)
        State.resumeStoreJobs()
        render()
    }
}

external interface Opened : ActionEvent {
    val only: Array<String>?
    val title: String?
}

/** The list opens: from its tab, or from a game's page with that game's ports. */
@JsExport
fun opened(e: Opened) {
    val only = e.only
    list.only = if (only != null && only.isNotEmpty()) Only(e.title ?: "", only.toList()) else null
    if (!State.loaded) launch { State.refresh() }
    app.library.refresh()
    render()
}

@JsExport
fun changed() {
    list.query = app.state.get<String>("query") ?: ""
    list.sort = Sort.of(app.state.get<String>("sort"))
    render()
}

external interface Filtered : ActionEvent {
    val f: String
}

@JsExport
fun filter(e: Filtered) {
    val f = Filter.of(e.f)
    if (f == Filter.ALL) list.only = null
    list.filter = f
    app.state.set("filter", f.wire)
    render()
}

/** An action that names a port, or one of the page's buttons by its action ID. */
external interface Picked : ActionEvent {
    val id: String
}

@JsExport
fun openPort(e: Picked) {
    app.ui.open(Screens.port, "id" to e.id)
}

@JsExport
fun showPort(e: Picked) {
    shown = e.id
    View.forgetDisk()
    render()
}

@JsExport
fun act(e: Picked) {
    View.run(e.id)
    draw()
}

@JsExport
fun updateAll() {
    launch { State.updateAll() }
    draw()
}

@JsExport
fun retry() {
    launch { State.refresh(true) }
}

@JsExport
fun gamePage(game: GamePage): Array<GameAction> = View.gameActions(game.store ?: "", game.id ?: "", game.title ?: "", game.steamAppId)
