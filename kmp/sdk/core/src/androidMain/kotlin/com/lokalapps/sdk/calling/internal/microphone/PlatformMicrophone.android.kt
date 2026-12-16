package com.lokalapps.sdk.calling.internal.microphone

import com.lokalapps.sdk.core.app.HostApp
import com.lokalapps.sdk.core.logging.Log
import com.lokalapps.sdk.core.permissions.PermissionState

internal actual val platformMicrophone: SystemMicrophone get() = AndroidMicrophone

/** Android's microphone permission, from Lokal Core, which asks over the app's screen. */
internal object AndroidMicrophone : SystemMicrophone {
    override suspend fun state() = if (coreStarted()) CoreMicrophone.state() else PermissionState.GRANTED
    override suspend fun request() = if (coreStarted()) CoreMicrophone.request() else PermissionState.GRANTED

    // Core's startup hook didn't run (App Startup turned off, or a local unit test), so there's no app to check.
    // Let the call go ahead rather than refuse calls the app may already allow.
    private fun coreStarted(): Boolean = (HostApp.application != null).also { started ->
        if (!started) Log.unexpected("core_startup_hook_missing", mapOf("check" to "microphone")) {
            "Can't check microphone permission: Lokal Core's startup hook didn't run"
        }
    }
}
