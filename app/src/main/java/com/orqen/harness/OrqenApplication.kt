package com.orqen.harness

import android.app.Application
import com.orqen.harness.runtime.AgentRunHost

/**
 * Installs the process-scoped services once, before any activity exists.
 *
 * [AgentRunHost] owns the coding-agent bridges, so it must be ready even when the app is
 * started in the background (for example after the task was swiped away while a run was in
 * flight).
 */
class OrqenApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AgentRunHost.install(this)
    }
}
