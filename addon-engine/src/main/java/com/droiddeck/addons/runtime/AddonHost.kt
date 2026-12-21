package com.droiddeck.addons.runtime

import com.droiddeck.addons.format.Manifest
import com.droiddeck.addons.script.ScriptError
import com.droiddeck.addons.storage.FileSandbox
import java.io.File

/** What the app does for running add-ons. Calls come from add-on threads unless noted. */
interface AddonHost {
    /** The app's version, which `minAppVersion` is checked against. */
    val appVersion: String

    /** The user's languages, most preferred first (`de-DE`, `de`, …). */
    fun languages(): List<String> = listOf(java.util.Locale.getDefault().toLanguageTag())

    fun log(addon: String, level: AddonLog.Level, message: String) {}

    fun toast(addon: String, text: String) {}

    /** Puts [text] on the clipboard. */
    fun copy(addon: String, text: String) {}

    /** Offers [text], or a copy of [file] as [type], to the apps of Android's share sheet. */
    fun share(addon: String, text: String?, file: File?, type: String?, title: String?) {}

    /** Opens an https [url] in the browser. */
    fun browse(addon: String, url: String) {}

    /** Opens a launcher route; routes of an add-on's own screens come from [AddonInstance.push]. */
    fun open(addon: String, route: String) {}

    /** Leaves the add-on's current screen. */
    fun back(addon: String) {}

    /** Callbacks failed [AddonInstance.MAX_FAILURES] times in a row: the host turns the add-on off and shows [reason]. */
    fun failed(addon: String, reason: String) {}

    /** A running add-on other than the caller, for `app.addons`. */
    fun peer(id: String): AddonInstance? = null

    /** The installed version of [id], running or not. */
    fun installedVersion(id: String): String? = null
}

/**
 * The functions of `app.<name>` that the app contributes. The engine installs them for every add-on; each one checks
 * the caller's permissions through [AddonContext.require].
 */
interface Capability {
    val name: String

    /** Events it sends through [AddonContext.deliver], each `<name>.<event>` to scripts. */
    val events: Set<String> get() = emptySet()

    fun functions(addon: AddonContext): Map<String, HostCall>
}

/** A host function. It gets the call's arguments as plain JSON values and throws [ScriptError] for a bad call. */
sealed interface HostCall {
    /** Answers at once with a plain value. */
    fun interface Now : HostCall {
        fun call(args: List<Any?>): Any?
    }

    /** Answers later, from any thread, through [result]; the script gets a Promise. */
    fun interface Later : HostCall {
        fun call(args: List<Any?>, result: (Result<Any?>) -> Unit)
    }
}

/** What a [Capability] may use of the add-on it serves. */
interface AddonContext {
    val id: String
    val manifest: Manifest

    /** The add-on's own data folder, `files/addons/data/<id>`. */
    val dataDir: File
    val files: FileSandbox

    /** False once the add-on started to turn off; late results are dropped. */
    val active: Boolean

    /** Whether one of the add-on's screens is on show, which calls that take the user out of the launcher require. */
    val showing: Boolean get() = false

    fun granted(permission: String): Boolean

    /** Throws a [ScriptError] unless [permission] is declared and granted. */
    fun require(permission: String)

    fun log(level: AddonLog.Level, message: String)

    /** Runs [block] on the add-on's thread while it is active. */
    fun post(block: () -> Unit)

    /** Publishes `<id>:<name>` if the manifest declares [name] under `events`. */
    fun emit(name: String, payload: Any?)

    /** Calls the add-on's `app.events` listeners of [event], one of a capability's `<name>.<event>`, on its thread. */
    fun deliver(event: String, payload: Any?)

    /** Runs when the add-on stops, newest first. */
    fun onStop(cleanup: () -> Unit)

    /** A file of the installed package once its digest matched, or null. */
    fun packageFile(path: String): File? = null
}

/** Argument [i] as an object with names, or [ScriptError] naming [call]. */
@Suppress("UNCHECKED_CAST")
fun List<Any?>.objectArg(i: Int, call: String): Map<String, Any?> =
    getOrNull(i) as? Map<String, Any?> ?: throw ScriptError("$call takes an object as argument ${i + 1}")

fun List<Any?>.stringArg(i: Int, call: String): String =
    getOrNull(i) as? String ?: throw ScriptError("$call takes a string as argument ${i + 1}")

fun Map<String, Any?>.text(key: String): String? = this[key]?.let { it as? String ?: throw ScriptError("$key must be a string") }
