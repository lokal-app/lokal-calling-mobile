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

/** A mobile call that ends lets the held call resume, whatever records then. Seen stuck on an emulator, about 1 time in 10. */
internal class MicrophoneWatchTest {
    @Test fun theHeldCallsOwnRecordingDoesNotKeepItHeldAfterTheMobileCall() {
        val watch = MicrophoneWatch()
        assertFalse(watch.taken(onPhone = true, silenced = emptyList(), held = false))
        assertFalse(watch.taken(onPhone = true, silenced = emptyList(), held = true))
        // The provider opens the call's microphone again as the mobile call ends: silenced first, then not.
        assertTrue(watch.taken(onPhone = true, silenced = listOf(true), held = true))
        assertFalse(watch.taken(onPhone = false, silenced = listOf(true), held = true))
        assertFalse(watch.taken(onPhone = false, silenced = listOf(false), held = true))
        // Resumed: the call records alone again.
        assertFalse(watch.taken(onPhone = false, silenced = listOf(false), held = false))
    }

    @Test fun anotherAppIsStillSeenOnceTheCallHasResumed() {
        val watch = MicrophoneWatch()
        watch.taken(onPhone = true, silenced = emptyList(), held = true)
        assertFalse(watch.taken(onPhone = false, silenced = listOf(false), held = true))
        assertTrue(watch.taken(onPhone = false, silenced = listOf(false, true), held = false))
        // Held for that app, with no mobile call: its recording alone keeps the hold.
        assertTrue(watch.taken(onPhone = false, silenced = listOf(false), held = true))
    }

    @Test fun aSecondMobileCallHoldsAsTheFirstDid() {
        val watch = MicrophoneWatch()
        watch.taken(onPhone = true, silenced = emptyList(), held = true)
        assertFalse(watch.taken(onPhone = false, silenced = listOf(false), held = true))
        assertTrue(watch.taken(onPhone = true, silenced = listOf(false), held = true))
    }

    // Otherwise the other app's recording alone would resume the call.
    @Test fun withNoMobileCallAnyRecordingKeepsTheHeldCallHeld() {
        val watch = MicrophoneWatch()
        assertTrue(watch.taken(onPhone = false, silenced = listOf(true), held = false))
        assertTrue(watch.taken(onPhone = false, silenced = listOf(false), held = true))
        assertFalse(watch.taken(onPhone = false, silenced = emptyList(), held = true))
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
