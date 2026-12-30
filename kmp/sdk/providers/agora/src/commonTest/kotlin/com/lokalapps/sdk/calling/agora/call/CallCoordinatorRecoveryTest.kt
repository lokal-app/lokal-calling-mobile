package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.agora.signaling.*

import com.lokalapps.sdk.calling.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CallCoordinatorRecoveryTest : CallCoordinatorTestBase() {
    @Test fun configuredPeerDetectionIsCapturedOnJoinAndCountsTowardTheRecoveryDeadline() = runTest {
        val settings = ConnectRequest.fromJson("""{"providers":[],"settings":{"disconnect_detection_timeout_millis":5000}}""").settings
        val (s, b) = ready(config.copy(options = config.options.with(settings)))
        val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        assertEquals(5_000L, b.joinedPeerOfflineMillis)
        val next = ConnectRequest.fromJson("""{"providers":[],"settings":{"disconnect_detection_timeout_millis":1000}}""").settings
        s.useOptions(config.options.with(next))
        b.events.onRemoteLeft(id, "1002", dropped = true); runCurrent()
        assertEquals(CallPhase.RECONNECTING, s.state.value.active?.phase)
        advanceTimeBy(24_999); runCurrent()
        assertNotNull(s.state.value.active)
        advanceTimeBy(2); runCurrent()
        assertEquals(CallingErrorCode.CONNECTION_LOST, assertIs<SessionCallState.Failed>(s.callState.value).error.code)
    }

    @Test fun droppedAudioShowsReconnectingKeepsControlsAndComesBackWithTheSameDuration() = runTest {
        var elapsed = 0L
        val clock = object : CallClock {
            override fun wallMillis() = 1_000L
            override fun elapsedMillis() = elapsed
        }
        val (s, b) = ready(clock = clock)
        val id = accepted(s, b)
        b.events.onAudioReconnecting(id); runCurrent()
        assertEquals(CallPhase.CONNECTING, s.state.value.active?.phase) // Only a connected call can be reconnecting.
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); b.events.onAudioConnected(id); runCurrent()
        assertEquals(CallPhase.IN_CALL, s.state.value.active?.phase)
        elapsed = 3_000
        b.events.onAudioReconnecting("old-call"); runCurrent()
        assertEquals(CallPhase.IN_CALL, s.state.value.active?.phase)
        b.events.onAudioReconnecting(id); runCurrent()
        assertEquals(CallPhase.RECONNECTING, s.state.value.active?.phase)
        assertIs<CommandResult.Accepted>(s.setMicrophoneMuted(id, true))
        elapsed = 6_000
        b.events.onAudioConnected(id); runCurrent()
        assertEquals(CallPhase.IN_CALL, s.state.value.active?.phase)
        s.hangup(id)
        assertEquals(6, assertIs<SessionCallState.Ended>(s.callState.value).durationSeconds)
    }

    @Test fun audioThatNeverComesBackFailsWithConnectionLost() = runTest {
        val (s, b) = ready()
        val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        b.events.onAudioReconnecting(id); runCurrent()
        b.events.onFailure(CallingError(CallingErrorCode.CONNECTION_LOST, "Audio connection lost."), id); runCurrent()
        assertEquals(CallingErrorCode.CONNECTION_LOST, assertIs<SessionCallState.Failed>(s.callState.value).error.code)
        assertNull(s.state.value.active)
    }

    @Test fun aTakenMicrophoneHoldsTheCallWithNoLimitUntilItComesBack() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); b.events.onAudioConnected(id); runCurrent()
        b.events.onMicrophoneFailed(id, 3); runCurrent()
        assertEquals(true, s.state.value.active?.onHold)
        assertTrue(b.currentHeld)
        advanceTimeBy(10 * 60_000); runCurrent()
        assertEquals(CallPhase.IN_CALL, s.state.value.active?.phase)
        b.events.onMicrophoneBack(id); runCurrent()
        assertEquals(false, s.state.value.active?.onHold)
        assertFalse(b.currentHeld)
    }

    @Test fun aPhoneCallHoldsTheCallAndAMuteWaitsForTheResume() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); b.events.onAudioConnected(id); runCurrent()
        assertIs<CommandResult.Accepted>(s.setOnHold(id, true))
        assertTrue(b.currentHeld)
        assertIs<CommandResult.Accepted>(s.setMicrophoneMuted(id, true))
        assertEquals(true, s.state.value.active?.microphoneMuted)
        assertFalse(b.currentMuted) // Nothing is sent while held; the mute applies on resuming.
        assertIs<CommandResult.Accepted>(s.setOnHold(id, false))
        assertFalse(b.currentHeld)
        assertEquals(false, s.state.value.active?.onHold)
        // Off while held, so the other call's app gets the microphone; on again to resume.
        assertEquals(listOf(false, true), b.microphoneSwitches)
    }

    @Test fun aRefusedMicrophoneKeepsTheCallHeldUntilItComesBack() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); b.events.onAudioConnected(id); runCurrent()
        s.setOnHold(id, true)
        b.microphoneOnRefused = true
        assertIs<CommandResult.Accepted>(s.setOnHold(id, false))
        assertEquals(true, s.state.value.active?.onHold)
        assertEquals(CallPhase.IN_CALL, s.state.value.active?.phase)
        b.events.onMicrophoneBack(id); runCurrent()
        assertEquals(false, s.state.value.active?.onHold)
    }

    @Test fun theCallStaysHeldUntilEveryCauseClears() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); b.events.onAudioConnected(id); runCurrent()
        s.setOnHold(id, true)
        b.events.onMicrophoneFailed(id, 8); runCurrent()
        s.setOnHold(id, false)
        assertEquals(true, s.state.value.active?.onHold)
        b.events.onMicrophoneBack(id); runCurrent()
        assertEquals(false, s.state.value.active?.onHold)
    }

    // Seen on a Redmi Note 10 Pro: a phone call took the microphone, then Agora reported reasons 3 and 1.
    @Test fun aPhoneCallsTakenMicrophoneHoldsForAnyReasonAndStartsAgainAfter() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); b.events.onAudioConnected(id); runCurrent()
        s.setOnHold(id, true)
        b.events.onMicrophoneFailed(id, 3); b.events.onMicrophoneFailed(id, 1); runCurrent()
        assertEquals(CallPhase.IN_CALL, s.state.value.active?.phase)
        s.setOnHold(id, false)
        assertEquals(listOf(false, true), b.microphoneSwitches)
        assertEquals(true, s.state.value.active?.onHold)
        b.events.onMicrophoneBack(id); runCurrent()
        assertEquals(false, s.state.value.active?.onHold)
    }

    // Seen on an Android 11 emulator: after an answered phone call ended, Agora never said the microphone was back.
    @Test fun theCallResumesWhenAgoraNeverSaysTheMicrophoneIsBack() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); b.events.onAudioConnected(id); runCurrent()
        b.events.onMicrophoneFailed(id, 8); runCurrent()
        s.setOnHold(id, true)
        s.setOnHold(id, false)
        advanceTimeBy(6_000 - 1); runCurrent()
        assertEquals(true, s.state.value.active?.onHold)
        advanceTimeBy(1); runCurrent()
        assertEquals(false, s.state.value.active?.onHold)
        assertEquals(false, b.currentHeld)
    }

    @Test fun aMicrophoneThatFailsRightAfterThatEndsTheCall() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); b.events.onAudioConnected(id); runCurrent()
        b.events.onMicrophoneFailed(id, 8); runCurrent()
        s.setOnHold(id, true)
        s.setOnHold(id, false)
        advanceTimeBy(6_000); runCurrent()
        b.events.onMicrophoneFailed(id, 1); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_FAILURE, assertIs<SessionCallState.Failed>(s.callState.value).error.code)
    }

    @Test fun aBusyMicrophoneRightAfterThatHoldsTheCallAgain() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); b.events.onAudioConnected(id); runCurrent()
        b.events.onMicrophoneFailed(id, 8); runCurrent()
        s.setOnHold(id, true)
        s.setOnHold(id, false)
        advanceTimeBy(6_000); runCurrent()
        b.events.onMicrophoneFailed(id, 3); runCurrent()
        assertEquals(true, s.state.value.active?.onHold)
        b.events.onMicrophoneBack(id); runCurrent()
        assertEquals(false, s.state.value.active?.onHold)
    }

    @Test fun aMicrophoneStillTakenAfterTheOtherCallKeepsTheCallHeld() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); b.events.onAudioConnected(id); runCurrent()
        b.events.onMicrophoneFailed(id, 8); runCurrent()
        s.setOnHold(id, true)
        s.setOnHold(id, false)
        b.events.onMicrophoneFailed(id, 3); runCurrent()
        advanceTimeBy(6_000 * 2); runCurrent()
        assertEquals(true, s.state.value.active?.onHold)
    }

    // Seen on an iPhone 15 Pro under CallKit: after a swap back from a held phone call, Agora's audio is interrupted
    // and can't start again until the phone call ends.
    @Test fun aCallHeldForTheMicrophoneAloneIsReportedOnceAfterAWhile() = runTest {
        val log = com.lokalapps.sdk.core.testkit.RecordingLogger().also { com.lokalapps.sdk.core.logging.Log.setLogger(it) }
        try {
            val (s, b) = ready(); val id = accepted(s, b)
            b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); b.events.onAudioConnected(id); runCurrent()
            s.setOnHold(id, true)
            s.setOnHold(id, false)
            b.events.onMicrophoneFailed(id, 8); runCurrent()
            advanceTimeBy(4_000); runCurrent()
            b.events.onMicrophoneFailed(id, 3); runCurrent()
            advanceTimeBy(4_000 - 1); runCurrent()
            assertEquals(emptyList(), stuckReports(log))
            advanceTimeBy(1); runCurrent()
            val report = stuckReports(log).single()
            assertEquals(listOf(id, "3", "true", "agora"), listOf("call_id", "code", "after_other_call", "provider").map { report.extras[it] })
            advanceTimeBy(60_000); runCurrent()
            assertEquals(1, stuckReports(log).size)
            assertEquals(true, s.state.value.active?.onHold)
        } finally {
            com.lokalapps.sdk.core.logging.Log.setLogger(null)
        }
    }

    @Test fun aMicrophoneHoldThatEndsInTimeOrSharesTheHoldIsNotReported() = runTest {
        val log = com.lokalapps.sdk.core.testkit.RecordingLogger().also { com.lokalapps.sdk.core.logging.Log.setLogger(it) }
        try {
            val (s, b) = ready(); val id = accepted(s, b)
            b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); b.events.onAudioConnected(id); runCurrent()
            // The microphone comes back in time.
            b.events.onMicrophoneFailed(id, 8); runCurrent()
            advanceTimeBy(7_000); runCurrent()
            b.events.onMicrophoneBack(id); runCurrent()
            advanceTimeBy(60_000); runCurrent()
            // Another call holds the call too: that hold is expected.
            b.events.onMicrophoneFailed(id, 8); runCurrent()
            advanceTimeBy(7_000); runCurrent()
            s.setOnHold(id, true)
            advanceTimeBy(60_000); runCurrent()
            // The call resumes without Agora's word, before the report is due.
            s.setOnHold(id, false)
            advanceTimeBy(60_000); runCurrent()
            assertEquals(false, s.state.value.active?.onHold)
            assertEquals(emptyList(), stuckReports(log))
        } finally {
            com.lokalapps.sdk.core.logging.Log.setLogger(null)
        }
    }

    private fun stuckReports(log: com.lokalapps.sdk.core.testkit.RecordingLogger) =
        log.entries.filter { it.level == com.lokalapps.sdk.core.testkit.RecordingLogger.Level.NON_FATAL && it.extras["event"] == "microphone_hold_stuck" }

    @Test fun aRefusedMicrophoneStopsAnEarlierWaitFromResumingTheCall() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); b.events.onAudioConnected(id); runCurrent()
        b.events.onMicrophoneFailed(id, 8); runCurrent()
        s.setOnHold(id, true)
        s.setOnHold(id, false)
        b.microphoneOnRefused = true
        s.setOnHold(id, false)
        advanceTimeBy(6_000 * 2); runCurrent()
        assertEquals(true, s.state.value.active?.onHold)
    }

    @Test fun aMicrophoneFailureWithNoPhoneCallEndsTheCall() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); b.events.onAudioConnected(id); runCurrent()
        b.events.onMicrophoneFailed(id, 1); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_FAILURE, assertIs<SessionCallState.Failed>(s.callState.value).error.code)
    }

    @Test fun holdingTellsTheOtherPhoneAndResumingToo() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); b.events.onAudioConnected(id); runCurrent()
        b.sent.clear()
        s.setOnHold(id, true)
        b.events.onMicrophoneFailed(id, 3); runCurrent() // Already held: nothing more to tell.
        s.setOnHold(id, false)
        b.events.onMicrophoneBack(id); runCurrent()
        assertEquals(listOf(SignalAction.HOLD, SignalAction.RESUME), b.sent.map { it.action })
        assertTrue(b.sent.all { it.callId == id })
    }

    @Test fun theOtherPhonesHoldShowsUntilItResumes() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); b.events.onAudioConnected(id); runCurrent()
        // Not from this call's peer: ignored.
        b.events.onMessage("1009", message(SignalAction.HOLD, id)); runCurrent()
        assertEquals(false, s.state.value.active?.peerOnHold)
        b.events.onMessage("1002", message(SignalAction.HOLD, id)); runCurrent()
        assertEquals(true, s.state.value.active?.peerOnHold)
        assertEquals(CallPhase.IN_CALL, s.state.value.active?.phase)
        b.events.onMessage("1002", message(SignalAction.RESUME, id)); runCurrent()
        assertEquals(false, s.state.value.active?.peerOnHold)
    }

    @Test fun theOtherPhonesLostConnectionShowsOverItsHold() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); b.events.onAudioConnected(id); runCurrent()
        b.events.onMessage("1002", message(SignalAction.HOLD, id)); runCurrent()
        assertEquals(PeerStatus.ON_HOLD, assertIs<SessionCallState.Ongoing>(s.callState.value).peer)
        b.events.onRemoteLeft(id, "1002", dropped = true); runCurrent()
        assertEquals(PeerStatus.RECONNECTING, assertIs<SessionCallState.Ongoing>(s.callState.value).peer)
        // Back, and still on hold.
        b.events.onRemoteJoined(id, "1002"); runCurrent()
        assertEquals(PeerStatus.ON_HOLD, assertIs<SessionCallState.Ongoing>(s.callState.value).peer)
    }

    @Test fun aSignalingFailureDuringACallKeepsTheCallAndClosesAfterIt() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); b.events.onAudioConnected(id); runCurrent()
        val expired = CallingError(CallingErrorCode.CREDENTIAL_FAILURE, "Signaling token is invalid or expired.", "17")
        b.events.onFailure(expired, null); runCurrent()
        assertEquals(CallPhase.IN_CALL, s.state.value.active?.phase)
        assertEquals(ConnectionState.RECONNECTING, s.state.value.connection)
        assertEquals(0, b.disconnects)
        s.hangup(id); runCurrent()
        assertNull(s.state.value.active)
        assertEquals(ConnectionState.DISCONNECTED, s.state.value.connection)
        assertEquals(expired, s.state.value.connectionError)
        assertEquals(1, b.disconnects)
    }

    @Test fun aSignalingFailureBeforeTheCallIsUpStillEndsIt() = runTest {
        val (s, b) = ready()
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first"))); runCurrent()
        b.events.onFailure(CallingError(CallingErrorCode.CONNECTION_LOST, "Signaling disconnected.", "0"), null); runCurrent()
        assertNull(s.state.value.active)
        assertEquals(ConnectionState.DISCONNECTED, s.state.value.connection)
        assertEquals(1, b.disconnects)
    }

    @Test fun onlyACallInProgressCanBeHeld() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        assertIs<CommandResult.Rejected>(s.setOnHold(id, true))
        assertFalse(b.currentHeld)
    }

    @Test fun peerDepartureDoesNotClaimAnIntentionalHangup() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        b.events.onRemoteLeft(id, "1003"); runCurrent()
        assertNotNull(s.state.value.active)
        b.events.onRemoteLeft(id, "1002"); runCurrent()
        // Their END message may still be on its way, so the call waits briefly before ending.
        assertNotNull(s.state.value.active)
        advanceTimeBy(2_001); runCurrent()
        assertNull(s.state.value.active)
        assertNull(s.state.value.error)
        assertEquals(CallEndReason.UNKNOWN, s.state.value.lastEndReason)
    }

    @Test fun aPeerWhoRejoinsDuringTheWaitKeepsTheCallGoing() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        b.events.onRemoteLeft(id, "1002"); runCurrent()
        advanceTimeBy(1_000); runCurrent()
        // Their audio comes back before the 2-second wait ends.
        b.events.onRemoteJoined(id, "1002"); runCurrent()
        advanceTimeBy(5_000); runCurrent()
        assertEquals(CallPhase.IN_CALL, s.state.value.active?.phase)
        // Duration counts again, the short gap included.
        assertEquals(6, s.durationSeconds)
        // Leaving again starts a fresh wait.
        b.events.onRemoteLeft(id, "1002"); runCurrent()
        advanceTimeBy(1_999); runCurrent()
        assertNotNull(s.state.value.active)
        advanceTimeBy(2); runCurrent()
        assertNull(s.state.value.active)
        assertEquals(CallEndReason.UNKNOWN, s.state.value.lastEndReason)
    }

    @Test fun hangUpThatArrivesJustAfterThePeerLeavesKeepsItsReason() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        advanceTimeBy(5_001); runCurrent()
        // Audio reports the peer gone before their END message arrives by signaling.
        b.events.onRemoteLeft(id, "1002"); runCurrent()
        advanceTimeBy(1_000); runCurrent()
        val end = Signal(id, SignalAction.END, "first", 31_000, endReason = CallEndReason.LOCAL_HANGUP.name)
        b.events.onMessage("1002", Json.encodeToString(end)); runCurrent()
        assertEquals(CallEndReason.REMOTE_HANGUP, s.state.value.lastEndReason)
        // Duration stopped when the peer left, not when their message arrived.
        assertEquals(5, assertIs<SessionCallState.Ended>(s.callState.value).durationSeconds)
    }

    @Test fun aDroppedPeerIsWaitedForUntilTheWindowEnds() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        b.events.onRemoteLeft(id, "1002", dropped = true); runCurrent()
        val waiting = assertIs<SessionCallState.Ongoing>(s.callState.value)
        assertEquals(CallPhase.RECONNECTING, waiting.phase)
        assertEquals(PeerStatus.RECONNECTING, waiting.peer)
        // Agora noticed after 10 s of silence, so 20 s of the 30 s window are left.
        advanceTimeBy(19_999); runCurrent()
        assertEquals(CallPhase.RECONNECTING, s.state.value.active?.phase)
        advanceTimeBy(2); runCurrent()
        assertNull(s.state.value.active)
        assertEquals(CallingError(CallingErrorCode.CONNECTION_LOST, "The other phone lost its connection."), s.state.value.error)
    }

    @Test fun aDroppedPeerWhoComesBackKeepsTheCallGoing() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        val connectedAt = assertNotNull(assertIs<SessionCallState.Ongoing>(s.callState.value).connectedAtMillis)
        b.events.onRemoteLeft(id, "1002", dropped = true); runCurrent()
        advanceTimeBy(15_000); runCurrent()
        b.events.onRemoteJoined(id, "1002"); runCurrent()
        val back = assertIs<SessionCallState.Ongoing>(s.callState.value)
        assertEquals(CallPhase.IN_CALL, back.phase)
        assertEquals(PeerStatus.NONE, back.peer)
        assertEquals(connectedAt, back.connectedAtMillis, "A reconnect keeps the connection time")
        advanceTimeBy(60_000); runCurrent()
        assertEquals(CallPhase.IN_CALL, s.state.value.active?.phase)
    }

    @Test fun thisPhonesDroppedConnectionIsWaitedForUntilTheWindowEnds() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        b.events.onAudioReconnecting(id); runCurrent()
        val waiting = assertIs<SessionCallState.Ongoing>(s.callState.value)
        assertEquals(CallPhase.RECONNECTING, waiting.phase)
        assertEquals(PeerStatus.NONE, waiting.peer)
        // Agora's warning after 10 s doesn't end the call, nor restart the wait.
        advanceTimeBy(10_000); b.events.onAudioReconnecting(id); runCurrent()
        advanceTimeBy(19_999); runCurrent()
        assertEquals(CallPhase.RECONNECTING, s.state.value.active?.phase)
        advanceTimeBy(2); runCurrent()
        assertEquals(CallingError(CallingErrorCode.CONNECTION_LOST, "Audio connection lost."), s.state.value.error)
        assertEquals(SignalAction.END, b.sent.last().action)
    }

    @Test fun thisPhoneReconnectingInTimeKeepsTheCallGoing() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        b.events.onAudioReconnecting(id); runCurrent()
        advanceTimeBy(25_000); b.events.onAudioConnected(id); runCurrent()
        assertEquals(CallPhase.IN_CALL, s.state.value.active?.phase)
        advanceTimeBy(60_000); runCurrent()
        assertEquals(CallPhase.IN_CALL, s.state.value.active?.phase)
    }

    @Test fun aPhoneBackFromADropAsksWhetherTheCallGoesOnAndEndsOnTheAnswer() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        // Signaling alone drops and comes back: one CHECK.
        b.events.onSignalingReconnecting(); b.events.onReady(); runCurrent()
        assertEquals(SignalAction.CHECK, b.sent.last().action)
        assertEquals("1002", b.sentTo.last())
        // Both drop; Signaling comes back first. The CHECK waits for the audio too.
        val before = b.sent.size
        b.events.onSignalingReconnecting(); b.events.onAudioReconnecting(id); runCurrent()
        b.events.onReady(); runCurrent()
        assertEquals(before, b.sent.size)
        b.events.onAudioConnected(id); runCurrent()
        assertEquals(listOf(SignalAction.CHECK), b.sent.drop(before).map { it.action })
        // The other phone ended the call while this one was away.
        b.events.onMessage("1002", Json.encodeToString(Signal(id, SignalAction.END, "first", 31_000, endReason = "UNKNOWN"))); runCurrent()
        assertNull(s.state.value.active)
        assertEquals(CallEndReason.UNKNOWN, assertIs<SessionCallState.Ended>(s.callState.value).reason)
    }

    @Test fun aCheckIsAnsweredWithTheFirstEndOrNothingWhileTheCallGoesOn() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        val before = b.sent.size
        b.events.onMessage("1002", message(SignalAction.CHECK, id)); runCurrent()
        assertEquals(before, b.sent.size)
        assertEquals(CallPhase.IN_CALL, s.state.value.active?.phase)
        s.hangup(id)
        assertEquals(CallEndReason.LOCAL_HANGUP.name, b.sent.last().endReason)
        b.events.onMessage("1002", message(SignalAction.CHECK, id)); runCurrent()
        val answer = b.sent.last()
        assertEquals(Signal(id, SignalAction.END, "first", 31_000, endReason = CallEndReason.LOCAL_HANGUP.name), answer)
        assertEquals("1002", b.sentTo.last())
        // Forgotten after two minutes, or never known: END with no reason, to whoever asked.
        advanceTimeBy(120_001); runCurrent()
        b.events.onMessage("1002", message(SignalAction.CHECK, id)); runCurrent()
        assertNull(b.sent.last().endReason)
        b.events.onMessage("1003", message(SignalAction.CHECK, "never-here")); runCurrent()
        assertEquals(Signal("never-here", SignalAction.END, "first", 31_000), b.sent.last())
        assertEquals("1003", b.sentTo.last())
    }

    @Test fun bothPhonesDroppingShareOneWindow() = runTest {
        val (s, b) = ready(config.copy(options = config.options.copy(reconnectTimeoutMillis = 40_000))); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        b.events.onAudioReconnecting(id); runCurrent()
        advanceTimeBy(12_000); b.events.onRemoteLeft(id, "1002", dropped = true); runCurrent()
        // This phone comes back; the other is still away, so the call keeps waiting.
        advanceTimeBy(3_000); b.events.onAudioConnected(id); runCurrent()
        val waiting = assertIs<SessionCallState.Ongoing>(s.callState.value)
        assertEquals(CallPhase.RECONNECTING, waiting.phase)
        assertEquals(PeerStatus.RECONNECTING, waiting.peer)
        // Still the first drop's window: 40 s from it.
        advanceTimeBy(24_999); runCurrent()
        assertNotNull(s.state.value.active)
        advanceTimeBy(2); runCurrent()
        assertEquals(CallingError(CallingErrorCode.CONNECTION_LOST, "The other phone lost its connection."), s.state.value.error)
    }

    @Test fun aPeerDroppingBeforeTheCallConnectsFailsAtOnce() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onRemoteJoined(id, "1002"); runCurrent()
        b.events.onRemoteLeft(id, "1002", dropped = true); runCurrent()
        assertNull(s.state.value.active)
        assertEquals(CallingErrorCode.CONNECTION_LOST, s.state.value.error?.code)
    }
}
