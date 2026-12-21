package com.droiddeck.addon

@JsName("testing")
private external val testingHost: dynamic

/**
 * What a test's in-memory `app` saw, and the host functions a test stands in for. Each test starts with a fresh `app`
 * whose host functions, such as `net.request` or `folders.pick`, throw until the test stubs them.
 */
@Suppress("ClassName")
object testing {
    /**
     * Answers the host function [name], such as `net.request`, with [fn], which gets the call's arguments. Its result is
     * converted as [toJs] does; for a function that returns a Promise, a plain result fulfills it and a throw rejects it.
     */
    fun stub(name: String, fn: (args: Array<dynamic>) -> Any?) {
        testingHost.stub(name) { args: Array<dynamic> -> toJs(fn(args)) }
    }

    /** Calls the listeners of a host event or another add-on's event, as DroidDeck would. */
    fun deliver(name: String, payload: Any? = null) {
        testingHost.deliver(name, toJs(payload))
    }

    /** Log lines written so far, as "<level> <text>" with the level D, I, W or E. */
    fun log(): List<String> = testingHost.log().unsafeCast<Array<String>>().toList()

    /** What `app.net.request` with a `json` shape gives for [value], so a fixture can stand in for a feed. */
    fun shape(value: Any?, shape: Any?): dynamic = testingHost.shape(toJs(value), toJs(shape))

    /** The entries `app.entries` last set on a shelf, `library` or `desktop`, as DroidDeck received them. */
    fun entries(shelf: String): Array<dynamic> = testingHost.entries[shelf].unsafeCast<Array<dynamic>>()

    /** The Library tab label of the last `app.entries.library`, or null. */
    fun entriesTab(): String? = testingHost.entries.tab.unsafeCast<String?>()
}
