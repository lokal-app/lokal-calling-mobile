package com.lokalapps.sdk.calling.stream

import android.content.Context
import androidx.startup.Initializer
import com.lokalapps.sdk.calling.stream.call.AndroidStreamTransport
import com.lokalapps.sdk.calling.stream.call.StreamCallingHandler
import com.lokalapps.sdk.core.app.SdkInitializer

/**
 * Registers the Stream handler when the app starts. Doesn't create Stream's client or ask for permissions.
 * `HostApp` is ready here.
 */
internal class StreamInitializer : SdkInitializer<Unit>() {
    override fun start(context: Context) { StreamCallingHandler.register { AndroidStreamTransport(context.applicationContext) } }

    override fun dependencies() = emptyList<Class<out Initializer<*>>>()
}
