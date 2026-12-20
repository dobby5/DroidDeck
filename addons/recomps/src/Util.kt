import com.droiddeck.addon.app
import com.droiddeck.addon.promise

/** Starts [block] without waiting for it; a failure is logged. */
fun launch(block: suspend () -> Unit) {
    promise {
        try {
            block()
        } catch (e: Throwable) {
            app.log.error(message(e))
        }
    }
}

fun message(e: Throwable): String = e.message ?: e.toString()
