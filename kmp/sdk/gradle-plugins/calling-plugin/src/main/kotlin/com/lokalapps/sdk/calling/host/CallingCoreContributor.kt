package com.lokalapps.sdk.calling.host

import com.lokalapps.sdk.core.buildtools.CommonMainDependency
import com.lokalapps.sdk.core.buildtools.DependencyVisibility
import com.lokalapps.sdk.core.buildtools.InfoPlistEntries

/**
 * Core is included for every Calling host, including hosts with no provider selected. So is Core's microphone module:
 * Core leaves it out of other apps, because App Store Connect asks every app containing the microphone's API for an
 * Info.plist description. Listing it is enough: Core's host plugin adds the description and installs the module.
 */
internal class CallingCoreContributor {
    fun contribute(sdkVersion: String, coreSdkVersion: String) = listOf(
        CommonMainDependency("com.lokalapps.sdk.calling:core:$sdkVersion", DependencyVisibility.API, exportToApple = true),
        CommonMainDependency("com.lokalapps.sdk.core:core-runtime:$coreSdkVersion", DependencyVisibility.API, exportToApple = true),
        CommonMainDependency("com.lokalapps.sdk.core:core-permissions-microphone:$coreSdkVersion"),
        iosAppSettings,
    )

    companion object {
        /**
         * What every iOS app with Calling needs in its Info.plist, added at build time.
         * - `audio` background mode: keeps a call's audio going when the user locks the phone or leaves the app.
         * - `voip` background mode: CallKit shows the app's incoming calls only with it, and VoIP pushes need it.
         * - Calling's wording for the microphone description, over Core's default for core-permissions-microphone.
         *   It's only added when the app has none; the app's own text always wins.
         */
        val iosAppSettings = InfoPlistEntries(
            arrays = mapOf("UIBackgroundModes" to listOf("audio", "voip")),
            strings = mapOf("NSMicrophoneUsageDescription" to "The microphone is used for voice calls."),
        )
    }
}
