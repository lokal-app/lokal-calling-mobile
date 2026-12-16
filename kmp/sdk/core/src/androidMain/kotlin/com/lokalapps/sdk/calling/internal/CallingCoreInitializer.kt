package com.lokalapps.sdk.calling.internal

import com.lokalapps.sdk.calling.internal.audio.*
import com.lokalapps.sdk.calling.internal.ringing.*

import android.content.Context
import androidx.startup.Initializer
import com.lokalapps.sdk.calling.CallLinks
import com.lokalapps.sdk.core.app.SdkInitializer

/**
 * Plugs in Android's background audio and ringing when the app starts, and starts hearing the call deep link, so
 * the one that started the app isn't missed. Starts nothing else until a call does. `HostApp` is ready here.
 */
internal class CallingCoreInitializer : SdkInitializer<Unit>() {
    override fun start(context: Context) {
        PlatformBackgroundAudio.current = AndroidBackgroundAudio(context.applicationContext)
        PlatformIncomingCallAlerts.current = AndroidIncomingCallAlerts(context.applicationContext as android.app.Application)
        CallLinks.watch()
    }

    override fun dependencies() = emptyList<Class<out Initializer<*>>>()
}
