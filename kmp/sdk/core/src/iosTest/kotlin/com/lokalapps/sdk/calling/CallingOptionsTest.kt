package com.lokalapps.sdk.calling

import com.lokalapps.sdk.core.settings.SdkSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The app's options, saved in Calling's storage. On iOS, where the tests have real storage. */
@OptIn(com.lokalapps.sdk.core.settings.SettingsToolingApi::class)
class CallingOptionsTest {
    private val store = SdkSettings.named("com.lokalapps.sdk.calling")
    private val keys = listOf(START_ON_SPEAKER_KEY, FOREGROUND_RINGING_KEY, RINGTONE_KEY, END_CALL_WHEN_APP_CLOSED_KEY, HANG_UP_IN_NOTIFICATION_KEY, CALLKIT_ICON_KEY, CALLS_IN_RECENTS_KEY)

    /** Runs [block] with nothing saved, and puts the saved options back afterwards. */
    private fun withNothingSaved(block: () -> Unit) {
        val previous = keys.associateWith { store.string(it) }
        try {
            keys.forEach { store.setString(it, null) }
            block()
        } finally {
            previous.forEach { (key, value) -> store.setString(key, value) }
        }
    }

    @Test fun withNothingSavedTheDefaultsApply() = withNothingSaved {
        assertEquals(CallingOptions(), LokalCallingSdk.options)
    }

    @Test fun eachOptionNotSetKeepsItsValue() = withNothingSaved {
        LokalCallingSdk.configure { startOnSpeaker = true; endCallWhenAppClosed = true }
        LokalCallingSdk.configure { ringtone = "ring.caf" }
        assertEquals(CallingOptions(startOnSpeaker = true, ringtone = "ring.caf", endCallWhenAppClosed = true), LokalCallingSdk.options)
        LokalCallingSdk.configure { foregroundRingingEnabled = false; showHangUpInNotification = false }
        assertEquals(CallingOptions(true, foregroundRingingEnabled = false, ringtone = "ring.caf", endCallWhenAppClosed = true, showHangUpInNotification = false), LokalCallingSdk.options)
        assertEquals("false", store.string(HANG_UP_IN_NOTIFICATION_KEY))
        LokalCallingSdk.configure { callKitIconName = " CallIcon "; showCallsInRecents = true }
        assertEquals("CallIcon", LokalCallingSdk.options.callKitIconName)
        assertEquals(true, LokalCallingSdk.options.showCallsInRecents)
        assertEquals("ring.caf", LokalCallingSdk.options.ringtone)
        LokalCallingSdk.configure { callKitIconName = "" }
        assertNull(LokalCallingSdk.options.callKitIconName)
        assertEquals("true", store.string(START_ON_SPEAKER_KEY))
        assertEquals("false", store.string(FOREGROUND_RINGING_KEY))
        assertEquals("ring.caf", store.string(RINGTONE_KEY))
        assertEquals("true", store.string(END_CALL_WHEN_APP_CLOSED_KEY))
    }

    @Test fun aNullOrBlankRingtoneIsThePhones() = withNothingSaved {
        LokalCallingSdk.configure { ringtone = " ring.caf " }
        assertEquals("ring.caf", LokalCallingSdk.options.ringtone)
        LokalCallingSdk.configure { ringtone = "  " }
        assertNull(LokalCallingSdk.options.ringtone)
        LokalCallingSdk.configure { ringtone = "ring.caf" }
        LokalCallingSdk.configure { ringtone = null }
        assertNull(LokalCallingSdk.options.ringtone)
        assertNull(store.string(RINGTONE_KEY))
    }
}
