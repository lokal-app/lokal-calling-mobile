@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package com.lokalapps.sdk.calling.internal.ringing

import com.lokalapps.sdk.calling.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import platform.CallKit.CXCallEndedReason
import platform.CallKit.CXCallEndedReasonFailed
import platform.CallKit.CXCallEndedReasonRemoteEnded
import platform.CallKit.CXCallEndedReasonUnanswered
import platform.CallKit.CXCallUpdate
import platform.CallKit.CXEndCallAction
import platform.CallKit.CXHandle
import platform.CallKit.CXHandleTypeGeneric
import platform.CallKit.CXSetHeldCallAction
import platform.CallKit.CXSetMutedCallAction
import platform.CallKit.CXStartCallAction
import platform.Foundation.NSError
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

internal class CallKitOutgoingTest {
    @Test fun anOutgoingCallIsStartedInCallKitAndFollowedUntilItEnds() = runTest {
        val native = Presentation()
        val alerts = alerts(native)
        val call = Call("followed")
        alerts.outgoing(call)
        runCurrent()
        val start = Start(native.started.single())
        alerts.started(start)
        assertEquals(true, start.fulfilled)
        assertEquals(1, native.updates, "CallKit is told the call can hold")
        call.phase(CallPhase.CONNECTING); runCurrent()
        assertEquals(1 to 0, native.connecting to native.connected)
        call.phase(CallPhase.IN_CALL); runCurrent()
        // A reconnect isn't a second connect.
        call.phase(CallPhase.RECONNECTING); runCurrent()
        call.phase(CallPhase.IN_CALL); runCurrent()
        assertEquals(1 to 1, native.connecting to native.connected)
        call.end(CallStatus.Ended(CallEndReason.REMOTE_HANGUP)); runCurrent()
        assertEquals(listOf(native.started.single() to CXCallEndedReasonRemoteEnded), native.ended)
    }

    @Test fun callKitHearsOfTheCallOnlyOnceItStartedIt() = runTest {
        val native = Presentation()
        val alerts = alerts(native)
        val call = Call("fast")
        alerts.outgoing(call)
        // A provider that skips straight to the call, before CallKit performed the start.
        call.phase(CallPhase.IN_CALL); runCurrent()
        assertEquals(0 to 0, native.connecting to native.connected)
        alerts.started(Start(native.started.single()))
        assertEquals(1 to 1, native.connecting to native.connected)
    }

    @Test fun theEndReasonFollowsHowTheCallEnded() = runTest {
        val ends = listOf(
            CallStatus.Ended(CallEndReason.NO_ANSWER) to CXCallEndedReasonUnanswered,
            CallStatus.Ended(CallEndReason.LOCAL_HANGUP) to CXCallEndedReasonRemoteEnded,
            CallStatus.Failed(CallingError(CallingErrorCode.PROVIDER_FAILURE, "It failed.")) to CXCallEndedReasonFailed,
        )
        for ((status, reason) in ends) {
            val native = Presentation()
            val alerts = alerts(native)
            val call = Call("ends")
            alerts.outgoing(call); runCurrent()
            alerts.started(Start(native.started.single()))
            call.end(status); runCurrent()
            assertEquals(listOf(reason), native.ended.map { it.second })
        }
    }

    @Test fun endFromCallKitHangsUpAndIsNotReportedBack() = runTest {
        val native = Presentation()
        val alerts = alerts(native)
        val call = Call("ended-there")
        alerts.outgoing(call); runCurrent()
        alerts.started(Start(native.started.single()))
        alerts.end(CXEndCallAction(native.started.single())); runCurrent()
        assertEquals(1, call.hangups)
        assertTrue(native.ended.isEmpty())
    }

