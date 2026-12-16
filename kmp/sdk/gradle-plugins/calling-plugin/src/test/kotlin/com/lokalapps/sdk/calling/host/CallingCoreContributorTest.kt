package com.lokalapps.sdk.calling.host

import com.lokalapps.sdk.core.buildtools.CommonMainDependency
import com.lokalapps.sdk.core.buildtools.InfoPlistEntries
import kotlin.test.Test
import kotlin.test.assertEquals

class CallingCoreContributorTest {
    @Test fun everyCallingAppGetsBackgroundAudioVoipAndAMicrophoneDescription() {
        val plist = CallingCoreContributor().contribute("1.0.0", "0.8.1").filterIsInstance<InfoPlistEntries>().single()
        assertEquals(mapOf("UIBackgroundModes" to listOf("audio", "voip")), plist.arrays)
        assertEquals(setOf("NSMicrophoneUsageDescription"), plist.strings.keys)
    }

    /** Core's host plugin adds the module's Info.plist description and installs it, so listing it is all Calling does. */
    @Test fun everyCallingAppListsCoresMicrophoneModule() {
        val contributions = CallingCoreContributor().contribute("1.0.0", "0.8.1")
        val microphone = contributions.filterIsInstance<CommonMainDependency>().single { it.coordinates.contains(":core-permissions-microphone:") }
        assertEquals("com.lokalapps.sdk.core:core-permissions-microphone:0.8.1", microphone.coordinates)
    }
}
