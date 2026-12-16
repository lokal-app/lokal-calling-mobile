package com.lokalapps.sdk.calling.internal.ringing

import kotlin.test.Test
import kotlin.test.assertEquals

internal class RingSoundsTest {
    @Test
    fun aPhoneRingtoneSetToNoneRingsWithVibrationOnlyAndIsNotReported() {
        assertEquals(AfterSoundFailure.SILENT_BY_CHOICE, after(RingSoundKind.PHONE, phoneRingtoneIsNone = true))
    }

    @Test
    fun anUnreadablePhoneRingtoneTriesTheStockSoundsWithoutAReport() {
        assertEquals(AfterSoundFailure.TRY_NEXT, after(RingSoundKind.PHONE))
        assertEquals(AfterSoundFailure.TRY_NEXT, after(RingSoundKind.FALLBACK))
    }

    @Test
    fun aBrokenAppRingtoneIsReportedThenTheNextSoundTried() {
        assertEquals(AfterSoundFailure.REPORT_AND_TRY_NEXT, after(RingSoundKind.APP, appChoseRingtone = true))
        assertEquals(AfterSoundFailure.REPORT_AND_TRY_NEXT, after(RingSoundKind.APP, phoneRingtoneIsNone = true, appChoseRingtone = true))
    }

    @Test
    fun theAppsChoiceOfASoundWinsOverThePhonesNone() {
        assertEquals(AfterSoundFailure.TRY_NEXT, after(RingSoundKind.PHONE, phoneRingtoneIsNone = true, appChoseRingtone = true))
    }

    @Test
    fun whenNoSoundIsLeftTheRingIsReportedAndVibratesOnly() {
        assertEquals(AfterSoundFailure.REPORT_VIBRATION_ONLY, after(RingSoundKind.FALLBACK, moreLeft = false))
    }

    private fun after(kind: RingSoundKind, phoneRingtoneIsNone: Boolean = false, appChoseRingtone: Boolean = false, moreLeft: Boolean = true) =
        afterSoundFailure(kind, phoneRingtoneIsNone, appChoseRingtone, moreLeft)
}
