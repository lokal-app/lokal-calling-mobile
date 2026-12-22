package com.lokalapps.sdk.calling

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** Taking a phone call holds the SDK's call instead of ending it, and the phone call's end resumes it. */
@OptIn(ExperimentalCoroutinesApi::class)
class PhoneCallHoldTest : CallingRuntimeTestBase() {
    @Test fun anAnsweredPhoneCallHoldsTheCallAndItsEndResumesIt() = runTest {
        val s = setup(); runCurrent()
        assertNotNull(s.provider.invite()); runCurrent()
        val call = assertNotNull(s.runtime.currentCall.value)
        assertIs<CommandResult.Accepted>(call.accept()); runCurrent()
        assertEquals(CallPhase.IN_CALL, call.phase)

        // Answering a phone call holds the call at once.
        s.phone.onCall.value = true; runCurrent()
        assertTrue(call.state.value.onHold)

        // No time limit.
        advanceTimeBy(30 * 60_000); runCurrent()
        assertEquals(CallPhase.IN_CALL, call.phase)
        assertTrue(call.state.value.onHold)

        s.phone.onCall.value = false; runCurrent()
        assertFalse(call.state.value.onHold)
        assertIs<CommandResult.Accepted>(call.hangup()); runCurrent()
    }

    // Android's watcher needs it: while held, the call's microphone is off, so any recording is the other call's.
    @Test fun theWatcherIsToldWhenTheCallIsHeld() = runTest {
        val s = setup(); runCurrent()
        assertNotNull(s.provider.invite()); runCurrent()
        val call = assertNotNull(s.runtime.currentCall.value)
        assertIs<CommandResult.Accepted>(call.accept()); runCurrent()
        val held = assertNotNull(s.phone.held)
        assertFalse(held.value)
        s.phone.onCall.value = true; runCurrent()
        assertTrue(held.value)
        s.phone.onCall.value = false; runCurrent()
        assertFalse(held.value)
    }

    // Such a call's own recording goes on while held, so the watcher must not take it for the other call's.
    @Test fun theWatcherIsNotToldOfAHoldWhenTheProviderKeepsRecording() = runTest {
        val s = setup(); runCurrent()
        assertNotNull(s.provider.invite()).recordsWhileOnHold = true; runCurrent()
        val call = assertNotNull(s.runtime.currentCall.value)
        assertIs<CommandResult.Accepted>(call.accept()); runCurrent()
        val held = assertNotNull(s.phone.held)
        s.phone.onCall.value = true; runCurrent()
        assertTrue(call.state.value.onHold)
        assertFalse(held.value)
        s.phone.onCall.value = false; runCurrent()
        assertFalse(call.state.value.onHold)
    }

    @Test fun aCallNotYetConnectedIsNotHeld() = runTest {
        val s = setup(); runCurrent()
        assertNotNull(s.provider.invite()); runCurrent()
        val call = assertNotNull(s.runtime.currentCall.value)
        s.phone.onCall.value = true
        advanceTimeBy(3_000); runCurrent()
        assertEquals(CallPhase.INCOMING, call.phase)
        assertFalse(call.state.value.onHold)
    }

    @Test fun aCallOnThePhoneWhenItConnectsIsHeldThen() = runTest {
        val s = setup(); runCurrent()
        assertNotNull(s.provider.invite()); runCurrent()
        val call = assertNotNull(s.runtime.currentCall.value)
        s.phone.onCall.value = true
        assertIs<CommandResult.Accepted>(call.accept()); runCurrent()
        assertEquals(CallPhase.IN_CALL, call.phase)
        assertTrue(call.state.value.onHold)
    }

    @Test fun phoneCallsAreWatchedOnlyWhileTheCallLasts() = runTest {
        val s = setup(); runCurrent()
        assertNotNull(s.provider.invite()); runCurrent()
        val call = assertNotNull(s.runtime.currentCall.value)
        assertIs<CommandResult.Accepted>(call.accept()); runCurrent()
        assertEquals(1, s.phone.onCall.subscriptionCount.value)
        assertIs<CommandResult.Accepted>(call.hangup()); runCurrent()
        assertEquals(0, s.phone.onCall.subscriptionCount.value)
    }
}
