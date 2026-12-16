package com.lokalapps.sdk.calling.demo

import com.lokalapps.sdk.calling.demo.controller.CallController
import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner

/**
 * Owns the demo's controller for the app's whole life, not a screen's. The SDK may connect with no screen open
 * (for a call push, or to reconnect), using the callbacks the controller sets. So nothing here shuts the SDK
 * down when a screen closes.
 */
class DemoApplication : Application() {
    val controller: CallController by lazy { CallController() }

    override fun onCreate() {
        super.onCreate()
        val saved = getSharedPreferences("demo", MODE_PRIVATE)
        // Users added in the app and each user’s partner, the provider picked, then the last connected user: after a restart, for
        // example when a call push started the app, the SDK connects as them and calls the same partner.
        controller.restoreUsers(saved.getString(USERS, null))
        controller.onUsersChanged = { saved.edit().putString(USERS, it).apply() }
        controller.restoreProvider(saved.getString(PROVIDER, null))
        controller.onProviderChanged = { saved.edit().putString(PROVIDER, it).apply() }
        controller.restoreUser(saved.getString(LAST_USER, null))
        controller.onUserConnected = { saved.edit().putString(LAST_USER, it).apply() }
        // Leaving the app stops a running device smoke test. Calls and the connection carry on. Coming back, for
        // example from the app's settings, reads the permissions again.
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { controller.onForeground() }
            override fun onStop(owner: LifecycleOwner) { controller.onBackground() }
        })
    }

    private companion object {
        const val LAST_USER = "last_user"
        const val USERS = "users"
        const val PROVIDER = "provider"
    }
}
