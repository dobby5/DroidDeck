package com.droiddeck.addons.runtime

import com.droiddeck.addons.format.Manifest
import com.droiddeck.addons.storage.FileSandbox
import org.luaj.vm2.LuaTable
import org.luaj.vm2.LuaValue
import java.io.File

/** What the app does for running add-ons. Calls come from add-on threads unless noted. */
interface AddonHost {
    /** The app's version, which `minAppVersion` is checked against. */
    val appVersion: String

    /** The user's languages, most preferred first (`de-DE`, `de`, …). */
    fun languages(): List<String> = listOf(java.util.Locale.getDefault().toLanguageTag())

    fun log(addon: String, level: AddonLog.Level, message: String) {}

    fun toast(addon: String, text: String) {}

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
 * A table of host functions, `app.<name>`, that the app contributes. The engine installs it for every add-on; each
 * function checks the caller's permissions through [AddonContext.require].
 */
interface Capability {
    val name: String

    fun install(table: LuaTable, addon: AddonContext)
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

    fun granted(permission: String): Boolean

    /** Throws a Lua error unless [permission] is declared and granted. */
    fun require(permission: String)

    fun log(level: AddonLog.Level, message: String)

    /** Runs [block] on the add-on's thread while it is active. */
    fun post(block: () -> Unit)

    /** Keeps [fn] to call later on the add-on's thread with plain values; it is released when the add-on stops. */
    fun callback(fn: LuaValue): Callback

    /** Publishes `<id>:<name>` if the manifest declares [name] under `events`. */
    fun emit(name: String, payload: Any?)

    /** Runs when the add-on stops, newest first. */
    fun onStop(cleanup: () -> Unit)
}

fun interface Callback {
    fun invoke(vararg args: Any?)
}
