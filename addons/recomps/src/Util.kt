import com.droiddeck.addon.app
import com.droiddeck.addon.await
import com.droiddeck.addon.promise
import kotlin.js.Promise

/** Lets other work run between slices of a long loop, so no single callback outlasts the engine's time budget. */
suspend fun pause() {
    Promise<Unit> { resolve, _ -> app.tasks.after(0) { resolve(Unit) } }.await()
}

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