    @Test fun aStartCallKitRefusesLeavesTheCallRunningInTheAppOnly() = runTest {
        val native = Presentation(refuse = true)
        val alerts = alerts(native)
        val call = Call("refused")
        alerts.outgoing(call); runCurrent()
        assertIs<CallStatus.Ongoing>(call.state.value.status)
        assertEquals(false, alerts.owns(native.started.single()))
        val late = Start(native.started.single())
        alerts.started(late)
        assertEquals(false, late.fulfilled)
        call.phase(CallPhase.IN_CALL); runCurrent()
        call.end(CallStatus.Ended(CallEndReason.REMOTE_HANGUP)); runCurrent()
        assertEquals(0, native.connecting + native.connected + native.ended.size)
    }

    @Test fun aCallThatEndedBeforeCallKitStartedItHasItsStartRefused() = runTest {
        val native = Presentation()
        val alerts = alerts(native)
        val call = Call("too-late")
        alerts.outgoing(call); runCurrent()
        call.end(CallStatus.Ended(CallEndReason.LOCAL_HANGUP)); runCurrent()
        val start = Start(native.started.single())
        alerts.started(start)
        assertEquals(false, start.fulfilled)
        assertTrue(native.ended.isEmpty())
    }

    @Test fun aResetHangsUpTheOutgoingCall() = runTest {
        val native = Presentation()
        val alerts = alerts(native)
        val call = Call("dropped")
        alerts.outgoing(call); runCurrent()
        alerts.started(Start(native.started.single()))
        alerts.reset(); runCurrent()
        assertEquals(1, call.hangups)
        assertTrue(native.ended.isEmpty(), "CallKit already dropped the call")
    }

    @Test fun aMuteFromCallKitIsAppliedOnceItSettles() = runTest {
        val native = Presentation()
        val (alerts, call) = started(native, inFront = false)
        alerts.mute(Mute(native.started.single(), true)); runCurrent()
        assertEquals(0, call.muteCommands, "Not before the burst settles")
        advanceTimeBy(501); runCurrent()
        assertEquals(listOf(true), call.muteCommandsMade)
        assertTrue(native.mutes.isEmpty(), "CallKit already knows")
    }

    @Test fun aBurstOfMutesFromCallKitThatEndsWhereTheCallIsChangesNothing() = runTest {
        val native = Presentation()
        val (alerts, call) = started(native, inFront = false)
        alerts.mute(Mute(native.started.single(), true))
        alerts.mute(Mute(native.started.single(), false))
        advanceTimeBy(501); runCurrent()
        assertEquals(0, call.muteCommands)
        assertTrue(native.mutes.isEmpty())
    }

    @Test fun aMuteFromCallKitWithTheAppInFrontIsLeftOutAndCallKitIsToldTheCallsMute() = runTest {
        val native = Presentation()
        val (alerts, call) = started(native, inFront = true)
        // The app unmuted, and a mute the provider made earlier comes back from CallKit.
        alerts.mute(Mute(native.started.single(), true))
        advanceTimeBy(501); runCurrent()
        assertEquals(0, call.muteCommands)
        assertEquals(false, call.state.value.microphoneMuted)
        assertEquals(listOf(false), native.mutes)
    }

    @Test fun aMuteMadeInTheAppIsToldToCallKitOnce() = runTest {
        val native = Presentation()
        val (alerts, call) = started(native, inFront = true)
        call.microphone.setMuted(true); runCurrent()
        assertEquals(listOf(true), native.mutes)
        // CallKit performs the request: its action comes back, and changes nothing.
        alerts.mute(Mute(native.started.single(), true))
        advanceTimeBy(501); runCurrent()
        assertEquals(listOf(true), native.mutes)
        assertEquals(listOf(true), call.muteCommandsMade, "Only the app's own")
    }

    @Test fun callKitIsToldOfAMuteOnlyOnceItStartedTheCall() = runTest {
        val native = Presentation()
        val alerts = alerts(native)
        val call = Call("muted-early")
        alerts.outgoing(call); runCurrent()
        call.microphone.setMuted(true); runCurrent()
        assertTrue(native.mutes.isEmpty())
        alerts.started(Start(native.started.single()))
        assertEquals(listOf(true), native.mutes)
    }

