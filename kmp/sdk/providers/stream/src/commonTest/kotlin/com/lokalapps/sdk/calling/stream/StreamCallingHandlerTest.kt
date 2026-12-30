package com.lokalapps.sdk.calling.stream

import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.Json
import com.lokalapps.sdk.calling.CallPush
import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.calling.stream.call.StreamCallingHandler
import com.lokalapps.sdk.calling.stream.call.StreamStats
import kotlinx.serialization.json.jsonPrimitive
import com.lokalapps.sdk.calling.stream.common.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What is Stream's own: what it sends to Stream, and how it reads Stream's events. */
@OptIn(ExperimentalCoroutinesApi::class)
class StreamCallingHandlerTest {
    private val connectData = buildJsonObject {
        put("api_key", "made-up-key"); put("user_id", "1001"); put("user_token", "made-up-token"); put("server_id", "server")
    }
    private val callData = buildJsonObject { put("peer_id", "1002") }

    private class Fixture(val handler: StreamCallingHandler, val stream: RecordingTransport, val incoming: List<ProviderCall>)

    private fun streamTest(settings: CallingSettings = CallingSettings(), connectData: JsonObject = this.connectData, body: suspend TestScope.(Fixture) -> Unit) = runTest {
        val stream = RecordingTransport()
        val handler = StreamCallingHandler({ stream }, backgroundScope)
        val incoming = mutableListOf<ProviderCall>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { handler.incomingCalls.collect { incoming += it } }
        assertIs<CommandResult.Accepted>(handler.connect(connectData, { null }, settings))
        try { body(Fixture(handler, stream, incoming)) } finally { handler.dispose(); runCurrent() }
    }

    private fun ring(callId: String, custom: StreamCallCustom = StreamCallCustom(), type: String = "default") =
        StreamInvitation(StreamCallRef(type, callId), "1002", StreamPayloadReader.write(StreamCallCustom.serializer(), custom))

    @Test fun anOutgoingCallRingsThePeerWithTheCallsOwnIdAndItsData() = streamTest { f ->
        val metadata = buildJsonObject { put("note", "call me back") }
        val data = buildJsonObject { put("peer_id", "1002"); put("stream_call_type", "audio_call") }
        f.handler.startCall("call-1", data, metadata, caller = Caller("Asha", "https://example.com/asha.png")); runCurrent()
        val sent = f.stream.rings.single()
        assertEquals(StreamCallRef("audio_call", "call-1"), sent.call)
        assertEquals("1002", sent.peerId)
        val custom = StreamPayloadReader.read(StreamCallCustom.serializer(), sent.custom)
        assertEquals(StreamCallCustom(metadata, "audio", "Asha", "https://example.com/asha.png"), custom)
    }

    @Test fun aRingShowsTheCallerAndCarriesWhoIsCalling() = streamTest { f ->
        f.stream.events.onRing(ring("call-2", StreamCallCustom(title = "Asha", imageUrl = "https://example.com/asha.png"), type = "audio_call")); runCurrent()
        val call = f.incoming.single()
        assertEquals(Caller("Asha", "https://example.com/asha.png"), call.context.caller)
        assertEquals(buildJsonObject { put("caller_id", "1002"); put("stream_call_type", "audio_call") }, call.context.providerData)
    }

    @Test fun aRingDeliveredTwiceRingsOnceEvenAfterTheCallEnded() = streamTest { f ->
        f.stream.events.onRing(ring("call-3")); f.stream.events.onRing(ring("call-3")); runCurrent()
        assertIs<CommandResult.Accepted>(f.incoming.single().reject()); runCurrent()
        f.stream.events.onRing(ring("call-3")); runCurrent()
        assertEquals(1, f.incoming.size)
    }

    @Test fun aRingDuringACallIsAnsweredBusyAndNeverRings() = streamTest { f ->
        f.handler.startCall("call-4", callData); runCurrent()
        f.stream.events.onRing(ring("call-5")); runCurrent()
        assertEquals(emptyList(), f.incoming)
        assertEquals(StreamCallRef("default", "call-5") to StreamRejectReason.BUSY, f.stream.rejects.single())
    }

    @Test fun whenCallsCrossAndTheirsHasTheSmallerIdOursIsCancelledAndTheirsRings() = streamTest { f ->
        // Once with the ring request still out (PREPARING), once after it returned (OUTGOING).
        for ((index, waiting) in listOf(true, false).withIndex()) {
            f.stream.ringGate = if (waiting) CompletableDeferred() else null
            val sentBefore = f.stream.rejects.size
            val ours = f.handler.startCall("call-b$index", callData); runCurrent()
            assertEquals(if (waiting) CallPhase.PREPARING else CallPhase.OUTGOING, assertIs<ProviderCallState.Ongoing>(ours.state.value).phase)
            f.stream.events.onRing(ring("call-a$index")); runCurrent()
            assertEquals(CallEndReason.CANCELLED, assertIs<ProviderCallState.Ended>(ours.state.value).reason)
            // Our ring is withdrawn, and theirs isn't answered busy.
            assertEquals(listOf(StreamCallRef("default", "call-b$index") to StreamRejectReason.CANCEL), f.stream.rejects.drop(sentBefore))
            val theirs = f.incoming[index]
            assertEquals("call-a$index", theirs.context.callId)
            assertEquals(CallPhase.INCOMING, assertIs<ProviderCallState.Ongoing>(theirs.state.value).phase)
            // The other phone answers our cancelled call busy. That comes too late to change anything.
            f.stream.events.onRejected("call-b$index", StreamRejectReason.BUSY); runCurrent()
            assertEquals(CallEndReason.CANCELLED, assertIs<ProviderCallState.Ended>(ours.state.value).reason)
            assertIs<CommandResult.Accepted>(theirs.reject()); runCurrent()
        }
    }

    @Test fun whenCallsCrossAndOursHasTheSmallerIdTheirsIsAnsweredBusyAndOursGoesOn() = streamTest { f ->
        val ours = f.handler.startCall("call-a", callData); runCurrent()
        f.stream.events.onRing(ring("call-b")); runCurrent()
        assertEquals(emptyList(), f.incoming)
        assertEquals(StreamCallRef("default", "call-b") to StreamRejectReason.BUSY, f.stream.rejects.single())
        assertEquals(CallPhase.OUTGOING, assertIs<ProviderCallState.Ongoing>(ours.state.value).phase)
    }

    @Test fun aCrossedRingThatIsRefusedLeavesOurCallAlone() = streamTest { f ->
        val ours = f.handler.startCall("call-b", callData); runCurrent()
        // Theirs has the smaller ID, but its call data can't be read.
        val custom = buildJsonObject { put("call_type", "video"); put("metadata", 123) }
        f.stream.events.onRing(StreamInvitation(StreamCallRef("default", "call-a"), "1002", custom)); runCurrent()
        assertEquals(emptyList(), f.incoming)
        assertEquals(listOf(StreamCallRef("default", "call-a") to StreamRejectReason.DECLINE), f.stream.rejects)
        assertEquals(CallPhase.OUTGOING, assertIs<ProviderCallState.Ongoing>(ours.state.value).phase)
    }

    @Test fun aSmallerIdOnlyWinsOverARingingCallToTheSameUser() = streamTest { f ->
        // A ring from someone else.
        val ours = f.handler.startCall("call-m", callData); runCurrent()
        val other = StreamInvitation(StreamCallRef("default", "call-a"), "1003", StreamPayloadReader.write(StreamCallCustom.serializer(), StreamCallCustom()))
        f.stream.events.onRing(other); runCurrent()
        assertEquals(StreamCallRef("default", "call-a") to StreamRejectReason.BUSY, f.stream.rejects.single())
        // A ring from the same user, after they answered our call.
        f.stream.events.onAccepted("call-m"); runCurrent()
        f.stream.events.onRing(ring("call-b")); runCurrent()
        assertEquals(StreamCallRef("default", "call-b") to StreamRejectReason.BUSY, f.stream.rejects.last())
        assertEquals(emptyList(), f.incoming)
        assertEquals(CallPhase.CONNECTING, assertIs<ProviderCallState.Ongoing>(ours.state.value).phase)
    }

