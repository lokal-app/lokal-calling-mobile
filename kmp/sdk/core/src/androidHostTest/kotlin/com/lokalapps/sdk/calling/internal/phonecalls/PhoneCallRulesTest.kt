package com.lokalapps.sdk.calling.internal.phonecalls

import android.media.AudioManager
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Another app's call is seen from the recordings, each given as whether Android silenced it. */
internal class MicrophoneTakenTest {
    @Test fun theCallRecordingAloneIsNotAnotherCall() {
        assertFalse(microphoneTaken(emptyList(), held = false))
        assertFalse(microphoneTaken(listOf(false), held = false))
    }

    @Test fun aSilencedRecordingIsAnotherAppsCallInFront() {
        assertTrue(microphoneTaken(listOf(true), held = false))
    }

    @Test fun aSecondRecordingIsAnotherAppsCall() {
        // The other app is in front: the call's own recording is silenced.
        assertTrue(microphoneTaken(listOf(true, false), held = false))
        // The SDK's app is in front: the other app's recording is silenced.
        assertTrue(microphoneTaken(listOf(false, true), held = false))
        // Android 9 and older never say.
        assertTrue(microphoneTaken(listOf(false, false), held = false))
    }

    // Otherwise the other app's recording alone would resume the call, whose microphone would then hold it again.
    @Test fun whileHeldTheCallDoesNotRecordSoAnyRecordingIsAnotherApps() {
        assertTrue(microphoneTaken(listOf(false), held = true))
        assertTrue(microphoneTaken(listOf(true), held = true))
        assertFalse(microphoneTaken(emptyList(), held = true))
    }
}

/** With no call of the SDK's own, the phone is busy for a mobile call or for any recording. */
internal class OtherCallActiveTest {
    @Test fun aMobileCallRingingOrInProgressIsBusy() {
        assertTrue(otherCallActive(AudioManager.MODE_RINGTONE, 0))
        assertTrue(otherCallActive(AudioManager.MODE_IN_CALL, 0))
    }

    // Seen on an emulator: another app's Agora call kept MODE_NORMAL.
    @Test fun anotherAppsRecordingIsBusyWhateverTheMode() {
        assertTrue(otherCallActive(AudioManager.MODE_NORMAL, 1))
        assertTrue(otherCallActive(AudioManager.MODE_IN_COMMUNICATION, 1))
    }

    // The SDK's own call can leave the mode set just after it ends.
    @Test fun aLeftoverModeWithoutARecordingIsNotBusy() {
        assertFalse(otherCallActive(AudioManager.MODE_IN_COMMUNICATION, 0))
        assertFalse(otherCallActive(AudioManager.MODE_NORMAL, 0))
    }
}
