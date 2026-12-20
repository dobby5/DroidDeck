// {{name}}: DroidDeck calls the lifecycle hooks this file exports; screens call the other exports.
import com.droiddeck.addon.app

@JsExport
fun onLoad() {
    app.state.update("count" to (app.storage.get<Int>("count") ?: 0))
}

@JsExport
fun onEnable() {
    app.log.info("{{name}} is on")
}

@JsExport
fun onDisable() {
    app.log.info("{{name}} is off")
}

@JsExport
fun add() {
    val count = (app.state.get<Int>("count") ?: 0) + 1
    app.storage.set("count", count)
    app.state.set("count", count)
}
