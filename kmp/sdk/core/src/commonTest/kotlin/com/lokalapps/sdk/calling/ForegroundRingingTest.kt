package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.ringing.incomingCallRingingAllowed
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ForegroundRingingTest {
    @Test fun foregroundCallsRingWhenEnabledAndStaySilentWhenDisabled() {
        assertTrue(incomingCallRingingAllowed(inForeground = true, foregroundRingingEnabled = true))
        assertFalse(incomingCallRingingAllowed(inForeground = true, foregroundRingingEnabled = false))
    }

    @Test fun foregroundSettingDoesNotSuppressBackgroundCalls() {
        assertTrue(incomingCallRingingAllowed(inForeground = false, foregroundRingingEnabled = true))
        assertTrue(incomingCallRingingAllowed(inForeground = false, foregroundRingingEnabled = false))
    }
}
