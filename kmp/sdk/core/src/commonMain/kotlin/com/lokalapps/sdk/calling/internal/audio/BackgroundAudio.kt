package com.lokalapps.sdk.calling.internal.audio

import com.lokalapps.sdk.calling.CallHandle
import kotlin.concurrent.Volatile

/**
 * Keeps a call's audio alive while the app is in the background. Android runs a microphone
 * foreground service; platforms that need nothing at runtime, like iOS, plug in nothing.
 * Core starts it from a user action (calling or answering) and stops it when that call ends.
 */
internal interface BackgroundAudio {
    /** [call] started: Android shows it in the service's notification, kept up to date. */
    fun callStarted(call: CallHandle)
    fun callEnded()
}

/** Set by the platform when the app starts; null where nothing is needed. */
internal object PlatformBackgroundAudio {
    @Volatile var current: BackgroundAudio? = null
}