    @Test fun aChangeOfTheCallWhileCallKitsMuteSettlesDoesNotUndoTheMute() = runTest {
        val native = Presentation()
        val (alerts, call) = started(native, inFront = false)
        alerts.mute(Mute(native.started.single(), true))
        call.phase(CallPhase.IN_CALL); runCurrent()
        assertTrue(native.mutes.isEmpty(), "The call isn't muted yet, and CallKit isn't told so")
        advanceTimeBy(501); runCurrent()
        assertEquals(listOf(true), call.muteCommandsMade)
        assertTrue(native.mutes.isEmpty())
    }

    @Test fun aMuteFromCallKitThatTheProviderRefusesIsCorrectedInCallKit() = runTest {
        val native = Presentation()
        val (alerts, call) = started(native, inFront = false)
        call.refuseMute = true
        alerts.mute(Mute(native.started.single(), true))
        advanceTimeBy(501); runCurrent()
        assertEquals(listOf(true), call.muteCommandsMade)
        assertEquals(listOf(false), native.mutes, "CallKit's button shows the live microphone")
    }

    @Test fun aMuteCallKitDidNotTakeIsToldAgainAtTheNextChange() = runTest {
        val native = Presentation()
        val (_, call) = started(native, inFront = true)
        native.failRequests = true
        call.microphone.setMuted(true); runCurrent()
        assertEquals(listOf(true), native.mutes)
        native.failRequests = false
        call.phase(CallPhase.IN_CALL); runCurrent()
        assertEquals(listOf(true, true), native.mutes)
        call.phase(CallPhase.RECONNECTING); runCurrent()
        assertEquals(listOf(true, true), native.mutes, "Told once it was taken")
    }

    @Test fun aHoldFromCallKitStopsAnOlderResumeThatStillWaits() = runTest {
        val native = Presentation()
        val (alerts, call) = started(native, inFront = false)
        call.phase(CallPhase.IN_CALL); runCurrent()
        alerts.hold(CXSetHeldCallAction(native.started.single(), true)); runCurrent()
        // The user swaps to the call and away again before CallKit gives the audio session back.
        alerts.hold(CXSetHeldCallAction(native.started.single(), false)); runCurrent()
        alerts.hold(CXSetHeldCallAction(native.started.single(), true)); runCurrent()
        advanceTimeBy(3_000); runCurrent()
        assertTrue(call.state.value.onHold, "The newer hold stands")
        assertTrue(native.holds.isEmpty())
    }

    @Test fun aRequestToEndTheHoldThatCallKitRefusesIsMadeAgainAtTheNextResume() = runTest {
        val native = Presentation()
        val (alerts, call) = started(native, inFront = false)
        call.phase(CallPhase.IN_CALL); runCurrent()
        alerts.hold(CXSetHeldCallAction(native.started.single(), true)); runCurrent()
        native.failRequests = true
        call.hold(false); runCurrent()
        assertEquals(listOf(false), native.holds)
        native.failRequests = false
        call.hold(true); runCurrent()
        call.hold(false); runCurrent()
        assertEquals(listOf(false, false), native.holds)
    }

    @Test fun theSimulatorStartsNothingInCallKit() = runTest {
        val native = Presentation()
        val alerts = alerts(native, onSimulator = true)
        alerts.outgoing(Call("simulator")); runCurrent()
        assertTrue(native.started.isEmpty())
    }

    @Test fun aCallResumedWhileCallKitHoldsItAsksCallKitToEndTheHoldOnce() = runTest {
        val native = Presentation()
        val (alerts, call) = started(native, inFront = false)
        call.phase(CallPhase.IN_CALL); runCurrent()
        alerts.hold(CXSetHeldCallAction(native.started.single(), true)); runCurrent()
        assertTrue(call.state.value.onHold)
        assertTrue(native.holds.isEmpty(), "CallKit asked for the hold itself")

        // The other call ended, and the runtime resumed the call.
        call.hold(false); runCurrent()
        assertEquals(listOf(false), native.holds)
        // A provider may hold again for the microphone, then resume: CallKit isn't asked twice.
        call.hold(true); runCurrent()
        call.hold(false); runCurrent()
        assertEquals(listOf(false), native.holds)
    }

