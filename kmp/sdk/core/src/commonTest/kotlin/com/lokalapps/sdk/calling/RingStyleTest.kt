package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.ringing.*
import kotlin.test.*

class RingStyleTest {
    @Test fun aRingingCallFollowsThePhonesRingMode() {
        assertEquals(RingStyle.SOUND_AND_VIBRATION, ringStyle(RingerMode.NORMAL, doNotDisturb = false))
        assertEquals(RingStyle.VIBRATION, ringStyle(RingerMode.VIBRATE, doNotDisturb = false))
        assertEquals(RingStyle.SILENT, ringStyle(RingerMode.SILENT, doNotDisturb = false))
    }

    @Test fun doNotDisturbSilencesIt() {
        RingerMode.entries.forEach { assertEquals(RingStyle.SILENT, ringStyle(it, doNotDisturb = true)) }
    }
}
