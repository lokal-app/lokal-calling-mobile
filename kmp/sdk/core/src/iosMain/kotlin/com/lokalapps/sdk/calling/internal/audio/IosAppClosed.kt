@file:OptIn(ExperimentalStdlibApi::class)

package com.lokalapps.sdk.calling.internal.audio

import com.lokalapps.sdk.calling.CallingOptions
import com.lokalapps.sdk.calling.LokalCallingSdk
import kotlin.native.EagerInitialization
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplicationWillTerminateNotification

/**
 * Tells the SDK when iOS is about to end the app, as when the user swipes it away, so it can hang up first
 * ([CallingOptions.endCallWhenAppClosed]). iOS allows only a moment, so the observer has no queue: it runs on the
 * main thread, where iOS posts the notification, and the hang-up starts before the app ends. Plugged in when the app loads.
 */
@Suppress("DEPRECATION", "unused")
@EagerInitialization
private val appClosedWatch = NSNotificationCenter.defaultCenter.addObserverForName(UIApplicationWillTerminateNotification, null, null) {
    LokalCallingSdk.appClosed()
}