    @Test fun aResumeFromCallKitAsksForNothing() = runTest {
        val native = Presentation()
        val (alerts, call) = started(native, inFront = false)
        call.phase(CallPhase.IN_CALL); runCurrent()
        alerts.hold(CXSetHeldCallAction(native.started.single(), true)); runCurrent()
        alerts.hold(CXSetHeldCallAction(native.started.single(), false)); runCurrent()
        assertTrue(call.state.value.onHold, "Not before CallKit gives the audio session back")
        alerts.audioSession(active = true); runCurrent()
        assertFalse(call.state.value.onHold)
        assertTrue(native.holds.isEmpty())
    }

    @Test fun aResumeFromCallKitGoesAheadIfTheAudioSessionNeverComesBack() = runTest {
        val native = Presentation()
        val (alerts, call) = started(native, inFront = false)
        call.phase(CallPhase.IN_CALL); runCurrent()
        alerts.hold(CXSetHeldCallAction(native.started.single(), true)); runCurrent()
        alerts.hold(CXSetHeldCallAction(native.started.single(), false))
        advanceTimeBy(2_999); runCurrent()
        assertTrue(call.state.value.onHold)
        advanceTimeBy(1); runCurrent()
        assertFalse(call.state.value.onHold)
    }

    @Test fun aResumeFromCallKitThatTheCallRefusesPutsCallKitsHoldBack() = runTest {
        val native = Presentation()
        val (alerts, call) = started(native, inFront = false)
        call.phase(CallPhase.IN_CALL); runCurrent()
        alerts.hold(CXSetHeldCallAction(native.started.single(), true)); runCurrent()
        call.refuseResume = true
        alerts.hold(CXSetHeldCallAction(native.started.single(), false)); runCurrent()
        alerts.audioSession(active = true); runCurrent()
        assertTrue(call.state.value.onHold)
        assertEquals(listOf(true), native.holds)
    }

    @Test fun aResumeRefusedBecauseTheCallEndedAsksForNothing() = runTest {
        val native = Presentation()
        val (alerts, call) = started(native, inFront = false)
        call.phase(CallPhase.IN_CALL); runCurrent()
        alerts.hold(CXSetHeldCallAction(native.started.single(), true)); runCurrent()
        call.refuseResume = true
        alerts.hold(CXSetHeldCallAction(native.started.single(), false)); runCurrent()
        call.end(CallStatus.Ended(CallEndReason.REMOTE_HANGUP))
        alerts.audioSession(active = true); runCurrent()
        assertTrue(native.holds.isEmpty())
    }

    // Seen on an iPhone 15 Pro with Agora: after a swap back, the other side ended the mobile call, and the call stayed silent.
    @Test fun aCallStillHeldAfterTheOtherCallEndsIsHeldAndResumedThroughCallKit() = runTest {
        val native = Presentation()
        val (alerts, call) = started(native, inFront = false)
        call.phase(CallPhase.IN_CALL); runCurrent()
        otherCall.value = true; runCurrent()
        // The provider holds the call by itself, for its microphone. CallKit shows it as active.
        call.hold(true); runCurrent()
        otherCall.value = false; runCurrent()
        advanceTimeBy(1_499); runCurrent()
        assertTrue(native.holds.isEmpty())
        advanceTimeBy(1); runCurrent()
        assertEquals(listOf(true), native.holds)
        // CallKit performs the hold, and is then asked to resume.
        alerts.hold(CXSetHeldCallAction(native.started.single(), true)); runCurrent()
        assertEquals(listOf(true, false), native.holds)
    }

    @Test fun aHoldThatCallKitPerformsLateIsStillFollowedByTheResume() = runTest {
        val native = Presentation()
        val (alerts, call) = started(native, inFront = false)
        call.phase(CallPhase.IN_CALL); runCurrent()
        otherCall.value = true; runCurrent()
        call.hold(true); runCurrent()
        otherCall.value = false; runCurrent()
        advanceTimeBy(60_000); runCurrent()
        assertEquals(listOf(true), native.holds)
        alerts.hold(CXSetHeldCallAction(native.started.single(), true)); runCurrent()
        assertEquals(listOf(true, false), native.holds)
    }

