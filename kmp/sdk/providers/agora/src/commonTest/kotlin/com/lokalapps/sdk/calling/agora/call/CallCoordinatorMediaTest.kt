package com.lokalapps.sdk.calling.agora.call

import kotlinx.serialization.json.jsonPrimitive
import com.lokalapps.sdk.calling.agora.*
import com.lokalapps.sdk.calling.agora.signaling.*
import com.lokalapps.sdk.calling.agora.media.*

import com.lokalapps.sdk.calling.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CallCoordinatorMediaTest : CallCoordinatorTestBase() {
    @Test fun audioConnectsWithoutWaitingForSpeechAndControlsAreIdempotent() = runTest {
        val (s,b) = ready(); val id = accepted(s,b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id,"1002"); runCurrent()
        assertEquals(CallPhase.IN_CALL,s.state.value.active?.phase)
        s.setMicrophoneMuted(id,true); s.setMicrophoneMuted(id,true); s.selectAudioRoute(id, AudioRoute.EARPIECE)
        assertTrue(b.currentMuted); assertFalse(b.currentSpeaker)
        assertIs<CommandResult.Rejected>(s.hangup("wrong"))
        s.hangup(id); assertNull(s.state.value.active); assertTrue(s.state.value.ready)
        assertEquals(CallEndReason.LOCAL_HANGUP,s.state.value.lastEndReason)
    }

    @Test fun theAudioRouteFollowsAgoraForThisCallOnly() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        assertNull(s.state.value.active?.audioRoute)
        b.events.onAudioRouteChanged(id, AudioRoute.EARPIECE); runCurrent()
        assertEquals(AudioRoute.EARPIECE, s.state.value.active?.audioRoute)
        // Another call's report changes nothing.
        b.events.onAudioRouteChanged("old-call", AudioRoute.SPEAKER); runCurrent()
        assertEquals(AudioRoute.EARPIECE, s.state.value.active?.audioRoute)
        b.events.onAudioRouteChanged(id, AudioRoute.BLUETOOTH); runCurrent()
        assertEquals(AudioRoute.BLUETOOTH, s.state.value.active?.audioRoute)
    }

    private val earpiece = AudioDevice(AudioRoute.EARPIECE)
    private val speaker = AudioDevice(AudioRoute.SPEAKER)
    private val buds = AudioDevice(AudioRoute.BLUETOOTH, "OnePlus Buds 3")

    @Test fun theUserPicksWhereTheSoundPlaysFromTheListedDevices() = runTest {
        val (s, b) = ready(startOnSpeaker = false); val id = accepted(s, b)
        b.events.onAudioDevicesChanged(id, listOf(earpiece, speaker, buds))
        b.events.onLocalJoined(id); runCurrent()
        assertEquals(listOf(earpiece, speaker, buds), assertIs<SessionCallState.Ongoing>(s.callState.value).audioDevices)
        assertIs<CommandResult.Accepted>(s.selectAudioRoute(id, AudioRoute.SPEAKER))
        assertTrue(assertNotNull(s.state.value.active).speakerphoneEnabled)
        // The app sees the choice at once, before Agora reports it.
        assertEquals(AudioRoute.SPEAKER, assertIs<SessionCallState.Ongoing>(s.callState.value).audioRoute)
        assertIs<CommandResult.Accepted>(s.selectAudioRoute(id, AudioRoute.EARPIECE))
        assertFalse(assertNotNull(s.state.value.active).speakerphoneEnabled)
        assertIs<CommandResult.Accepted>(s.selectAudioRoute(id, AudioRoute.BLUETOOTH))
        assertEquals(listOf(AudioRoute.SPEAKER, AudioRoute.EARPIECE, AudioRoute.BLUETOOTH), b.routes)
        val refused = assertIs<CommandResult.Rejected>(s.selectAudioRoute(id, AudioRoute.WIRED_HEADSET))
        assertEquals(CallingErrorCode.INVALID_STATE, refused.error.code)
    }

    @Test fun withNoDevicesListedOnlyTheEarpieceAndSpeakerCanBePicked() = runTest {
        val (s, b) = ready(startOnSpeaker = false); val id = accepted(s, b)
        b.events.onLocalJoined(id); runCurrent()
        assertIs<CommandResult.Rejected>(s.selectAudioRoute(id, AudioRoute.BLUETOOTH))
        assertIs<CommandResult.Accepted>(s.selectAudioRoute(id, AudioRoute.SPEAKER))
        assertIs<CommandResult.Accepted>(s.selectAudioRoute(id, AudioRoute.EARPIECE))
        assertEquals(listOf(AudioRoute.SPEAKER, AudioRoute.EARPIECE), b.routes)
    }

    @Test fun earbudsTakeTheSoundAndGiveItBackToTheSpeakerSetting() = runTest {
        val (s, b) = ready(startOnSpeaker = false); val id = accepted(s, b)
        b.events.onAudioDevicesChanged(id, listOf(earpiece, speaker))
        b.events.onLocalJoined(id); runCurrent()
        s.selectAudioRoute(id, AudioRoute.SPEAKER)
        b.events.onAudioRouteChanged(id, AudioRoute.SPEAKER); runCurrent()
        // The earbuds connect: they take the sound, and the speaker setting stays.
        b.events.onAudioDevicesChanged(id, listOf(earpiece, speaker, buds)); runCurrent()
        assertEquals(AudioRoute.BLUETOOTH, b.routes.last())
        assertTrue(assertNotNull(s.state.value.active).speakerphoneEnabled)
        b.events.onAudioRouteChanged(id, AudioRoute.BLUETOOTH); runCurrent()
        // They leave: back to the speaker.
        b.events.onAudioDevicesChanged(id, listOf(earpiece, speaker)); runCurrent()
        assertEquals(listOf(AudioRoute.SPEAKER, AudioRoute.BLUETOOTH, AudioRoute.SPEAKER), b.routes)
    }

    @Test fun whenAgoraMovesTheSoundAfterEarbudsLeaveTheSpeakerSettingIsPutBack() = runTest {
        val (s, b) = ready(startOnSpeaker = false); val id = accepted(s, b)
        b.events.onAudioDevicesChanged(id, listOf(earpiece, speaker, buds))
        b.events.onLocalJoined(id); runCurrent()
        b.events.onAudioRouteChanged(id, AudioRoute.BLUETOOTH); runCurrent()
        // Speaker picked while the earbuds are connected; then they leave.
        s.selectAudioRoute(id, AudioRoute.SPEAKER)
        b.events.onAudioRouteChanged(id, AudioRoute.SPEAKER); runCurrent()
        b.events.onAudioDevicesChanged(id, listOf(earpiece, speaker)); runCurrent()
        assertEquals(listOf(AudioRoute.SPEAKER), b.routes)
        // Agora moves the sound to the earpiece by itself, as on the Vivo: it goes back to the speaker, once.
        b.events.onAudioRouteChanged(id, AudioRoute.EARPIECE); runCurrent()
        assertEquals(listOf(AudioRoute.SPEAKER, AudioRoute.SPEAKER), b.routes)
        b.events.onAudioRouteChanged(id, AudioRoute.SPEAKER); runCurrent()
        b.events.onAudioRouteChanged(id, AudioRoute.EARPIECE); runCurrent()
        assertEquals(2, b.routes.size)
    }

    @Test fun agoraMovingTheSoundWithNoHeadsetLeavingIsLeftAlone() = runTest {
        val (s, b) = ready(startOnSpeaker = false); val id = accepted(s, b)
        b.events.onAudioDevicesChanged(id, listOf(earpiece, speaker))
        b.events.onLocalJoined(id); runCurrent()
        s.selectAudioRoute(id, AudioRoute.SPEAKER)
        b.events.onAudioRouteChanged(id, AudioRoute.EARPIECE); runCurrent()
        assertEquals(listOf(AudioRoute.SPEAKER), b.routes)
    }

    @Test fun aRingingCallListsTheDevicesAndStartsOnAWiredHeadset() = runTest {
        val (s, b) = ready(startOnSpeaker = false)
        val wired = AudioDevice(AudioRoute.WIRED_HEADSET)
        b.events.onMessage("1002", message(SignalAction.INVITE)); runCurrent()
        assertEquals("incoming", b.watchingDevices)
        // Before answering: a wired headset hides the earpiece, and the call will start on the headset.
        b.events.onAudioDevicesChanged("incoming", listOf(speaker, wired)); runCurrent()
        val ringing = assertIs<SessionCallState.Ongoing>(s.callState.value)
        assertEquals(CallPhase.INCOMING, ringing.phase)
        assertEquals(listOf(speaker, wired), ringing.audioDevices)
        assertEquals(AudioRoute.WIRED_HEADSET, ringing.audioRoute)
        assertIs<CommandResult.Accepted>(s.selectAudioRoute("incoming", AudioRoute.WIRED_HEADSET))
        assertIs<CommandResult.Rejected>(s.selectAudioRoute("incoming", AudioRoute.EARPIECE))
        // Nothing moves before the audio starts.
        assertTrue(b.routes.isEmpty())
        s.reject("incoming"); runCurrent()
        assertNull(b.watchingDevices)
    }

    @Test fun anOutgoingCallWatchesTheDevicesFromTheStart() = runTest {
        val (s, b) = ready()
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest("outgoing", "1002", "first")))
        assertEquals("outgoing", b.watchingDevices)
        s.hangup("outgoing"); runCurrent()
        assertNull(b.watchingDevices)
    }

    @Test fun theFirstListMovesNothing() = runTest {
        val (s, b) = ready(startOnSpeaker = false); val id = accepted(s, b)
        b.events.onLocalJoined(id); runCurrent()
        b.events.onAudioDevicesChanged(id, listOf(earpiece, speaker, buds)); runCurrent()
        assertTrue(b.routes.isEmpty())
    }

    @Test fun rejectedMicrophoneControlPreservesCallAndCanBeRetried() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        val before = assertIs<SessionCallState.Ongoing>(s.callState.value)
        val updates = mutableListOf<SessionCallState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { s.updates.collect { updates += it } }
        b.microphoneCode = -5
        val rejected = assertIs<CommandResult.Rejected>(s.setMicrophoneMuted(id, true))
        runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_FAILURE, rejected.error.code)
        assertEquals("-5", rejected.error.providerCode)
        assertSame(before, s.callState.value)
        assertFalse(b.currentMuted)
        assertTrue(s.state.value.ready)
        assertNull(s.state.value.error)
        assertEquals(0, b.disconnects)
        assertTrue(updates.isEmpty())
        b.microphoneCode = 0
        assertIs<CommandResult.Accepted>(s.setMicrophoneMuted(id, true))
        assertTrue(assertIs<SessionCallState.Ongoing>(s.callState.value).microphoneMuted)
        assertTrue(b.currentMuted)
        assertIs<CommandResult.Accepted>(s.hangup(id))
        assertIs<SessionCallState.Ended>(s.callState.value)
    }

    @Test fun rejectedSpeakerphoneControlPreservesCallAndCanBeRetried() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        val before = assertIs<SessionCallState.Ongoing>(s.callState.value)
        val updates = mutableListOf<SessionCallState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { s.updates.collect { updates += it } }
        b.routeCode = -1
        val rejected = assertIs<CommandResult.Rejected>(s.selectAudioRoute(id, AudioRoute.EARPIECE))
        runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_FAILURE, rejected.error.code)
        assertEquals("-1", rejected.error.providerCode)
        assertSame(before, s.callState.value)
        assertTrue(b.currentSpeaker)
        assertTrue(s.state.value.ready)
        assertNull(s.state.value.error)
        assertEquals(0, b.disconnects)
        assertTrue(updates.isEmpty())
        b.routeCode = 0
        assertIs<CommandResult.Accepted>(s.selectAudioRoute(id, AudioRoute.EARPIECE))
        assertEquals(AudioRoute.EARPIECE, assertIs<SessionCallState.Ongoing>(s.callState.value).audioRoute)
        assertFalse(b.currentSpeaker)
        assertIs<CommandResult.Accepted>(s.hangup(id))
        assertIs<SessionCallState.Ended>(s.callState.value)
    }

    @Test fun unexpectedControlExceptionStillFailsCallAndCleansConnection() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        b.controlException = IllegalStateException("private native details")
        val rejected = assertIs<CommandResult.Rejected>(s.setMicrophoneMuted(id, true))
        val failed = assertIs<SessionCallState.Failed>(s.callState.value)
        assertEquals(id, failed.context.callId)
        assertEquals(rejected.error, failed.error)
        assertEquals(CallingErrorCode.PROVIDER_FAILURE, failed.error.code)
        assertFalse(failed.error.message.contains("private native details"))
        assertEquals(ConnectionState.DISCONNECTED, s.state.value.connection)
        assertTrue(b.disconnects > 0)
    }

    @Test fun finalDurationIsFreshAndStaysFrozen() = runTest {
        for (outcome in listOf("hangup", "failure", "disconnect", "dispose")) {
            var elapsed = 20_000L
            val clock = object : CallClock {
                override fun wallMillis() = 1_000L
                override fun elapsedMillis() = elapsed
            }
            val (s, b) = ready(clock = clock); val id = accepted(s, b)
            // Setup time is excluded.
            elapsed += 10_000
            b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
            elapsed += 5_999
            b.events.onLocalJoined(id); runCurrent() // Duplicate joins must not restart timing.
            assertEquals(1_000, assertIs<SessionCallState.Ongoing>(s.callState.value).connectedAtMillis)
            when (outcome) {
                "hangup" -> s.hangup(id)
                "failure" -> b.events.onFailure(CallingError(CallingErrorCode.PROVIDER_FAILURE, "Audio failed"), id)
                "disconnect" -> s.disconnect()
                "dispose" -> s.dispose()
            }
            runCurrent()
            val final = s.callState.value
            val duration = when (final) {
                is SessionCallState.Ended -> final.durationSeconds
                is SessionCallState.Failed -> final.durationSeconds
                else -> fail("Expected a final outcome for $outcome")
            }
            assertEquals(5, duration, outcome)
            assertEquals(id, final.context?.callId)
            elapsed += 90_000
            s.dispose(); runCurrent()
            assertSame(final, s.callState.value)
        }
    }

    @Test fun attemptsThatNeverConnectHaveZeroDurationAndNextCallStartsFresh() = runTest {
        var elapsed = 0L
        val clock = object : CallClock {
            override fun wallMillis() = 1_000L
            override fun elapsedMillis() = elapsed
        }
        val (s, b) = ready(clock = clock)
        val first = accepted(s, b)
        b.events.onLocalJoined(first); b.events.onRemoteJoined(first, "1002"); runCurrent()
        elapsed = 4_200
        s.hangup(first)
        assertEquals(4, assertIs<SessionCallState.Ended>(s.callState.value).durationSeconds)
        val neverConnected = accepted(s, b)
        elapsed += 2_900
        b.events.onLocalJoined(first); runCurrent() // Old callbacks cannot start the next timer.
        s.hangup(neverConnected)
        assertEquals(0, assertIs<SessionCallState.Ended>(s.callState.value).durationSeconds)
        s.startCall(AgoraCallRequest(nextCallId(), "1002", "first"))
        val unanswered = assertNotNull(s.state.value.active).callId
        elapsed += 2_900
        s.hangup(unanswered)
        assertEquals(0, assertIs<SessionCallState.Ended>(s.callState.value).durationSeconds)
        val next = accepted(s, b)
        b.events.onLocalJoined(next); b.events.onRemoteJoined(next, "1002"); runCurrent()
        elapsed += 2_900
        s.hangup(next)
        assertEquals(2, assertIs<SessionCallState.Ended>(s.callState.value).durationSeconds)
    }

    @Test fun staleMediaCallbacksCannotMutateNextCall() = runTest {
        val (s,b) = ready(); val first = accepted(s,b)
        s.hangup(first)
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1003", "second"))); val second = assertNotNull(s.state.value.active).callId
        b.events.onRemoteLeft(first,"1003"); b.events.onLocalJoined(first)
        b.events.onFailure(CallingError(CallingErrorCode.PROVIDER_FAILURE,"old"),first); runCurrent()
        assertEquals(second,s.state.value.active?.callId); assertNull(s.state.value.error)
    }

    @Test fun muteAndSpeakerChosenWhileConnectingApplyOnceAudioJoins() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        // Audio is still starting: the choices are kept, and the engine is not touched yet.
        assertIs<CommandResult.Accepted>(s.setMicrophoneMuted(id, true))
        assertIs<CommandResult.Accepted>(s.selectAudioRoute(id, AudioRoute.EARPIECE))
        val connecting = assertIs<SessionCallState.Ongoing>(s.callState.value)
        assertTrue(connecting.microphoneMuted); assertEquals(AudioRoute.EARPIECE, connecting.audioRoute)
        assertFalse(b.currentMuted); assertTrue(b.currentSpeaker)
        b.events.onLocalJoined(id); runCurrent()
        assertTrue(b.currentMuted); assertFalse(b.currentSpeaker)
    }

    @Test fun callsSetToStartOnTheEarpieceJoinOnTheEarpiece() = runTest {
        val (s, b) = ready(startOnSpeaker = false); val id = accepted(s, b)
        assertEquals(AudioRoute.EARPIECE, assertIs<SessionCallState.Ongoing>(s.callState.value).audioRoute)
        // The route is set before joining, so there's never a moment on the speaker.
        assertFalse(b.currentSpeaker)
        b.events.onLocalJoined(id); runCurrent()
        assertFalse(b.currentSpeaker)
        // An invitation gets the same setting.
        assertIs<CommandResult.Accepted>(s.hangup(id)); runCurrent()
        b.events.onMessage("1002", message(SignalAction.INVITE, nextCallId())); runCurrent()
        assertFalse(assertNotNull(s.state.value.active).speakerphoneEnabled)
    }

    @Test fun speakerChosenWhileConnectingOnTheEarpieceAppliesOnceAudioJoins() = runTest {
        val (s, b) = ready(startOnSpeaker = false); val id = accepted(s, b)
        assertFalse(b.currentSpeaker)
        assertIs<CommandResult.Accepted>(s.selectAudioRoute(id, AudioRoute.SPEAKER))
        b.events.onLocalJoined(id); runCurrent()
        assertTrue(b.currentSpeaker)
        assertEquals(AudioRoute.SPEAKER, assertIs<SessionCallState.Ongoing>(s.callState.value).audioRoute)
    }

    @Test fun muteAndSpeakerChosenWhileRingingApplyOnceAudioJoins() = runTest {
        val (s, b) = ready()
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first"))); val id = assertNotNull(s.state.value.active).callId
        // The other phone is still ringing.
        assertEquals(CallPhase.OUTGOING, s.state.value.active?.phase)
        assertIs<CommandResult.Accepted>(s.setMicrophoneMuted(id, true))
        assertIs<CommandResult.Accepted>(s.selectAudioRoute(id, AudioRoute.EARPIECE))
        b.events.onMessage("1002", message(SignalAction.ACCEPT, id)); runCurrent()
        // The engine joins on the chosen route. Mute can only be applied once audio joins.
        assertFalse(b.currentMuted); assertFalse(b.currentSpeaker)
        b.events.onLocalJoined(id); runCurrent()
        assertTrue(b.currentMuted); assertFalse(b.currentSpeaker)
    }

    @Test fun aChoiceTheEngineRefusesOnJoiningIsPutBack() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        s.setMicrophoneMuted(id, true)
        b.microphoneCode = -5
        b.events.onLocalJoined(id); runCurrent()
        assertFalse(assertIs<SessionCallState.Ongoing>(s.callState.value).microphoneMuted)
        assertFalse(b.currentMuted)
    }

    @Test fun providerTerminalStateRetainsAttemptContextAndDurationAcrossListenerChanges() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        val connecting = assertIs<SessionCallState.Ongoing>(s.callState.value)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        advanceTimeBy(5_001); runCurrent()
        val ongoing = assertIs<SessionCallState.Ongoing>(s.callState.value)
        assertSame(connecting.context, ongoing.context)
        val error = CallingError(CallingErrorCode.CONNECTION_LOST, "Media connection lost", "native-reason")
        b.events.onFailure(error, id); runCurrent()
        val failed = assertIs<SessionCallState.Failed>(s.callState.value)
        assertSame(ongoing.context, failed.context)
        assertEquals(id, failed.context.callId)
        assertEquals(5, failed.durationSeconds)
        assertEquals(error, failed.error)
        s.disconnect(); runCurrent()
        assertSame(failed, s.callState.value)
        s.dispose(); runCurrent()
        assertSame(failed, s.callState.value)
    }

    @Test fun aBusyMicrophoneEndsTheCallAndTellsThePeerBusy() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        // For example, a phone call holds the microphone.
        b.events.onFailure(AgoraErrors.localAudioFailed(3), id); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_BUSY, s.state.value.error?.code)
        assertEquals(SignalAction.END, b.sent.last().action)
        assertEquals(CallEndReason.BUSY.name, b.sent.last().endReason)
        // The other phone ends BUSY.
        assertEquals(CallEndReason.BUSY, b.sent.last().remoteEndReason())
    }

    @Test fun aCleanupHiccupDoesNotTurnAHangUpIntoAFailure() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        b.leaveThrows = true
        assertIs<CommandResult.Accepted>(s.hangup(id)); runCurrent()
        assertEquals(CallEndReason.LOCAL_HANGUP, assertIs<SessionCallState.Ended>(s.callState.value).reason)
        assertNull(s.state.value.error)
    }

    @Test fun audioIsJoinedWithTheUserIdAsANumber() = runTest {
        val (s, b) = ready(config.copy(uid = 4294967295u))
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first"))); val id = assertNotNull(s.state.value.active).callId
        b.events.onMessage("1002", message(SignalAction.ACCEPT, id)); runCurrent()
        // The webhook and Agora's REST API then name the user by the backend's own ID.
        assertEquals(4294967295u, b.joinedUids.last())
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        assertEquals(CallPhase.IN_CALL, s.state.value.active?.phase)
    }

    @Test fun wallClockCorrectionDoesNotChangeDuration() = runTest {
        var wall=1000L
        val b=FakeBridge()
        val clock=object : CallClock {
            override fun wallMillis()=wall
            override fun elapsedMillis()=testScheduler.currentTime
        }
        val s=TestAgoraSession(b,backgroundScope,clock=clock,credentials=hostWithAudioToken)
        s.connect(config); b.events.onReady(); runCurrent()
        val id=accepted(s,b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id,"1002"); runCurrent()
        assertEquals(1000, s.state.value.active?.connectedAtMillis)
        wall += 3_600_000
        advanceTimeBy(5_001); runCurrent()
        assertEquals(5, s.durationSeconds)
        assertEquals(1000, s.state.value.active?.connectedAtMillis, "The connection time is read once")
    }

    @Test fun aRouteChosenWhileRingingShowsAtOnceAndAppliesOnceAudioJoins() = runTest {
        val (s, b) = ready(startOnSpeaker = false)
        b.events.onMessage("1002", message(SignalAction.INVITE)); runCurrent()
        // Earbuds are connected, so the call would start on them. The user picks the earpiece while it rings.
        b.events.onAudioDevicesChanged("incoming", listOf(earpiece, speaker, buds)); runCurrent()
        assertEquals(AudioRoute.BLUETOOTH, assertIs<SessionCallState.Ongoing>(s.callState.value).audioRoute)
        assertIs<CommandResult.Accepted>(s.selectAudioRoute("incoming", AudioRoute.EARPIECE)); runCurrent()
        assertEquals(AudioRoute.EARPIECE, assertIs<SessionCallState.Ongoing>(s.callState.value).audioRoute)
        assertIs<CommandResult.Accepted>(s.accept("incoming")); runCurrent()
        b.events.onLocalJoined("incoming"); runCurrent()
        assertEquals(listOf(AudioRoute.EARPIECE), b.routes)
    }

    @Test fun aRouteChosenWhileRingingIsDroppedWhenItsDeviceLeavesBeforeAudioJoins() = runTest {
        val (s, b) = ready(startOnSpeaker = false)
        b.events.onMessage("1002", message(SignalAction.INVITE)); runCurrent()
        b.events.onAudioDevicesChanged("incoming", listOf(earpiece, speaker, buds)); runCurrent()
        assertIs<CommandResult.Accepted>(s.selectAudioRoute("incoming", AudioRoute.BLUETOOTH)); runCurrent()
        // The earbuds go back in their case before the call is answered.
        b.events.onAudioDevicesChanged("incoming", listOf(earpiece, speaker)); runCurrent()
        assertEquals(AudioRoute.EARPIECE, assertIs<SessionCallState.Ongoing>(s.callState.value).audioRoute)
        assertIs<CommandResult.Accepted>(s.accept("incoming")); runCurrent()
        b.events.onLocalJoined("incoming"); runCurrent()
        assertTrue(b.routes.isEmpty())
    }

    @Test fun aFinishedCallCarriesWhatAgoraReported() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        b.events.onAudioStats(id, AudioStats.AgoraCallId("agora-1"))
        b.events.onAudioStats(id, AudioStats.RemoteAudioPlaying)
        b.events.onAudioStats(id, AudioStats.Speaking(local = true, millis = 200))
        b.events.onAudioStats(id, AudioStats.Speaking(local = false, millis = 200))
        // Another call's report is dropped.
        b.events.onAudioStats("old-call", AudioStats.Speaking(local = false, millis = 200)); runCurrent()
        // Muted, this phone's user doesn't count as speaking. The other person still does.
        s.setMicrophoneMuted(id, true)
        b.events.onAudioStats(id, AudioStats.Speaking(local = true, millis = 200))
        b.events.onAudioStats(id, AudioStats.Speaking(local = false, millis = 200)); runCurrent()
        s.hangup(id)
        val stats = assertNotNull(assertIs<SessionCallState.Ended>(s.callState.value).stats)
        assertEquals(200, stats.quality.localTalkMillis)
        assertEquals(400, stats.quality.remoteTalkMillis)
        assertEquals(true, stats.quality.remoteAudioReceived)
        assertEquals("agora-1", stats.providerStats?.get("agora_call_id")?.jsonPrimitive?.content)
    }

    @Test fun eachCallStartsItsNumbersAfresh() = runTest {
        val (s, b) = ready(); val first = accepted(s, b)
        b.events.onAudioStats(first, AudioStats.Speaking(local = false, millis = 200)); runCurrent()
        s.hangup(first)
        val second = accepted(s, b)
        b.events.onAudioStats(second, AudioStats.RemoteAudioPlaying); runCurrent()
        s.hangup(second)
        assertEquals(0, assertNotNull(assertIs<SessionCallState.Ended>(s.callState.value).stats).quality.remoteTalkMillis)
    }

    @Test fun aCallAgoraReportedNothingAboutHasNoNumbers() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        s.hangup(id)
        assertNull(assertIs<SessionCallState.Ended>(s.callState.value).stats)
    }
}
