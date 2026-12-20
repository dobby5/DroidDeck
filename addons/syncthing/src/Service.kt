import com.droiddeck.addon.app

/** The background service's notification, which shows the status and offers pause or resume and turning off. */
object Service {
    private var wanted = false
    private var shown: String? = null

    fun show() {
        wanted = true
        refresh()
    }

    fun hide() {
        wanted = false
        shown = null
        if (app.service.running()) app.service.stop()
    }

    /** Puts the current status into the notification, and starts the service when Android lets it. */
    fun refresh() {
        if (!wanted) return
        val n = View.notice()
        val key = "${n.title}\n${n.text}\n${n.pause}"
        val running = app.service.running()
        if (running && key == shown) return
        val actions = listOf("pause" to n.pause, "off" to t(Strings.turn_off))
        val ok = if (running) app.service.update(n.title, n.text, actions = actions) else app.service.start(n.title, n.text, actions = actions)
        shown = if (ok) key else null
    }
}
