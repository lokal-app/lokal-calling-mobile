package com.lokalapps.sdk.calling.internal.microphone

/**
 * iOS's microphone permission, from Lokal Core's `core-permissions-microphone`, installed at launch by Core's
 * `LokalCoreModules` or by [com.lokalapps.sdk.calling.LokalCallingSdk]. The app's Info.plist must have
 * `NSMicrophoneUsageDescription`, or iOS ends the app when it asks. Calling's build plugin adds one when the app has none.
 */
internal actual val platformMicrophone: SystemMicrophone get() = CoreMicrophone
