package com.lokalapps.sdk.calling.agora

import com.lokalapps.sdk.calling.agora.call.*

import android.content.Context
import androidx.startup.Initializer
import com.lokalapps.sdk.core.app.SdkInitializer

/**
 * Registers the Agora handler when the app starts. Doesn't create Agora engines or ask for permissions.
 * `HostApp` is ready here.
 */
internal class AgoraInitializer : SdkInitializer<Unit>() {
    override fun start(context: Context) { AgoraCallingHandler.register { AndroidAgoraBridge(context.applicationContext) } }

    override fun dependencies() = emptyList<Class<out Initializer<*>>>()
}