    @Test fun aSecondCallThatEndsWhileCallKitsHoldIsAwaitedAsksForNoSecondHold() = runTest {
        val native = Presentation()
        val (alerts, call) = started(native, inFront = false)
        call.phase(CallPhase.IN_CALL); runCurrent()
        call.hold(true); runCurrent()
        repeat(2) {
            otherCall.value = true; runCurrent()
            otherCall.value = false; runCurrent()
            advanceTimeBy(1_500); runCurrent()
        }
        assertEquals(listOf(true), native.holds)
        alerts.hold(CXSetHeldCallAction(native.started.single(), true)); runCurrent()
        assertEquals(listOf(true, false), native.holds)
    }

    @Test fun aHandBackOvertakenByAnotherCallWaitsForThatCallToEnd() = runTest {
        val native = Presentation()
        val (alerts, call) = started(native, inFront = false)
        call.phase(CallPhase.IN_CALL); runCurrent()
        otherCall.value = true; runCurrent()
        call.hold(true); runCurrent()
        otherCall.value = false; runCurrent()
        advanceTimeBy(1_500); runCurrent()
        // Another call is answered before CallKit performs the hold: no resume, CallKit's hold is right now.
        otherCall.value = true; runCurrent()
        alerts.hold(CXSetHeldCallAction(native.started.single(), true)); runCurrent()
        assertEquals(listOf(true), native.holds)
        // That call ends, and nothing else resumes this one: CallKit is asked to.
        otherCall.value = false; runCurrent()
        advanceTimeBy(1_500); runCurrent()
        assertEquals(listOf(true, false), native.holds)
    }

    @Test fun aCallThatResumedWhenTheOtherCallEndedIsLeftAlone() = runTest {
        val native = Presentation()
        val (_, call) = started(native, inFront = false)
        call.phase(CallPhase.IN_CALL); runCurrent()
        otherCall.value = true; runCurrent()
        call.hold(true); runCurrent()
        otherCall.value = false; runCurrent()
        call.hold(false); runCurrent()
        advanceTimeBy(10_000); runCurrent()
        assertTrue(native.holds.isEmpty())
    }

    @Test fun aCallCallKitNeverHoldsIsNotAskedToResume() = runTest {
        val native = Presentation()
        val (_, call) = started(native, inFront = false)
        call.phase(CallPhase.IN_CALL); runCurrent()
        otherCall.value = true; runCurrent()
        call.hold(true); runCurrent()
        otherCall.value = false; runCurrent()
        advanceTimeBy(10_000); runCurrent()
        assertEquals(listOf(true), native.holds)
    }

    @Test fun aCallThatEndsWhileHeldAsksForNothing() = runTest {
        val native = Presentation()
        val (alerts, call) = started(native, inFront = false)
        call.phase(CallPhase.IN_CALL); runCurrent()
        alerts.hold(CXSetHeldCallAction(native.started.single(), true)); runCurrent()
        call.end(CallStatus.Ended(CallEndReason.REMOTE_HANGUP)); runCurrent()
        assertTrue(native.holds.isEmpty())
    }

    /** Whether the user is on an answered call outside the SDK. */
    private val otherCall = MutableStateFlow(false)

