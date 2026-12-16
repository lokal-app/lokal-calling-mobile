package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.agora.*
import com.lokalapps.sdk.calling.agora.signaling.*

import com.lokalapps.sdk.calling.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CallCoordinatorInvitationTest : CallCoordinatorTestBase() {
    @Test fun busyAndUnrelatedEndCannotReplaceCurrentCall() = runTest {
        val (s,b) = ready(); assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first"))); val id = assertNotNull(s.state.value.active).callId
        b.events.onMessage("1002",message(SignalAction.INVITE)); b.events.onMessage("1002",message(SignalAction.END,"other")); runCurrent()
        assertEquals(id,s.state.value.active?.callId); assertEquals(SignalAction.BUSY,b.sent.last().action)
    }

    @Test fun invitationAndMediaTimeoutsAreTyped() = runTest {
        val (s,b) = ready(); assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first"))); val id = assertNotNull(s.state.value.active).callId
        advanceTimeBy(30_001); runCurrent(); assertEquals(CallEndReason.NO_ANSWER,s.state.value.lastEndReason)
        assertNull(s.state.value.error)
        assertEquals(CallEndReason.NO_ANSWER.name, b.sent.last().endReason)
        b.events.onMessage("1002",message(SignalAction.ACCEPT,id)); runCurrent(); assertTrue(b.joined.isEmpty())
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first"))); val next = assertNotNull(s.state.value.active).callId
        b.events.onMessage("1002",message(SignalAction.ACCEPT,next,expires=61_001)); runCurrent()
        advanceTimeBy(20_001); runCurrent(); assertNull(s.state.value.lastEndReason); assertEquals(CallingErrorCode.TIMEOUT, s.state.value.error?.code)
    }

    @Test fun incomingRingingExpiryPublishesNoAnswerWithoutATechnicalFailure() = runTest {
        val (s, b) = ready()
        val events = mutableListOf<SessionCallState>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { s.updates.collect { events += it } }
        b.events.onMessage("1002", message(SignalAction.INVITE)); runCurrent()
        advanceTimeBy(30_001); runCurrent()
        assertNull(s.state.value.active)
        assertNull(s.state.value.error)
        assertEquals(CallEndReason.NO_ANSWER, s.state.value.lastEndReason)
        assertEquals(CallEndReason.NO_ANSWER.name, b.sent.last().endReason)
        assertEquals(CallEndReason.NO_ANSWER, events.filterIsInstance<SessionCallState.Ended>().single().reason)
        assertTrue(events.none { it is SessionCallState.Failed })
        b.events.onMessage("1002", message(SignalAction.END)); runCurrent()
        assertEquals(1, events.filterIsInstance<SessionCallState.Ended>().size)
    }

    @Test fun failedPublicationEndsOnlyItsMatchingCall() = runTest {
        val (s,b) = ready(); assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first"))); val id = assertNotNull(s.state.value.active).callId
        b.events.onPublished("old:invite",CallingError(CallingErrorCode.PROVIDER_FAILURE,"offline")); runCurrent(); assertNotNull(s.state.value.active)
        val sent = b.sent.size
        b.events.onPublished("$id:invite",CallingError(CallingErrorCode.PROVIDER_FAILURE,"offline")); runCurrent(); assertNull(s.state.value.active); assertTrue(s.state.value.ready)
        assertNull(s.state.value.lastEndReason)
        assertEquals(CallingErrorCode.PROVIDER_FAILURE, s.state.value.error?.code)
        // The invitation never arrived, so no END follows it.
        assertEquals(sent, b.sent.size)
    }

    @Test fun anAcceptThatFailsStillTellsTheCaller() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onPublished("$id:accept", CallingError(CallingErrorCode.PROVIDER_FAILURE, "Signaling publication failed.")); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_FAILURE, s.state.value.error?.code)
        assertEquals(SignalAction.END, b.sent.last().action)
        assertEquals(CallEndReason.UNKNOWN.name, b.sent.last().endReason)
    }

    @Test fun anInvitationTimingOutWhileConnectedEndsUnreachable() = runTest {
        // The other app was just killed or is frozen: Agora still lists them, but nothing answers. No push wakes them.
        val (s, b) = ready(); assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first", pushWakesCallee = false))); val id = assertNotNull(s.state.value.active).callId
        val sent = b.sent.size
        b.events.onPublished("$id:invite", AgoraErrors.signalingFailed("Signaling publication failed.", "-11026")); runCurrent()
        assertEquals(CallEndReason.UNREACHABLE, s.state.value.lastEndReason)
        assertNull(s.state.value.error)
        assertEquals(sent, b.sent.size)
    }

    @Test fun theCalleeTellsTheCallerItIsRinging() = runTest {
        val (s, b) = ready()
        b.events.onMessage("1002", message(SignalAction.INVITE, "ring-me")); runCurrent()
        assertTrue(b.sent.isEmpty())
        s.ringing("ring-me"); runCurrent()
        assertEquals(SignalAction.RINGING, b.sent.single().action)
        assertEquals("ring-me", b.sent.single().callId)
        // Only a call that is still ringing here.
        s.reject("ring-me"); runCurrent()
        s.ringing("ring-me"); runCurrent()
        assertEquals(listOf(SignalAction.RINGING, SignalAction.REJECT), b.sent.map { it.action })
    }

    @Test fun theCallerSeesThatTheOtherPhoneIsRinging() = runTest {
        val (s, b) = ready(); assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first"))); val id = assertNotNull(s.state.value.active).callId
        assertFalse(assertNotNull(s.state.value.active).peerRinging)
        // Not from this call's peer: ignored.
        b.events.onMessage("1009", message(SignalAction.RINGING, id)); runCurrent()
        assertFalse(assertNotNull(s.state.value.active).peerRinging)
        b.events.onMessage("1002", message(SignalAction.RINGING, id)); runCurrent()
        assertTrue(assertNotNull(s.state.value.active).peerRinging)
        assertEquals(PeerStatus.RINGING, assertIs<SessionCallState.Ongoing>(s.callState.value).peer)
        assertEquals(CallPhase.OUTGOING, s.state.value.active?.phase)
        // Answering still works as usual.
        b.events.onMessage("1002", message(SignalAction.ACCEPT, id)); runCurrent()
        assertEquals(id, b.joined.last())
        // Answered, so it isn't ringing anymore.
        assertFalse(assertNotNull(s.state.value.active).peerRinging)
    }

    @Test fun anInvitationTimingOutWhileThisSideReconnectsIsAFailure() = runTest {
        val (s, b) = ready(); assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first"))); val id = assertNotNull(s.state.value.active).callId
        b.events.onSignalingReconnecting(); runCurrent()
        b.events.onPublished("$id:invite", AgoraErrors.signalingFailed("Signaling publication failed.", "-11026")); runCurrent()
        assertNull(s.state.value.lastEndReason)
        assertEquals("-11026", s.state.value.error?.providerCode)
    }

    @Test fun callingSomeoneOfflineWhomNoPushWakesEndsUnreachable() = runTest {
        val (s, b) = ready(); assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first", pushWakesCallee = false))); val id = assertNotNull(s.state.value.active).callId
        val sent = b.sent.size
        b.events.onPublished("$id:invite", AgoraErrors.signalingFailed("Signaling publication failed.", "-11033")); runCurrent()
        assertNull(s.state.value.active); assertTrue(s.state.value.ready)
        assertEquals(CallEndReason.UNREACHABLE, s.state.value.lastEndReason)
        assertNull(s.state.value.error)
        // Nothing is sent to someone who can't receive it.
        assertEquals(sent, b.sent.size)
    }

    @Test fun whenCallsCrossTheSmallerCallIdGoesOnAndOursRings() = runTest {
        val (s, b) = ready()
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest("m-ours", "1002", "first"))); runCurrent()
        // The other phone called us at the same moment, with a smaller call ID.
        b.events.onMessage("1002", message(SignalAction.INVITE, "a-theirs")); runCurrent()
        val active = assertNotNull(s.state.value.active)
        assertEquals("a-theirs", active.callId)
        assertEquals(CallPhase.INCOMING, active.phase)
        // Our call was cancelled, and the other phone is told.
        val end = b.sent.last()
        assertEquals("m-ours", end.callId)
        assertEquals(SignalAction.END, end.action)
        assertEquals(CallEndReason.CANCELLED.name, end.endReason)
        assertTrue(b.sent.none { it.action == SignalAction.BUSY })
    }

    @Test fun whenCallsCrossOurSmallerCallIdGoesOn() = runTest {
        val (s, b) = ready()
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest("a-ours", "1002", "first"))); runCurrent()
        b.events.onMessage("1002", message(SignalAction.INVITE, "m-theirs")); runCurrent()
        val active = assertNotNull(s.state.value.active)
        assertEquals("a-ours", active.callId)
        assertEquals(CallPhase.OUTGOING, active.phase)
        // Their call is declined busy; on their phone it's already cancelled, so the reply is ignored there.
        assertEquals(SignalAction.BUSY, b.sent.last().action)
        assertEquals("m-theirs", b.sent.last().callId)
    }

    @Test fun anInvitationFromSomeoneElseWhileCallingIsBusyWhateverItsCallId() = runTest {
        val (s, b) = ready()
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest("m-ours", "1002", "first"))); runCurrent()
        b.events.onMessage("1003", message(SignalAction.INVITE, "a-other")); runCurrent()
        assertEquals("m-ours", s.state.value.active?.callId)
        assertEquals(SignalAction.BUSY, b.sent.last().action)
    }
}
