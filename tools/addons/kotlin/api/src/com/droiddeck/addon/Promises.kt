package com.droiddeck.addon

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine
import kotlin.js.Promise

/** Waits for a Promise inside [promise]; a rejection is thrown here. */
suspend fun <T> Promise<T>.await(): T = suspendCoroutine { continuation ->
    then({ continuation.resume(it) }, { continuation.resumeWithException(asThrowable(it)) })
}

/** Runs [block] and returns its Promise, which a hook or an action may return to the host. */
fun <T> promise(block: suspend () -> T): Promise<T> = Promise { resolve, reject ->
    block.startCoroutine(Continuation(EmptyCoroutineContext) { result -> result.fold({ resolve(it) }, { reject(it) }) })
}

private fun asThrowable(reason: Any?): Throwable = reason as? Throwable ?: Exception(reason?.toString() ?: "the Promise was rejected")
