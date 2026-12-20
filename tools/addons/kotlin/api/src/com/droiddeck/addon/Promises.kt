package com.droiddeck.addon

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine
import kotlin.js.Date
import kotlin.js.Promise

/** Waits for a Promise inside [promise]; a rejection is thrown here. */
suspend fun <T> Promise<T>.await(): T = suspendCoroutine { continuation ->
    then({ continuation.resume(it) }, { continuation.resumeWithException(asThrowable(it)) })
}

/** Runs [block] and returns its Promise, which a hook or an action may return to the host. */
fun <T> promise(block: suspend () -> T): Promise<T> = Promise { resolve, reject ->
    block.startCoroutine(Continuation(EmptyCoroutineContext) { result -> result.fold({ resolve(it) }, { reject(it) }) })
}

/** Resumes once the add-on's other queued work ran, in a callback of its own with a fresh budget. */
suspend fun pause() {
    Promise<Unit> { resolve, _ -> app.tasks.after(0) { resolve(Unit) } }.await()
}

/**
 * Pauses a long loop once [ms] milliseconds passed since the last pause, so no callback outlasts its budget on a slow
 * device: `val slices = Slices(); for (x in items) { work(x); slices.next() }`.
 */
class Slices(private val ms: Double = 150.0) {
    private var since = Date.now()

    suspend fun next() {
        if (Date.now() - since < ms) return
        pause()
        since = Date.now()
    }
}

private fun asThrowable(reason: Any?): Throwable = reason as? Throwable ?: Exception(reason?.toString() ?: "the Promise was rejected")
