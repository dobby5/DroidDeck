package com.droiddeck.launcher.emulators

import android.content.Context

/** What the player picked: the emulator for each platform, and whether each emulator runs in DroidDeck or as its Android app. */
object EmulatorChoices {
    const val CONTAINER = "container"
    const val ANDROID = "android"

    private fun prefs(context: Context) = context.getSharedPreferences("emulator_choices", Context.MODE_PRIVATE)

    fun platformEmulator(context: Context, platform: String): String? = prefs(context).getString("platform.$platform", null)

    fun setPlatformEmulator(context: Context, platform: String, emulatorId: String?) {
        prefs(context).edit().apply { if (emulatorId == null) remove("platform.$platform") else putString("platform.$platform", emulatorId) }.apply()
    }

    fun launchWith(context: Context, emulatorId: String): String? = prefs(context).getString("launch.$emulatorId", null)

    fun setLaunchWith(context: Context, emulatorId: String, how: String) {
        prefs(context).edit().putString("launch.$emulatorId", how).apply()
    }

    /** Where a game starts: the saved choice when it still works, else the Android app when installed, else DroidDeck. */
    fun resolve(saved: String?, container: Boolean, android: Boolean): String? = when {
        saved == ANDROID && android -> ANDROID
        saved == CONTAINER && container -> CONTAINER
        android -> ANDROID
        container -> CONTAINER
        else -> null
    }
}