    @Test fun aRingAnsweredOnAnotherDeviceStopsHereAndSendsNothing() = streamTest { f ->
        for ((accepted, expected) in listOf(true to CallEndReason.ANSWERED_ELSEWHERE, false to CallEndReason.DECLINED)) {
            f.stream.events.onRing(ring("call-other-$accepted")); runCurrent()
            val call = f.incoming.last()
            f.stream.events.onAnsweredOnOtherDevice("call-other-$accepted", accepted); runCurrent()
            assertEquals(expected, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        }
        assertEquals(emptyList(), f.stream.rejects)
        assertEquals(emptyList(), f.stream.leaves)
        // The next ring is not answered busy.
        f.stream.events.onRing(ring("call-next")); runCurrent()
        assertEquals(3, f.incoming.size)
    }

    @Test fun thisDevicesOwnAnswerComingBackFromStreamChangesNothing() = streamTest { f ->
        f.stream.events.onRing(ring("call-own")); runCurrent()
        val call = f.incoming.single()
        assertIs<CommandResult.Accepted>(call.accept()); runCurrent()
        f.stream.events.onAnsweredOnOtherDevice("call-own", accepted = true); runCurrent()
        assertIs<ProviderCallState.Ongoing>(call.state.value)
        assertEquals(emptyList(), f.stream.rejects)
    }

    @Test fun aRingOfATypeThisSdkDoesNotMakeIsRefused() = streamTest { f ->
        f.stream.events.onRing(ring("call-6", StreamCallCustom(callType = "video"))); runCurrent()
        assertEquals(emptyList(), f.incoming)
        assertEquals(StreamRejectReason.DECLINE, f.stream.rejects.single().second)
    }

    @Test fun thePeersAnswerDecidesHowAnOutgoingCallEnds() = streamTest { f ->
        for ((reason, expected) in listOf(StreamRejectReason.BUSY to CallEndReason.BUSY, StreamRejectReason.DECLINE to CallEndReason.DECLINED, StreamRejectReason.TIMEOUT to CallEndReason.NO_ANSWER)) {
            val call = f.handler.startCall("call-$reason", callData); runCurrent()
            f.stream.events.onRejected("call-$reason", reason); runCurrent()
            assertEquals(expected, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        }
    }

    @Test fun streamIsAskedToRingForLongerThanTheHandlersOwnTimers() = streamTest(CallingSettings(callStepTimeoutMillis = 3_000, incomingCallRingTimeoutMillis = 5_000, callMediaConnectionTimeoutMillis = 4_000)) { f ->
        f.handler.startCall("call-ring-time", callData); runCurrent()
        // The ring request's own time, the ring and the audio join.
        assertEquals(12_000, f.stream.rings.single().ringMillis)
    }

    @Test fun anUnansweredCallEndsNoAnswerAndIsWithdrawn() = streamTest(CallingSettings(incomingCallRingTimeoutMillis = 5_000)) { f ->
        val call = f.handler.startCall("call-7", callData); runCurrent()
        advanceTimeBy(5_001); runCurrent()
        assertEquals(CallEndReason.NO_ANSWER, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        assertEquals(StreamCallRef("default", "call-7") to StreamRejectReason.CANCEL, f.stream.rejects.single())
    }

    @Test fun anAnsweredCallWhoseAudioNeverConnectsFailsAndLeaves() = streamTest(CallingSettings(callMediaConnectionTimeoutMillis = 4_000)) { f ->
        val call = f.handler.startCall("call-8", callData); runCurrent()
        f.stream.events.onAccepted("call-8"); runCurrent()
        assertEquals(CallPhase.CONNECTING, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        advanceTimeBy(4_001); runCurrent()
        assertEquals(CallingErrorCode.TIMEOUT, assertIs<ProviderCallState.Failed>(call.state.value).error.code)
        assertEquals(listOf(StreamCallRef("default", "call-8")), f.stream.leaves)
    }

    // Audio that joins while the call rings

    private fun early(callId: String) = StreamCallRef("default", callId)
    /** Connect data in which the backend asks for the join while ringing. */
    private val earlyConnectData = buildJsonObject { connectData.forEach { (key, value) -> put(key, value) }; put("join_while_ringing", true) }
    private fun earlyTest(settings: CallingSettings = CallingSettings(), body: suspend TestScope.(Fixture) -> Unit) =
        streamTest(settings, earlyConnectData) { f -> f.stream.joinsWhileRinging = true; body(f) }

    @Test fun withoutTheBackendsWordTheAudioJoinsOnlyOnceAnswered() = streamTest { f ->
        f.stream.joinsWhileRinging = true
        f.handler.startCall("call-e0", callData); runCurrent()
        assertEquals(emptyList(), f.stream.joins)
        f.stream.events.onAccepted("call-e0"); runCurrent()
        assertEquals(listOf(false), f.stream.joins.map { it.second })
    }

    @Test fun aRingingCallsAudioJoinsWithTheMicrophoneOffAndAgainOnceAnswered() = earlyTest { f ->
        val call = f.handler.startCall("call-e1", callData); runCurrent()
        assertEquals(CallPhase.OUTGOING, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        assertEquals(listOf(Triple(early("call-e1"), true, AudioRoute.EARPIECE)), f.stream.joins)
        f.stream.events.onAccepted("call-e1"); runCurrent()
        assertEquals(listOf(true, false), f.stream.joins.map { it.second })
        f.stream.events.onRemoteJoined("call-e1"); runCurrent()
        assertEquals(CallPhase.IN_CALL, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        assertEquals(emptyList(), f.stream.leaves)
    }

    @Test fun aTransportThatDoesNotJoinWhileRingingJoinsOnlyOnceAnswered() = streamTest(connectData = earlyConnectData) { f ->
        f.handler.startCall("call-e2", callData); runCurrent()
        assertEquals(emptyList(), f.stream.joins)
        f.stream.events.onAccepted("call-e2"); runCurrent()
        assertEquals(listOf(false), f.stream.joins.map { it.second })
    }

    @Test fun theOtherPhoneJoiningFirstDoesNotConnectACallStillRinging() = earlyTest { f ->
        val call = f.handler.startCall("call-e3", callData); runCurrent()
        // The other phone's audio can be seen before its answer is heard.
        f.stream.events.onRemoteJoined("call-e3"); runCurrent()
        assertEquals(CallPhase.OUTGOING, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        f.stream.events.onAccepted("call-e3"); runCurrent()
        assertEquals(CallPhase.IN_CALL, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
    }

    @Test fun anAnswerWaitsForAJoinThatBeganWhileTheCallRang() = earlyTest { f ->
        val gate = CompletableDeferred<Unit>().also { f.stream.gate = it }
        val call = f.handler.startCall("call-e4", callData); runCurrent()
        f.stream.events.onAccepted("call-e4"); runCurrent()
        assertEquals(CallPhase.CONNECTING, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        assertEquals(1, f.stream.joins.size)
        gate.complete(Unit); runCurrent()
        assertEquals(listOf(true, false), f.stream.joins.map { it.second })
    }

    @Test fun aJoinThatFailsWhileTheCallRingsIsTriedAgainOnceAnswered() = earlyTest { f ->
        f.stream.joinError = CallingError(CallingErrorCode.PROVIDER_FAILURE, "No audio server.")
        val call = f.handler.startCall("call-e5", callData); runCurrent()
        assertEquals(CallPhase.OUTGOING, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        f.stream.joinError = null
        f.stream.events.onAccepted("call-e5"); runCurrent()
        f.stream.events.onRemoteJoined("call-e5"); runCurrent()
        assertEquals(CallPhase.IN_CALL, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
    }

    @Test fun aCancelledRingIsWithdrawnAndThenItsAudioIsLeft() = earlyTest { f ->
        val gate = CompletableDeferred<Unit>()
        val call = f.handler.startCall("call-e6", callData); runCurrent()
        f.stream.gate = gate
        call.hangup(); runCurrent()
        assertEquals(CallEndReason.CANCELLED, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        // The other phone hears "cancelled" before the audio goes.
        assertEquals(early("call-e6") to StreamRejectReason.CANCEL, f.stream.rejects.single())
        assertEquals(emptyList(), f.stream.leaves)
        gate.complete(Unit); runCurrent()
        assertEquals(listOf(early("call-e6")), f.stream.leaves)
    }

    @Test fun aRingCancelledInTheMiddleOfItsJoinLeavesTheAudioToo() = earlyTest { f ->
        val gate = CompletableDeferred<Unit>().also { f.stream.gate = it }
        val call = f.handler.startCall("call-e7", callData); runCurrent()
        call.hangup(); runCurrent()
        gate.complete(Unit); runCurrent()
        assertEquals(listOf(early("call-e7")), f.stream.leaves)
        assertEquals(1, f.stream.joins.size)
    }

    @Test fun anUnansweredRingLeavesItsAudio() = earlyTest(CallingSettings(incomingCallRingTimeoutMillis = 5_000)) { f ->
        val call = f.handler.startCall("call-e8", callData); runCurrent()
        advanceTimeBy(5_001); runCurrent()
        assertEquals(CallEndReason.NO_ANSWER, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        assertEquals(early("call-e8") to StreamRejectReason.CANCEL, f.stream.rejects.single())
        assertEquals(listOf(early("call-e8")), f.stream.leaves)
    }

    @Test fun aRingTheOtherPhoneTurnsDownLeavesItsAudio() = earlyTest { f ->
        for (reason in listOf(StreamRejectReason.BUSY, StreamRejectReason.DECLINE, StreamRejectReason.TIMEOUT)) {
            val call = f.handler.startCall("call-e9-$reason", callData); runCurrent()
            f.stream.events.onRejected("call-e9-$reason", reason); runCurrent()
            assertIs<ProviderCallState.Ended>(call.state.value)
            assertEquals(early("call-e9-$reason"), f.stream.leaves.last())
        }
        assertEquals(3, f.stream.leaves.size)
        assertEquals(emptyList(), f.stream.rejects)
    }

    @Test fun aRingTheBackendEndsIsWithdrawnAndItsAudioIsLeft() = earlyTest { f ->
        val call = f.handler.startCall("call-e10", callData); runCurrent()
        f.stream.events.onCustomData("call-e10", "server", backendEnd("call-e10")); runCurrent()
        assertEquals(CallEndReason.ENDED_BY_SERVER, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        assertEquals(listOf(early("call-e10") to StreamRejectReason.ENDED_BY_SERVER), f.stream.rejects)
        assertEquals(listOf(early("call-e10")), f.stream.leaves)
    }

    @Test fun aRingTheOtherPhoneSaysTheBackendEndedLeavesItsAudio() = earlyTest { f ->
        val call = f.handler.startCall("call-e10b", callData); runCurrent()
        f.stream.events.onMessage("call-e10b", "1002", buildJsonObject { put("type", "ended_by_server") }); runCurrent()
        assertEquals(CallEndReason.ENDED_BY_SERVER, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        assertEquals(listOf(early("call-e10b")), f.stream.leaves)
        // The other phone's rejection follows, and finds no call: the audio isn't left twice.
        f.stream.events.onRejected("call-e10b", StreamRejectReason.DECLINE); runCurrent()
        assertEquals(listOf(early("call-e10b")), f.stream.leaves)
    }

    @Test fun audioLostWhileTheCallRingsFailsTheCallAndLeavesOnce() = earlyTest { f ->
        val call = f.handler.startCall("call-e11", callData); runCurrent()
        f.stream.events.onCallFailed("call-e11", CallingError(CallingErrorCode.CONNECTION_LOST, "Audio connection lost.")); runCurrent()
        assertEquals(CallingErrorCode.CONNECTION_LOST, assertIs<ProviderCallState.Failed>(call.state.value).error.code)
        assertEquals(listOf(early("call-e11")), f.stream.leaves)
    }

    @Test fun numbersCountFromTheAnswerOnAndNotWhileTheCallRings() = earlyTest { f ->
        val gate = CompletableDeferred<Unit>()
        val call = f.handler.startCall("call-e13", callData); runCurrent()
        f.stream.events.onCallStats("call-e13", StreamStats.Network(NetworkQuality.POOR))
        // Answered, with the audio still joining: the first numbers come now.
        f.stream.gate = gate
        f.stream.events.onAccepted("call-e13"); runCurrent()
        f.stream.events.onCallStats("call-e13", StreamStats.Network(NetworkQuality.EXCELLENT))
        gate.complete(Unit); runCurrent()
        f.stream.events.onRemoteJoined("call-e13"); runCurrent()
        call.hangup(); runCurrent()
        assertEquals(NetworkQuality.EXCELLENT, assertNotNull(call.quality).worstNetworkQuality)
    }

    @Test fun anEarlyJoinedCallThatConnectsLeavesItsAudioOnceWhenHungUp() = earlyTest { f ->
        val call = connectedCall(f, "call-e12")
        call.hangup(); runCurrent()
        assertEquals(listOf(early("call-e12")), f.stream.leaves)
    }

    // "In call" waits for the sound

    @Test fun aCallWhoseTransportSaysWhenSoundFlowsConnectsOnlyThen() = streamTest { f ->
        f.stream.saysWhenSoundFlows = true
        val call = f.handler.startCall("call-s1", callData); runCurrent()
        f.stream.events.onAccepted("call-s1"); runCurrent()
        f.stream.events.onRemoteJoined("call-s1"); runCurrent()
        assertEquals(CallPhase.CONNECTING, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        f.stream.events.onSoundFlowing("call-s1"); runCurrent()
        val connected = assertIs<ProviderCallState.Ongoing>(call.state.value)
        assertEquals(CallPhase.IN_CALL, connected.phase)
        assertNotNull(connected.connectedAtMillis)
    }

    @Test fun soundThatFlowsBeforeTheOtherPhoneIsSeenConnectsTheCallAtOnce() = streamTest { f ->
        f.stream.saysWhenSoundFlows = true
        val call = f.handler.startCall("call-s2", callData); runCurrent()
        f.stream.events.onAccepted("call-s2"); runCurrent()
        f.stream.events.onSoundFlowing("call-s2"); runCurrent()
        assertEquals(CallPhase.CONNECTING, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        f.stream.events.onRemoteJoined("call-s2"); runCurrent()
        assertEquals(CallPhase.IN_CALL, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
    }

    @Test fun wordOfTheSoundFromAJoinMadeWhileRingingDoesNotCount() = earlyTest { f ->
        f.stream.saysWhenSoundFlows = true
        val gate = CompletableDeferred<Unit>()
        val call = f.handler.startCall("call-s6", callData); runCurrent()
        f.stream.events.onSoundFlowing("call-s6")
        // Answered, with the second join still to start its microphone.
        f.stream.events.onRemoteJoined("call-s6"); runCurrent()
        f.stream.gate = gate
        f.stream.events.onAccepted("call-s6"); runCurrent()
        gate.complete(Unit); runCurrent()
        assertEquals(CallPhase.CONNECTING, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        f.stream.events.onSoundFlowing("call-s6"); runCurrent()
        assertEquals(CallPhase.IN_CALL, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
    }

    @Test fun aCallWithNoWordOfItsSoundConnectsAfterAShortWait() = streamTest { f ->
        f.stream.saysWhenSoundFlows = true
        val call = f.handler.startCall("call-s3", callData); runCurrent()
        f.stream.events.onAccepted("call-s3"); runCurrent()
        f.stream.events.onRemoteJoined("call-s3"); runCurrent()
        advanceTimeBy(2_999); runCurrent()
        assertEquals(CallPhase.CONNECTING, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        advanceTimeBy(2); runCurrent()
        assertEquals(CallPhase.IN_CALL, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
    }

    @Test fun aCallWaitingOnlyForItsSoundConnectsWhenTheConnectTimeRunsOut() = streamTest(CallingSettings(callMediaConnectionTimeoutMillis = 2_000)) { f ->
        f.stream.saysWhenSoundFlows = true
        val call = f.handler.startCall("call-s4", callData); runCurrent()
        f.stream.events.onAccepted("call-s4"); runCurrent()
        advanceTimeBy(1_500); runCurrent()
        f.stream.events.onRemoteJoined("call-s4"); runCurrent()
        advanceTimeBy(501); runCurrent()
        assertEquals(CallPhase.IN_CALL, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        assertEquals(emptyList(), f.stream.leaves)
    }

    @Test fun aCallEndedWhileItWaitsForItsSoundStaysEnded() = streamTest { f ->
        f.stream.saysWhenSoundFlows = true
        val call = f.handler.startCall("call-s5", callData); runCurrent()
        f.stream.events.onAccepted("call-s5"); runCurrent()
        f.stream.events.onRemoteJoined("call-s5"); runCurrent()
        call.hangup(); runCurrent()
        advanceTimeBy(3_001); runCurrent()
        assertEquals(CallEndReason.LOCAL_HANGUP, assertIs<ProviderCallState.Ended>(call.state.value).reason)
    }

    private val ringingMessage = buildJsonObject { put("type", "ringing") }

    @Test fun aRingingPhoneTellsTheCaller() = streamTest { f ->
        f.stream.events.onRing(ring("call-30")); runCurrent()
        f.incoming.single().ringing(); runCurrent()
        assertEquals(listOf(StreamCallRef("default", "call-30") to ringingMessage), f.stream.messages)
    }

    @Test fun theCallerShowsThatTheOtherPhoneRingsUntilItAnswers() = streamTest { f ->
        val call = f.handler.startCall("call-31", callData); runCurrent()
        f.stream.events.onMessage("call-31", "1002", ringingMessage); runCurrent()
        assertEquals(PeerStatus.RINGING, assertIs<ProviderCallState.Ongoing>(call.state.value).peer)
        f.stream.events.onAccepted("call-31"); runCurrent()
        assertEquals(PeerStatus.NONE, assertIs<ProviderCallState.Ongoing>(call.state.value).peer)
    }

    @Test fun aMessageFromSomeoneWhoIsNotTheOtherUserIsIgnored() = streamTest { f ->
        val call = f.handler.startCall("call-32", callData); runCurrent()
        f.stream.events.onMessage("call-32", "1003", ringingMessage); runCurrent()
        assertEquals(PeerStatus.NONE, assertIs<ProviderCallState.Ongoing>(call.state.value).peer)
    }

    /** A call this phone made, answered and connected on both phones. */
    @Test fun aFinishedCallCarriesWhatStreamReported() = streamTest { f ->
        val call = connectedCall(f, "call-stats")
        assertNull(call.quality)
        f.stream.events.onCallStats("call-stats", StreamStats.Network(NetworkQuality.GOOD))
        f.stream.events.onCallStats("call-stats", StreamStats.Server("sfu-made-up.example", "session-1"))
        f.stream.events.onCallStats("call-stats", StreamStats.Sample(bytesSent = 4_000, bytesReceived = 6_000, packetsLost = 0, packetsReceived = 50))
        // Another call's report is dropped.
        f.stream.events.onCallStats("other", StreamStats.Network(NetworkQuality.POOR))
        // The numbers so far, during the call.
        assertEquals(6_000, assertNotNull(call.liveQuality.value).bytesReceived)
        assertEquals(NetworkQuality.GOOD, call.liveQuality.value?.worstNetworkQuality)
        // Stream's own numbers so far come with them.
        assertEquals("session-1", assertNotNull(call.liveProviderStats.value)["session_id"]?.jsonPrimitive?.content)
        call.hangup(); runCurrent()
        assertNull(call.liveQuality.value)
        assertNull(call.liveProviderStats.value)
        val quality = assertNotNull(call.quality)
        assertEquals(NetworkQuality.GOOD, quality.worstNetworkQuality)
        assertEquals(6_000, quality.bytesReceived)
        assertEquals(true, quality.remoteAudioReceived)
        assertEquals("session-1", call.providerStats?.get("session_id")?.jsonPrimitive?.content)
    }

    @Test fun aCallStreamReportedNothingAboutHasNoNumbers() = streamTest { f ->
        val call = connectedCall(f, "call-quiet")
        call.hangup(); runCurrent()
        assertNull(call.quality); assertNull(call.providerStats)
    }

    @Test fun aShutdownDuringACallKeepsItsNumbers() = runTest {
        val stream = RecordingTransport()
        val handler = StreamCallingHandler({ stream }, backgroundScope)
        assertIs<CommandResult.Accepted>(handler.connect(connectData, { null }, CallingSettings()))
        val call = handler.startCall("call-shut", callData); runCurrent()
        stream.events.onAccepted("call-shut"); runCurrent()
        stream.events.onRemoteJoined("call-shut"); runCurrent()
        stream.events.onCallStats("call-shut", StreamStats.Network(NetworkQuality.EXCELLENT))
        handler.dispose(); runCurrent()
        assertIs<ProviderCallState.Ended>(call.state.value)
        assertEquals(NetworkQuality.EXCELLENT, assertNotNull(call.quality).worstNetworkQuality)
    }

    private fun TestScope.connectedCall(f: Fixture, callId: String): ProviderCall {
        val call = f.handler.startCall(callId, callData); runCurrent()
        f.stream.events.onAccepted(callId); runCurrent()
        f.stream.events.onRemoteJoined(callId); runCurrent()
        assertEquals(CallPhase.IN_CALL, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        return call
    }

    @Test fun holdSilencesTheCallTellsTheOtherPhoneAndKeepsAMuteForLater() = streamTest { f ->
        val call = connectedCall(f, "call-40")
        assertIs<CommandResult.Accepted>(call.setOnHold(true)); runCurrent()
        assertEquals(true, assertIs<ProviderCallState.Ongoing>(call.state.value).onHold)
        assertEquals(listOf(true to false), f.stream.holds)
        assertEquals(buildJsonObject { put("type", "hold") }, f.stream.messages.last().second)
        // A mute chosen while held reaches Stream only when the call resumes.
        assertIs<CommandResult.Accepted>(call.setMicrophoneMuted(true)); runCurrent()
        assertEquals(emptyList(), f.stream.mutes)
        assertIs<CommandResult.Accepted>(call.setOnHold(false)); runCurrent()
        assertEquals(listOf(true to false, false to true), f.stream.holds)
        assertEquals(buildJsonObject { put("type", "resume") }, f.stream.messages.last().second)
        assertEquals(false, assertIs<ProviderCallState.Ongoing>(call.state.value).onHold)
    }

    @Test fun aCallThatIsNotInProgressCannotBeHeld() = streamTest { f ->
        val call = f.handler.startCall("call-41", callData); runCurrent()
        assertEquals(CallingErrorCode.INVALID_STATE, assertIs<CommandResult.Rejected>(call.setOnHold(true)).error.code)
        assertEquals(emptyList(), f.stream.holds)
    }

    @Test fun theOtherPhonesHoldShowsUntilItResumes() = streamTest { f ->
        val call = connectedCall(f, "call-42")
        f.stream.events.onMessage("call-42", "1002", buildJsonObject { put("type", "hold") }); runCurrent()
        assertEquals(PeerStatus.ON_HOLD, assertIs<ProviderCallState.Ongoing>(call.state.value).peer)
        f.stream.events.onMessage("call-42", "1002", buildJsonObject { put("type", "resume") }); runCurrent()
        val back = assertIs<ProviderCallState.Ongoing>(call.state.value)
        assertEquals(CallPhase.IN_CALL to PeerStatus.NONE, back.phase to back.peer)
    }

    private fun backendEnd(callId: String) = buildJsonObject {
        // Agora's keys too: a backend may send the same message for both providers.
        put("lokal_calling", buildJsonObject { put("call_id", callId); put("action", "end"); put("channel_name", "made-up"); put("version", 1) })
    }

    @Test fun theBackendsEndEndsTheCallAndLeavesItsAudio() = streamTest { f ->
        val call = connectedCall(f, "call-60")
        f.stream.events.onCustomData("call-60", "server", backendEnd("call-60")); runCurrent()
        assertEquals(CallEndReason.ENDED_BY_SERVER, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        assertEquals(listOf(StreamCallRef("default", "call-60")), f.stream.leaves)
    }

    @Test fun aPhoneTheBackendEndedTellsTheOtherPhoneBeforeItLeaves() = streamTest { f ->
        connectedCall(f, "call-64")
        val telling = CompletableDeferred<Unit>().also { f.stream.sendGate = it }
        f.stream.events.onCustomData("call-64", "server", backendEnd("call-64")); runCurrent()
        assertEquals(buildJsonObject { put("type", "ended_by_server") }, f.stream.messages.last().second)
        assertEquals(emptyList(), f.stream.leaves)
        telling.complete(Unit); runCurrent()
        assertEquals(listOf(StreamCallRef("default", "call-64")), f.stream.leaves)
    }

    @Test fun theOtherPhonesWordThatTheBackendEndedTheCallEndsItTheSameWay() = streamTest { f ->
        val call = connectedCall(f, "call-65")
        f.stream.events.onMessage("call-65", "1002", buildJsonObject { put("type", "ended_by_server") }); runCurrent()
        assertEquals(CallEndReason.ENDED_BY_SERVER, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        assertEquals(listOf(StreamCallRef("default", "call-65")), f.stream.leaves)
    }

    @Test fun theBackendsEndOfACallStillRingingWithdrawsTheRingWithItsReason() = streamTest { f ->
        val call = f.handler.startCall("call-66", callData); runCurrent()
        f.stream.events.onCustomData("call-66", "server", backendEnd("call-66")); runCurrent()
        assertEquals(CallEndReason.ENDED_BY_SERVER, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        assertEquals(listOf(StreamCallRef("default", "call-66") to StreamRejectReason.ENDED_BY_SERVER), f.stream.rejects)
    }

    @Test fun aRingWithdrawnBecauseTheBackendEndedTheCallEndsWithThatReason() = streamTest { f ->
        f.stream.events.onRing(ring("call-67")); runCurrent()
        f.stream.events.onEnded("call-67", StreamRejectReason.ENDED_BY_SERVER); runCurrent()
        assertEquals(CallEndReason.ENDED_BY_SERVER, assertIs<ProviderCallState.Ended>(f.incoming.single().state.value).reason)
    }

    private fun push(action: String, callId: String, more: JsonObjectBuilder.() -> Unit = {}): CallPush =
        Json.decodeFromJsonElement(CallPush.serializer(), buildJsonObject {
            put("action", action); put("call_id", callId); put("provider", "stream"); put("expires_at", Long.MAX_VALUE); more()
        })

    @Test fun aRingPushRingsTheCallOnceStreamIsConnected() = streamTest { f ->
        f.stream.events.onDisconnected(null); runCurrent()
        f.stream.stillRinging["call-70"] = ring("call-70")
        f.handler.receivePush(push("ring", "call-70")); runCurrent()
        assertEquals(emptyList(), f.stream.asked)
        f.stream.events.onConnected(); runCurrent()
        assertEquals(listOf(StreamCallRef("default", "call-70")), f.stream.asked)
        assertEquals("call-70", f.incoming.single().context.callId)
    }

    @Test fun aRingPushAsksForTheCallTypeItNames() = streamTest { f ->
        f.handler.receivePush(push("ring", "call-71") { put("provider_data", buildJsonObject { put("stream_call_type", "audio_room") }) }); runCurrent()
        assertEquals(listOf(StreamCallRef("audio_room", "call-71")), f.stream.asked)
    }

    @Test fun aRingPushForACallThatIsOverDoesNotRing() = streamTest { f ->
        f.handler.receivePush(push("ring", "call-72")); runCurrent()
        assertEquals(1, f.stream.asked.size)
        assertEquals(emptyList(), f.incoming)
    }

    @Test fun aRingPushAndStreamsOwnRingRingOnce() = streamTest { f ->
        f.stream.stillRinging["call-73"] = ring("call-73")
        f.stream.events.onRing(ring("call-73")); runCurrent()
        f.handler.receivePush(push("ring", "call-73")); runCurrent()
        assertEquals(1, f.incoming.size)
        assertEquals(emptyList(), f.stream.asked)
    }

    @Test fun aCancelPushStopsTheRingWithItsReason() = streamTest { f ->
        f.stream.events.onRing(ring("call-74")); runCurrent()
        f.handler.receivePush(push("cancel", "call-74") { put("reason", "answered_elsewhere") }); runCurrent()
        assertEquals(CallEndReason.ANSWERED_ELSEWHERE, assertIs<ProviderCallState.Ended>(f.incoming.single().state.value).reason)
    }

    @Test fun aRingAfterItsCancelPushDoesNotRing() = streamTest { f ->
        f.stream.stillRinging["call-75"] = ring("call-75")
        f.handler.receivePush(push("cancel", "call-75")); runCurrent()
        f.handler.receivePush(push("ring", "call-75")); runCurrent()
        f.stream.events.onRing(ring("call-75")); runCurrent()
        assertEquals(emptyList(), f.incoming)
    }

    @Test fun theBackendsEndOfARingingCallStopsTheRing() = streamTest { f ->
        f.stream.events.onRing(ring("call-61")); runCurrent()
        f.stream.events.onCustomData("call-61", "server", backendEnd("call-61")); runCurrent()
        assertEquals(CallEndReason.ENDED_BY_SERVER, assertIs<ProviderCallState.Ended>(f.incoming.single().state.value).reason)
        assertEquals(listOf(StreamCallRef("default", "call-61") to StreamRejectReason.DECLINE), f.stream.rejects)
    }

    @Test fun onlyTheBackendsEndOfThisCallEndsIt() = streamTest { f ->
        val call = connectedCall(f, "call-62")
        // From the other phone, as custom data and as a phone's message.
        f.stream.events.onCustomData("call-62", "1002", backendEnd("call-62")); runCurrent()
        f.stream.events.onMessage("call-62", "1002", buildJsonObject { put("type", "end") }); runCurrent()
        // Naming another call, sent on another call, and an action that isn't an end.
        f.stream.events.onCustomData("call-62", "server", backendEnd("call-other")); runCurrent()
        f.stream.events.onCustomData("call-other", "server", backendEnd("call-other")); runCurrent()
        f.stream.events.onCustomData("call-62", "server", buildJsonObject {
            put("lokal_calling", buildJsonObject { put("call_id", "call-62"); put("action", "hold") })
        }); runCurrent()
        val now = assertIs<ProviderCallState.Ongoing>(call.state.value)
        assertEquals(CallPhase.IN_CALL to PeerStatus.NONE, now.phase to now.peer)
    }

    @Test fun theBackendsAppMessageReachesTheAppUnread() = streamTest { f ->
        val got = mutableListOf<JsonObject>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { f.handler.backendMessages.collect { got += it } }
        connectedCall(f, "call-63")
        val app = buildJsonObject { put("type", "GAME_SWITCHED") }
        f.stream.events.onCustomData("call-63", "server", buildJsonObject { put("app", app) }); runCurrent()
        // The other phone can't pass for the backend.
        f.stream.events.onCustomData("call-63", "1002", buildJsonObject { put("app", app) }); runCurrent()
        assertEquals(listOf(app), got)
    }

    @Test fun thisPhonesDroppedAudioShowsReconnectingAndComesBack() = streamTest { f ->
        val call = connectedCall(f, "call-20")
        f.stream.events.onCallReconnecting("call-20"); runCurrent()
        val waiting = assertIs<ProviderCallState.Ongoing>(call.state.value)
        assertEquals(CallPhase.RECONNECTING to PeerStatus.NONE, waiting.phase to waiting.peer)
        f.stream.events.onCallReconnected("call-20"); runCurrent()
        assertEquals(CallPhase.IN_CALL, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        // The wait ended with the reconnect: nothing fails the call later.
        advanceTimeBy(60_000); runCurrent()
        assertIs<ProviderCallState.Ongoing>(call.state.value)
    }

    @Test fun audioThatStaysDroppedFailsTheCallAfterTheReconnectTime() = streamTest(CallingSettings(callReconnectTimeoutMillis = 8_000)) { f ->
        val call = connectedCall(f, "call-21")
        f.stream.events.onCallReconnecting("call-21"); runCurrent()
        advanceTimeBy(7_999); runCurrent()
        assertIs<ProviderCallState.Ongoing>(call.state.value)
        advanceTimeBy(2); runCurrent()
        assertEquals(CallingErrorCode.CONNECTION_LOST, assertIs<ProviderCallState.Failed>(call.state.value).error.code)
        assertEquals(listOf(StreamCallRef("default", "call-21")), f.stream.leaves)
    }

    @Test fun aPeerThatLeavesAndJoinsAgainKeepsTheCall() = streamTest { f ->
        val call = connectedCall(f, "call-22")
        f.stream.events.onRemoteLeft("call-22"); runCurrent()
        val waiting = assertIs<ProviderCallState.Ongoing>(call.state.value)
        assertEquals(CallPhase.RECONNECTING to PeerStatus.RECONNECTING, waiting.phase to waiting.peer)
        f.stream.events.onRemoteJoined("call-22"); runCurrent()
        val back = assertIs<ProviderCallState.Ongoing>(call.state.value)
        assertEquals(CallPhase.IN_CALL to PeerStatus.NONE, back.phase to back.peer)
        advanceTimeBy(60_000); runCurrent()
        assertIs<ProviderCallState.Ongoing>(call.state.value)
        assertEquals(emptyList(), f.stream.leaves)
    }

    @Test fun aPeerThatLeavesForGoodFailsTheCallAsALostConnection() = streamTest { f ->
        val call = connectedCall(f, "call-23")
        f.stream.events.onRemoteLeft("call-23"); runCurrent()
        advanceTimeBy(StreamCallingHandler.PEER_REJOIN_MILLIS + 1); runCurrent()
        val error = assertIs<ProviderCallState.Failed>(call.state.value).error
        assertEquals(CallingErrorCode.CONNECTION_LOST to "The other phone lost its connection.", error.code to error.message)
        assertEquals(listOf(StreamCallRef("default", "call-23")), f.stream.leaves)
    }

    @Test fun aHangUpWhileReconnectingStillEndsTheCallAsAHangUp() = streamTest { f ->
        val call = connectedCall(f, "call-24")
        f.stream.events.onCallReconnecting("call-24"); runCurrent()
        f.stream.events.onEnded("call-24"); runCurrent()
        assertEquals(CallEndReason.REMOTE_HANGUP, assertIs<ProviderCallState.Ended>(call.state.value).reason)
    }

    @Test fun audioJoinsWithTheMuteAndRouteChosenWhileRinging() = streamTest { f ->
        val call = f.handler.startCall("call-9", callData); runCurrent()
        call.setMicrophoneMuted(true); call.selectAudioRoute(AudioRoute.SPEAKER)
        f.stream.events.onAccepted("call-9"); runCurrent()
        assertEquals(Triple(StreamCallRef("default", "call-9"), true, AudioRoute.SPEAKER), f.stream.joins.single())
    }

    @Test fun streamsAudioDevicesAreListedAndItsRouteIsFollowed() = streamTest { f ->
        val call = f.handler.startCall("call-90", callData); runCurrent()
        f.stream.events.onAccepted("call-90"); runCurrent()
        val buds = AudioDevice(AudioRoute.BLUETOOTH, "Test Buds")
        // Earbuds connect, and Stream moves the sound to them by itself.
        f.stream.events.onAudioDevices("call-90", listOf(AudioDevice(AudioRoute.EARPIECE), AudioDevice(AudioRoute.SPEAKER), buds), AudioRoute.BLUETOOTH)
        val state = assertIs<ProviderCallState.Ongoing>(call.state.value)
        assertEquals(listOf(AudioRoute.EARPIECE, AudioRoute.SPEAKER, AudioRoute.BLUETOOTH), state.audioDevices.map { it.route })
        assertEquals("Test Buds", state.audioDevices.last().name)
        assertEquals(AudioRoute.BLUETOOTH, state.audioRoute)
        // A report that doesn't say where the sound plays keeps the route.
        f.stream.events.onAudioDevices("call-90", listOf(AudioDevice(AudioRoute.EARPIECE), AudioDevice(AudioRoute.SPEAKER), buds), null)
        assertEquals(AudioRoute.BLUETOOTH, assertIs<ProviderCallState.Ongoing>(call.state.value).audioRoute)
    }

    @Test fun aPhoneWithOnlyASpeakerPlaysThere() = streamTest { f ->
        val call = f.handler.startCall("call-93", callData); runCurrent()
        f.stream.events.onAccepted("call-93"); runCurrent()
        // No earpiece, and Stream doesn't say where the sound plays.
        f.stream.events.onAudioDevices("call-93", listOf(AudioDevice(AudioRoute.SPEAKER)), null)
        assertEquals(AudioRoute.SPEAKER, assertIs<ProviderCallState.Ongoing>(call.state.value).audioRoute)
    }

    @Test fun anyListedDeviceCanBePickedAndOneThatIsNotListedIsRefused() = streamTest { f ->
        val call = f.handler.startCall("call-91", callData); runCurrent()
        f.stream.events.onAccepted("call-91"); runCurrent()
        // Before Stream lists its devices: the earpiece and the speaker only.
        assertIs<CommandResult.Rejected>(call.selectAudioRoute(AudioRoute.BLUETOOTH))
        f.stream.events.onAudioDevices("call-91", listOf(AudioDevice(AudioRoute.SPEAKER), AudioDevice(AudioRoute.WIRED_HEADSET), AudioDevice(AudioRoute.BLUETOOTH, "Test Buds")), AudioRoute.WIRED_HEADSET)
        assertEquals(CommandResult.Accepted, call.selectAudioRoute(AudioRoute.BLUETOOTH))
        assertEquals(AudioRoute.BLUETOOTH, assertIs<ProviderCallState.Ongoing>(call.state.value).audioRoute)
        // A wired headset hides the earpiece, as on a phone call.
        assertIs<CommandResult.Rejected>(call.selectAudioRoute(AudioRoute.EARPIECE))
        assertEquals(listOf(AudioRoute.BLUETOOTH), f.stream.routes)
    }

    @Test fun audioDevicesOfACallThatHasNotJoinedAreNotTaken() = streamTest { f ->
        val call = f.handler.startCall("call-92", callData); runCurrent()
        f.stream.events.onAudioDevices("call-92", listOf(AudioDevice(AudioRoute.SPEAKER)), AudioRoute.SPEAKER)
        val state = assertIs<ProviderCallState.Ongoing>(call.state.value)
        assertEquals(emptyList(), state.audioDevices)
        assertEquals(AudioRoute.EARPIECE, state.audioRoute)
    }

    @Test fun aFailedRingFailsTheCall() = streamTest { f ->
        f.stream.ringError = CallingError(CallingErrorCode.PROVIDER_FAILURE, "Stream refused the ring.")
        val call = f.handler.startCall("call-10", callData); runCurrent()
        assertEquals(f.stream.ringError, assertIs<ProviderCallState.Failed>(call.state.value).error)
    }

    @Test fun aRingRequestThatNeverReturnsFailsTheCallAndWithdrawsTheRing() = streamTest(CallingSettings(callStepTimeoutMillis = 4_000)) { f ->
        f.stream.ringReturns = false
        val call = f.handler.startCall("call-50", callData); runCurrent()
        assertEquals(CallPhase.PREPARING, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        advanceTimeBy(4_001); runCurrent()
        assertEquals(CallingErrorCode.TIMEOUT, assertIs<ProviderCallState.Failed>(call.state.value).error.code)
        assertEquals(listOf(StreamCallRef("default", "call-50") to StreamRejectReason.CANCEL), f.stream.rejects)
    }

    @Test fun aRingRequestThatRunsOutOfTimeAfterTheAnswerLeavesTheCallAlone() = streamTest(CallingSettings(callStepTimeoutMillis = 4_000)) { f ->
        f.stream.ringReturns = false
        val call = f.handler.startCall("call-57", callData); runCurrent()
        f.stream.events.onAccepted("call-57"); runCurrent()
        advanceTimeBy(4_001); runCurrent()
        assertIs<ProviderCallState.Ongoing>(call.state.value)
        assertEquals(emptyList(), f.stream.rejects)
    }

    @Test fun aRingRequestThatFailsAfterTheAnswerLeavesTheCallAlone() = streamTest { f ->
        val returning = CompletableDeferred<Unit>().also { f.stream.ringGate = it }
        f.stream.ringError = CallingError(CallingErrorCode.TIMEOUT, "made-up failure")
        val call = f.handler.startCall("call-58", callData); runCurrent()
        f.stream.events.onAccepted("call-58"); runCurrent()
        returning.complete(Unit); runCurrent()
        assertIs<ProviderCallState.Ongoing>(call.state.value)
    }

    @Test fun aDisconnectCancelledInItsWaitStillClosesTheLogin() = streamTest { f ->
        f.handler.startCall("call-59", callData); runCurrent()
        f.stream.gate = CompletableDeferred()
        val closing = launch { f.handler.disconnect() }; runCurrent()
        assertEquals(0, f.stream.disconnects)
        closing.cancel(); closing.join()
        assertEquals(1, f.stream.disconnects)
    }

    @Test fun aRingPushForACallStreamSaysIsOverTellsCoreItWontRing() = streamTest { f ->
        val told = mutableListOf<String>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { f.handler.pushedCallsNotRinging.collect { told += it } }
        f.stream.stillRinging["call-77"] = ring("call-77")
        f.handler.receivePush(push("ring", "call-77")); runCurrent()
        f.handler.receivePush(push("ring", "call-78")); runCurrent()
        assertEquals(listOf("call-78"), told)
    }

    @Test fun aLateAnswerAboutAPushedCallThatAlreadyRangHereChangesNothing() = streamTest { f ->
        val told = mutableListOf<String>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { f.handler.pushedCallsNotRinging.collect { told += it } }
        val answering = CompletableDeferred<Unit>().also { f.stream.lookupGate = it }
        f.handler.receivePush(push("ring", "call-87")); runCurrent()
        // Stream's own ring comes first. Stream's answer, which comes after, says the call isn't ringing.
        f.stream.events.onRing(ring("call-87")); runCurrent()
        assertEquals(1, f.incoming.size)
        answering.complete(Unit); runCurrent()
        assertEquals(emptyList(), told)
        assertEquals(emptyList(), f.stream.leaves)
        assertEquals(CallPhase.INCOMING, assertIs<ProviderCallState.Ongoing>(f.incoming.single().state.value).phase)
    }

    @Test fun aRingPushThatExpiredBeforeStreamConnectedDoesNotRing() = streamTest { f ->
        f.stream.events.onDisconnected(null); runCurrent()
        f.stream.stillRinging["call-76"] = ring("call-76")
        f.handler.receivePush(push("ring", "call-76") { put("expires_at", 1L) }); runCurrent()
        f.stream.events.onConnected(); runCurrent()
        assertEquals(emptyList(), f.stream.asked)
        assertEquals(emptyList(), f.incoming)
    }

    @Test fun aRingWithUnreadableCallDataIsRefusedAndNeverRings() = streamTest { f ->
        val custom = buildJsonObject { put("call_type", "video"); put("metadata", 123) }
        f.stream.events.onRing(StreamInvitation(StreamCallRef("default", "call-51"), "1002", custom)); runCurrent()
        assertEquals(emptyList(), f.incoming)
        assertEquals(listOf(StreamCallRef("default", "call-51") to StreamRejectReason.DECLINE), f.stream.rejects)
    }

    @Test fun aMuteThatStreamRefusesAfterTheJoinIsNotShown() = streamTest { f ->
        val joining = CompletableDeferred<Unit>().also { f.stream.gate = it }
        val call = f.handler.startCall("call-52", callData); runCurrent()
        f.stream.events.onAccepted("call-52"); runCurrent()
        assertIs<CommandResult.Accepted>(call.setMicrophoneMuted(true))
        f.stream.refusesMute = true
        joining.complete(Unit); runCurrent()
        assertEquals(false, assertIs<ProviderCallState.Ongoing>(call.state.value).microphoneMuted)
        // The numbers follow: this phone's speech counts, since it isn't muted.
        f.stream.events.onConnected(); runCurrent()
        f.stream.events.onCallStats("call-52", StreamStats.Speaking(local = true, speaking = true)); runCurrent()
        assertEquals(true, assertNotNull(call.liveQuality.value).localSpeaking)
    }

    @Test fun noCallStartsWhileADisconnectIsClosingTheConnection() = streamTest { f ->
        f.handler.startCall("call-53", callData); runCurrent()
        val telling = CompletableDeferred<Unit>().also { f.stream.gate = it }
        val closing = launch { f.handler.disconnect() }; runCurrent()
        val late = f.handler.startCall("call-54", callData)
        assertEquals(CallingErrorCode.PROVIDER_UNAVAILABLE, assertIs<ProviderCallState.Failed>(late.state.value).error.code)
        telling.complete(Unit); closing.join()
        assertEquals(1, f.stream.disconnects)
    }

    @Test fun aReconnectWhileADisconnectIsClosingDoesNotShowConnectedAgain() = streamTest { f ->
        f.handler.startCall("call-56", callData); runCurrent()
        val telling = CompletableDeferred<Unit>().also { f.stream.gate = it }
        val closing = launch { f.handler.disconnect() }; runCurrent()
        f.stream.events.onConnected(); runCurrent()
        assertEquals(ConnectionState.DISCONNECTED, f.handler.connection.value.state)
        telling.complete(Unit); closing.join()
        assertEquals(ConnectionState.DISCONNECTED, f.handler.connection.value.state)
        assertEquals(1, f.stream.disconnects)
    }

    @Test fun aCallWaitsWhileStreamsLoginReconnectsAndGoesOnWhenItIsBack() = streamTest { f ->
        val call = connectedCall(f, "call-80")
        f.stream.events.onReconnecting(); runCurrent()
        assertEquals(CallPhase.RECONNECTING, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        advanceTimeBy(20_000); runCurrent()
        f.stream.events.onConnected(); runCurrent()
        assertEquals(CallPhase.IN_CALL, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        advanceTimeBy(60_000); runCurrent()
        assertEquals(CallPhase.IN_CALL, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
    }

    @Test fun aCallWhoseLoginIsLostForGoodEndsWithTheLoginsErrorAfterTheWait() = streamTest(CallingSettings(callReconnectTimeoutMillis = 10_000)) { f ->
        val call = connectedCall(f, "call-81")
        f.stream.events.onDisconnected(streamTokenRefused("made-up reason", "40")); runCurrent()
        assertEquals(CallPhase.RECONNECTING, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        advanceTimeBy(9_999); runCurrent()
        assertIs<ProviderCallState.Ongoing>(call.state.value)
        advanceTimeBy(2); runCurrent()
        assertEquals(CallingErrorCode.CREDENTIAL_FAILURE, assertIs<ProviderCallState.Failed>(call.state.value).error.code)
        assertEquals(listOf(StreamCallRef("default", "call-81")), f.stream.leaves)
    }

    @Test fun aCallWhoseLoginNeverReconnectsEndsAsAConnectionLost() = streamTest(CallingSettings(callReconnectTimeoutMillis = 10_000)) { f ->
        val call = connectedCall(f, "call-82")
        f.stream.events.onReconnecting(); runCurrent()
        advanceTimeBy(10_001); runCurrent()
        assertEquals(CallingErrorCode.CONNECTION_LOST, assertIs<ProviderCallState.Failed>(call.state.value).error.code)
    }

    @Test fun aLoginLostWhileTheAudioJoinsIsWaitedForOnceTheCallConnects() = streamTest(CallingSettings(callReconnectTimeoutMillis = 10_000)) { f ->
        val call = f.handler.startCall("call-84", callData); runCurrent()
        f.stream.events.onAccepted("call-84"); runCurrent()
        f.stream.events.onReconnecting(); runCurrent()
        assertEquals(CallPhase.CONNECTING, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        f.stream.events.onRemoteJoined("call-84"); runCurrent()
        assertEquals(CallPhase.RECONNECTING, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        advanceTimeBy(10_001); runCurrent()
        assertEquals(CallingErrorCode.CONNECTION_LOST, assertIs<ProviderCallState.Failed>(call.state.value).error.code)
    }

    @Test fun aLoginLostForAReasonThatIsNotTheTokenEndsTheCallAsAConnectionLost() = streamTest(CallingSettings(callReconnectTimeoutMillis = 10_000)) { f ->
        val call = connectedCall(f, "call-85")
        f.stream.events.onDisconnected(CallingError(CallingErrorCode.PROVIDER_FAILURE, "made-up failure", "99")); runCurrent()
        advanceTimeBy(10_001); runCurrent()
        val error = assertIs<ProviderCallState.Failed>(call.state.value).error
        assertEquals(CallingErrorCode.CONNECTION_LOST, error.code)
        assertTrue("made-up failure" in error.message)
        assertEquals("99", error.providerCode)
    }

    @Test fun aRingPushStreamCantBeAskedAboutNeitherRingsNorTellsCoreItWontRing() = streamTest { f ->
        val told = mutableListOf<String>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { f.handler.pushedCallsNotRinging.collect { told += it } }
        f.stream.lookupFails += "call-86"
        f.handler.receivePush(push("ring", "call-86")); runCurrent()
        assertEquals(1, f.stream.asked.size)
        assertEquals(emptyList(), f.incoming)
        assertEquals(emptyList(), told)
    }

    @Test fun anOldLoginsLateTokenAnswerDoesNotMarkTheNewLogin() = runTest {
        val stream = RecordingTransport()
        val handler = StreamCallingHandler({ stream }, backgroundScope)
        val gate = CompletableDeferred<Unit>()
        handler.connect(connectData, { gate.await(); null })
        val old = stream.events
        val asking = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { old.userToken() }
        // Connecting again with the same data keeps the login, so the first one is closed.
        handler.disconnect()
        handler.connect(connectData, { buildJsonObject { put("user_token", "made-up-user-token") } })
        assertTrue(old !== stream.events)
        gate.complete(Unit); runCurrent()
        assertTrue(asking.isCompleted)
        stream.events.onDisconnected(CallingError(CallingErrorCode.PROVIDER_FAILURE, "made-up failure")); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_FAILURE, assertNotNull(handler.connection.value.error).code)
    }

    @Test fun aRingingCallIsLeftAloneWhenStreamsLoginReconnects() = streamTest { f ->
        val call = f.handler.startCall("call-83", callData); runCurrent()
        f.stream.events.onReconnecting(); runCurrent()
        assertEquals(CallPhase.OUTGOING, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
    }

    @Test fun aLoginThatFailsAfterTheHostGaveNoTokenIsACredentialFailure() = runTest {
        val stream = RecordingTransport()
        val handler = StreamCallingHandler({ stream }, backgroundScope)
        handler.connect(connectData, { null })
        assertEquals(null, stream.events.userToken())
        stream.events.onDisconnected(CallingError(CallingErrorCode.PROVIDER_FAILURE, "made-up failure")); runCurrent()
        val error = assertNotNull(handler.connection.value.error)
        assertEquals(CallingErrorCode.CREDENTIAL_FAILURE, error.code)
        assertTrue("made-up failure" in error.message)
    }

    @Test fun aLoginThatFailsAfterTheHostGaveATokenKeepsItsOwnError() = runTest {
        val stream = RecordingTransport()
        val handler = StreamCallingHandler({ stream }, backgroundScope)
        handler.connect(connectData, { buildJsonObject { put("user_token", "fresh-token") } })
        assertEquals("fresh-token", stream.events.userToken())
        stream.events.onDisconnected(CallingError(CallingErrorCode.PROVIDER_FAILURE, "made-up failure")); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_FAILURE, handler.connection.value.error?.code)
    }

    @Test fun aTokenStreamRefusesIsACredentialFailureWithStreamsCode() {
        val error = streamTokenRefused("made-up reason", "40")
        assertEquals(CallingError(CallingErrorCode.CREDENTIAL_FAILURE, "Stream refused the login token: made-up reason", "40"), error)
        assertEquals(setOf(5, 40, 41, 42, 43), STREAM_TOKEN_ERROR_CODES)
    }

    @Test fun aConnectRefusedDuringACallKeepsTheLoginsTokenSource() = runTest {
        val stream = RecordingTransport()
        val handler = StreamCallingHandler({ stream }, backgroundScope)
        handler.connect(connectData, { buildJsonObject { put("user_token", "fresh-token") } })
        handler.startCall("call-55", callData); runCurrent()
        val other = buildJsonObject { put("api_key", "made-up-key"); put("user_id", "1003"); put("user_token", "made-up-token") }
        assertEquals(CallingErrorCode.PROVIDER_BUSY, assertIs<CommandResult.Rejected>(handler.connect(other, { null })).error.code)
        assertEquals("fresh-token", stream.events.userToken())
        handler.dispose()
    }

    @Test fun aNewTokenIsAskedFromTheHostForTheConnectedUser() = runTest {
        val stream = RecordingTransport()
        val handler = StreamCallingHandler({ stream }, backgroundScope)
        var asked: JsonObject? = null
        handler.connect(connectData, { asked = it; buildJsonObject { put("user_token", "fresh-token") } })
        assertEquals("fresh-token", stream.events.userToken())
        assertEquals(buildJsonObject { put("user_id", "1001") }, assertNotNull(asked))
        // The host has no token: Stream gets none.
        handler.connect(buildJsonObject { put("api_key", "made-up-key"); put("user_id", "1003"); put("user_token", "made-up-token") }, { null })
        assertNull(stream.events.userToken())
        handler.dispose()
    }

    @Test fun aLoginThatNeverAnswersTimesOut() = runTest {
        val stream = RecordingTransport().apply { answersConnect = false }
        val handler = StreamCallingHandler({ stream }, backgroundScope)
        val result = handler.connect(connectData, { null }, CallingSettings(providerConnectionTimeoutMillis = 3_000))
        assertEquals(CallingErrorCode.TIMEOUT, assertIs<CommandResult.Rejected>(result).error.code)
        assertEquals(ConnectionState.DISCONNECTED, handler.connection.value.state)
        assertEquals(1, stream.disconnects)
    }
}

/** A transport that records what the handler sends to Stream. */
private class RecordingTransport : StreamTransport {
    class Ring(val call: StreamCallRef, val peerId: String, val custom: JsonObject, val ringMillis: Long)
    lateinit var events: StreamTransportEvents
    var answersConnect = true
    var ringError: CallingError? = null
    /** False: the request to ring never comes back. */
    var ringReturns = true
    /** While set and not done, the request to ring waits for it. */
    var ringGate: CompletableDeferred<Unit>? = null
    /** While set and not done, a reject or a join waits for it. */
    var gate: CompletableDeferred<Unit>? = null
    var refusesMute = false
    val rings = mutableListOf<Ring>()
    val rejects = mutableListOf<Pair<StreamCallRef, String>>()
    val joins = mutableListOf<Triple<StreamCallRef, Boolean, AudioRoute>>()
    val leaves = mutableListOf<StreamCallRef>()
    val messages = mutableListOf<Pair<StreamCallRef, JsonObject>>()
    /** While set and not done, a send waits for it. */
    var sendGate: CompletableDeferred<Unit>? = null
    override suspend fun send(call: StreamCallRef, message: JsonObject): CallingError? { messages += call to message; sendGate?.await(); return null }
    var disconnects = 0

    override fun connect(config: StreamConnectPayload, events: StreamTransportEvents) {
        this.events = events
        if (answersConnect) events.onConnected()
    }
    override suspend fun ring(call: StreamCallRef, peerId: String, custom: JsonObject, ringMillis: Long): CallingError? {
        rings += Ring(call, peerId, custom, ringMillis)
        ringGate?.await()
        if (!ringReturns) awaitCancellation()
        return ringError
    }
    /** What Stream says is still ringing, by call ID. */
    val stillRinging = mutableMapOf<String, StreamInvitation>()
    val asked = mutableListOf<StreamCallRef>()
    /** Calls Stream can't be asked about. */
    val lookupFails = mutableSetOf<String>()
    var lookupGate: CompletableDeferred<Unit>? = null
    override suspend fun ringing(call: StreamCallRef): StreamRingAnswer {
        asked += call
        lookupGate?.await()
        if (call.id in lookupFails) return StreamRingAnswer.Unknown
        return stillRinging[call.id]?.let { StreamRingAnswer.Ringing(it) } ?: StreamRingAnswer.Over
    }
    override suspend fun accept(call: StreamCallRef): CallingError? = null
    override suspend fun reject(call: StreamCallRef, reason: String): CallingError? { rejects += call to reason; gate?.await(); return null }
    override var joinsWhileRinging = false
    override var saysWhenSoundFlows = false
    /** What the next joins answer with. */
    var joinError: CallingError? = null
    override suspend fun join(call: StreamCallRef, microphoneMuted: Boolean, route: AudioRoute): CallingError? { joins += Triple(call, microphoneMuted, route); gate?.await(); return joinError }
    override fun leave(call: StreamCallRef) { leaves += call }
    val mutes = mutableListOf<Boolean>()
    val holds = mutableListOf<Pair<Boolean, Boolean>>()
    override fun setMicrophoneMuted(muted: Boolean): CommandResult {
        mutes += muted
        return if (refusesMute) CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "Refused.")) else CommandResult.Accepted
    }
    override fun setOnHold(onHold: Boolean, microphoneMuted: Boolean): CommandResult { holds += onHold to microphoneMuted; return CommandResult.Accepted }
    val routes = mutableListOf<AudioRoute>()
    override fun setAudioRoute(route: AudioRoute): CommandResult { routes += route; return CommandResult.Accepted }
    override fun disconnect() { disconnects++ }
}
