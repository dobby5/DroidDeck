package com.droiddeck.launcher.plugins

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.droiddeck.plugin.PluginEvents
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

internal object HostEvents : PluginEvents {
    private val visible = MutableStateFlow(false)
    private val running = MutableStateFlow(false)
    private val launched = MutableSharedFlow<String>(extraBufferCapacity = 16)
    private var started = 0
    private var watching = false

    override val foreground: StateFlow<Boolean> = visible.asStateFlow()
    override val session: StateFlow<Boolean> = running.asStateFlow()
    override val launches: SharedFlow<String> = launched.asSharedFlow()

    fun watch(application: Application) {
        if (watching) return
        watching = true
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) { started++; visible.value = true }
            override fun onActivityStopped(activity: Activity) {
                started = (started - 1).coerceAtLeast(0)
                if (started == 0) visible.value = false
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    fun sessionChanged(on: Boolean) { running.value = on }

    fun gameLaunched(key: String) { launched.tryEmit(key) }
}
