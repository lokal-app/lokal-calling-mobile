package com.lokalapps.sdk.calling

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CallingRuntimeAdmissionTest : CallingRuntimeTestBase() {
    @Test fun missingProviderProducesOneCorrelatedFailure() = runTest {
        val s = setup(register = false)
        val call = s.runtime.call(request()); runCurrent()
        val failure = assertIs<CallingEvent.CallFailed>(s.events.single())
        assertSame(call, failure.handle)
        assertEquals(CallingErrorCode.UNSUPPORTED_PROVIDER, failure.error.code)
        assertEquals("backend-call", failure.callId)
        assertEquals(metadata, failure.metadata)
        assertSame(call, s.runtime.currentCall.value)
    }

    @Test fun blankCallIdIsRefusedBeforeReachingTheProvider() = runTest {
        val s = setup()
        s.runtime.call(request(callId = " ")); runCurrent()
        assertEquals(CallingErrorCode.INVALID_CONFIGURATION, assertIs<CallingEvent.CallFailed>(s.events.single()).error.code)
        assertTrue(s.provider.started.isEmpty())
    }

    @Test fun registrationStartsNothingAndRequestDataReachesTheProviderUnchanged() = runTest {
        val s = setup(); runCurrent()
        assertTrue(s.provider.started.isEmpty())
        val call = s.runtime.call(request()); runCurrent()
        val providerCall = s.provider.last()
        assertEquals(call.context.callId, providerCall.context.callId)
        assertSame(payload, providerCall.context.providerData)
        assertEquals("backend-call", providerCall.context.callId)
    }

    @Test fun secondCallIsBusyWithoutReplacingTheActiveOneAndTheNextIsAdmittedAfterItEnds() = runTest {
        val s = setup()
        val first = s.runtime.call(request()); runCurrent()
        val busy = s.runtime.call(request()); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_BUSY, assertIs<CallStatus.Failed>(busy.status).error.code)
        assertSame(first, s.runtime.currentCall.value)
        assertIs<CallStatus.Ongoing>(first.status)
        assertEquals(1, s.provider.started.size)
        assertIs<CommandResult.Accepted>(first.hangup()); runCurrent()
        val next = s.runtime.call(request()); runCurrent()
        assertSame(next, s.runtime.currentCall.value)
        assertEquals(2, s.provider.started.size)
    }

    @Test fun anInvitationRightAfterTheActiveCallEndsIsNotTurnedAwayAsBusy() = runTest {
        val s = setup()
        val ours = s.runtime.call(request("ours")); runCurrent()
        // In the same moment, the provider ends our call and rings for another, as when calls cross.
        s.provider.last().ended(CallEndReason.CANCELLED)
        val theirs = assertNotNull(s.provider.invite("theirs"))
        runCurrent()
        assertEquals(CallEndReason.CANCELLED, assertIs<CallStatus.Ended>(ours.status).reason)
        val incoming = s.events.filterIsInstance<CallingEvent.IncomingCall>().single()
        assertEquals("theirs", incoming.callId)
        assertSame(incoming.handle, s.runtime.currentCall.value)
        assertNull(theirs.lastRejectReason)
        // Our call's end is reported once.
        assertEquals(1, s.events.count { it is CallingEvent.CallEnded && it.callId == "ours" })
    }

    @Test fun anInvitationDuringAPhoneCallIsDeclinedBusyWithoutRinging() = runTest {
        val s = setup(); runCurrent()
        s.phone.inCall = true
        val invitation = assertNotNull(s.provider.invite("during-phone-call")); runCurrent()
        assertEquals(RejectReason.BUSY, invitation.lastRejectReason)
        assertTrue(s.events.none { it is CallingEvent.IncomingCall })
        assertNull(s.runtime.currentCall.value)
        // Once the phone call ends, invitations ring again.
        s.phone.inCall = false
        s.provider.invite("after-phone-call"); runCurrent()
        assertEquals("after-phone-call", s.events.filterIsInstance<CallingEvent.IncomingCall>().single().callId)
    }

    @Test fun callingDuringAPhoneCallFailsBusyBeforeAskingForTheMicrophone() = runTest {
        val s = setup(microphoneAllowed = false)
        s.phone.inCall = true
        val call = s.runtime.call(request()); runCurrent()
        val error = assertIs<CallStatus.Failed>(call.status).error
        assertEquals(CallingErrorCode.PROVIDER_BUSY, error.code)
        assertEquals("The phone is on another call.", error.message)
        assertTrue(s.provider.started.isEmpty())
        assertEquals(0, s.microphone.prompts)
    }

    @Test fun theCallsOwnRecordingRightAfterItEndsDoesNotMakeThePhoneBusy() = runTest {
        val s = setup()
        val first = s.runtime.call(request("first")); runCurrent()
        assertIs<CommandResult.Accepted>(first.hangup()); runCurrent()
        // The ended call's audio still records for a moment: a call back right away isn't refused.
        s.phone.recording = true
        val again = s.runtime.call(request("again")); runCurrent()
        assertIs<CallStatus.Ongoing>(again.status)
        assertIs<CommandResult.Accepted>(again.hangup()); runCurrent()
        // An invitation right away rings too.
        s.provider.invite("call-back"); runCurrent()
        assertEquals("call-back", s.events.filterIsInstance<CallingEvent.IncomingCall>().single().callId)
        assertIs<CommandResult.Accepted>(assertNotNull(s.runtime.currentCall.value).hangup()); runCurrent()
        // Later, a recording counts as another call again.
        advanceTimeBy(2_001); runCurrent()
        val later = s.runtime.call(request("later")); runCurrent()
        assertEquals("The phone is on another call.", assertIs<CallStatus.Failed>(later.status).error.message)
    }

    @Test fun throwingStartCallBecomesATypedFailure() = runTest {
        val s = setup()
        s.provider.startCallFailure = IllegalStateException("native failure")
        val call = s.runtime.call(request()); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_FAILURE, assertIs<CallStatus.Failed>(call.status).error.code)
        val next = s.runtime.call(request()); runCurrent()
        assertIs<CallStatus.Ongoing>(next.status)
    }

    @Test fun invitationWhileBusyIsRejectedAsBusyWithoutAHandle() = runTest {
        val s = setup()
        s.provider.answerBusyItself = false
        val active = s.runtime.call(request()); runCurrent()
        val invitation = assertNotNull(s.provider.invite()); runCurrent()
        assertEquals(RejectReason.BUSY, invitation.lastRejectReason)
        assertTrue(s.events.none { it is CallingEvent.IncomingCall })
        assertSame(active, s.runtime.currentCall.value)
    }

    @Test fun outgoingCallIsBusyWhileAnInvitationIsActive() = runTest {
        val s = setup(); runCurrent()
        s.provider.invite(); runCurrent()
        val call = s.runtime.call(request()); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_BUSY, assertIs<CallStatus.Failed>(call.status).error.code)
    }

    @Test fun disconnectingAnUnregisteredProviderIsRejected() = runTest {
        val s = setup(register = false)
        assertEquals(CallingErrorCode.UNSUPPORTED_PROVIDER, assertIs<CommandResult.Rejected>(s.runtime.disconnect(CallingProvider.AGORA)).error.code)
    }
}