    private fun TestScope.alerts(native: Presentation, onSimulator: Boolean = false, inFront: Boolean = true) = IosCallAlerts(
        otherCallAnswered = { otherCall },
        scope = backgroundScope, suppliedPresentation = native, onSimulator = onSimulator,
        inForeground = { inFront }, options = { CallingOptions() },
        setOnHold = { call, onHold ->
            if (!onHold && (call as Call).refuseResume) CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "Not now."))
            else { (call as Call).hold(onHold); CommandResult.Accepted }
        },
    )

    /** An outgoing call CallKit has started. */
    private fun TestScope.started(native: Presentation, inFront: Boolean): Pair<IosCallAlerts, Call> {
        val alerts = alerts(native, inFront = inFront)
        val call = Call("muting")
        alerts.outgoing(call); runCurrent()
        alerts.started(Start(native.started.single()))
        return alerts to call
    }

    /** A real action: Kotlin can't subclass this one, so its reply isn't recorded. */
    private fun Mute(uuid: NSUUID, muted: Boolean) = CXSetMutedCallAction(uuid, muted)

    /** Records the reply: an action made outside a CallKit transaction can't be replied to for real. */
    private class Start(uuid: NSUUID) : CXStartCallAction(uuid, CXHandle(CXHandleTypeGeneric, "test")) {
        var fulfilled: Boolean? = null
        override fun fulfill() { fulfilled = true }
        override fun fail() { fulfilled = false }
    }

    private class Presentation(private val refuse: Boolean = false) : CallKitPresentation {
        val started = mutableListOf<NSUUID>()
        val ended = mutableListOf<Pair<NSUUID, CXCallEndedReason>>()
        var updates = 0
        var connecting = 0
        var connected = 0
        val mutes = mutableListOf<Boolean>()
        /** CallKit refuses the requests made of it. */
        var failRequests = false
        private fun reply() = if (failRequests) NSError.errorWithDomain("test", 2, null) else null
        override fun mute(uuid: NSUUID, muted: Boolean, completion: (NSError?) -> Unit) { mutes += muted; completion(reply()) }
        val holds = mutableListOf<Boolean>()
        override fun hold(uuid: NSUUID, onHold: Boolean, completion: (NSError?) -> Unit) { holds += onHold; completion(reply()) }
        override fun configure(look: CallKitLook) {}
        override fun incoming(uuid: NSUUID, update: CXCallUpdate, completion: (NSError?) -> Unit) {}
        override fun ended(uuid: NSUUID, reason: CXCallEndedReason) { ended += uuid to reason }
        override fun update(uuid: NSUUID, update: CXCallUpdate) { updates++ }
        override fun start(uuid: NSUUID, handle: CXHandle, completion: (NSError?) -> Unit) {
            started += uuid
            completion(if (refuse) NSError.errorWithDomain("test", 1, null) else null)
        }
        override fun connecting(uuid: NSUUID) { connecting++ }
        override fun connected(uuid: NSUUID) { connected++ }
    }

    private class Call(id: String) : CallHandle {
        override val context = CallContext(id, com.lokalapps.sdk.calling.Call(CallingProvider.AGORA, JsonObject(emptyMap())), CallDirection.OUTGOING)
        override val state = MutableStateFlow(CallState(CallStatus.Ongoing(CallPhase.OUTGOING)))
        val muteCommandsMade = mutableListOf<Boolean>()
        val muteCommands get() = muteCommandsMade.size
        /** The provider refuses to mute or unmute. */
        var refuseMute = false
        /** The call refuses to resume. */
        var refuseResume = false
        override val microphone = object : CallMicrophone {
            override suspend fun setMuted(muted: Boolean): CommandResult {
                muteCommandsMade += muted
                if (refuseMute) return CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "Not joined."))
                state.value = state.value.copy(microphoneMuted = muted)
                return CommandResult.Accepted
            }
            override suspend fun toggle() = setMuted(!state.value.microphoneMuted)
        }
        override val audio = object : CallAudio {
            override suspend fun select(route: AudioRoute) = CommandResult.Accepted
        }
        var hangups = 0
        fun hold(onHold: Boolean) { state.value = state.value.copy(onHold = onHold) }
        fun phase(phase: CallPhase) { state.value = state.value.copy(status = CallStatus.Ongoing(phase)) }
        fun end(status: CallStatus) { state.value = state.value.copy(status = status) }
        override suspend fun accept(): CommandResult = CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "An outgoing call can't be answered."))
        override suspend fun reject(): CommandResult = CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "An outgoing call can't be declined."))
        override suspend fun hangup(): CommandResult {
            hangups++
            end(CallStatus.Ended(CallEndReason.LOCAL_HANGUP))
            return CommandResult.Accepted
        }
    }
}
