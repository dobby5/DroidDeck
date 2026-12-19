package com.droiddeck.launcher.emulators

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Install results for emulator APKs; not exported, so only DroidDeck's own PendingIntents reach it. */
class EmulatorInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AndroidEmulatorInstaller.ACTION_STATUS) AndroidEmulatorInstaller.onStatus(context, intent)
    }
}
