package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.summaries.ByteRate
import com.lokalapps.sdk.calling.internal.summaries.TimelineRecorder
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import com.lokalapps.sdk.calling.testkit.FakeCallingProvider
import com.lokalapps.sdk.core.logging.Log
import com.lokalapps.sdk.core.testkit.RecordingLogger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.*

/** One summary per call, for the app's analytics. Its times run on the test's virtual clock. */
@OptIn(ExperimentalCoroutinesApi::class)
class CallSummaryTest : CallingRuntimeTestBase() {
    private fun TestScope.summaries(s: Setup): List<CallSummary> {
        val heard = mutableListOf<CallSummary>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { s.runtime.callSummaries.collect { heard += it } }
        return heard
    }

    @Test fun anOutgoingCallIsTimedFromCallToRingToConnectWithItsReconnects() = runTest {
        val s = setup(); val heard = summaries(s)
        val setup = CompletableDeferred<Unit>().also { s.provider.setupGate = it }
        val call = s.runtime.call(request("out")); runCurrent()
        advanceTimeBy(300); setup.complete(Unit); runCurrent()
        assertEquals(CallPhase.OUTGOING, call.phase)
        advanceTimeBy(2_000); s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        // Two drops, of 4 s and 1.5 s.
        advanceTimeBy(10_000); s.provider.last().peerReconnects(); runCurrent()
        advanceTimeBy(4_000); s.provider.last().peerReconnects(back = true); runCurrent()
        advanceTimeBy(1_000); s.provider.last().peerReconnects(); runCurrent()
        advanceTimeBy(1_500); s.provider.last().peerReconnects(back = true); runCurrent()
        assertTrue(heard.isEmpty())
        s.provider.last().lasted(18)
        call.hangup(); runCurrent()
        val summary = heard.single()
        assertEquals("out", summary.callId)
        assertEquals(CallingProvider.AGORA, summary.provider)
        assertEquals(CallDirection.OUTGOING, summary.direction)
        assertEquals(300, summary.timeToRingMillis)
        assertEquals(2_300, summary.timeToConnectMillis)
        assertEquals(2, summary.reconnectCount)
        assertEquals(5_500, summary.reconnectMillis)
        assertEquals(18, summary.durationSeconds)
        assertEquals(CallEndReason.LOCAL_HANGUP, summary.endReason)
        assertNull(summary.error)
        assertTrue(summary.connected)
    }

    @Test fun aSummaryThatCanNotBeMadeIsReportedAndTheCallStillEnds() = runTest {
        val log = RecordingLogger().also { Log.setLogger(it) }
        try {
            val s = setup(); val heard = summaries(s)
            val call = s.runtime.call(request("faulty")); runCurrent()
            s.provider.last().move(CallPhase.IN_CALL); runCurrent()
            s.provider.last().statsFault = IllegalStateException("numbers broke")
            call.hangup(); runCurrent()
            // No summary, and the call ended as any other. The next call is not held up.
            assertTrue(heard.isEmpty())
            assertEquals(CallEndReason.LOCAL_HANGUP, assertIs<CallStatus.Ended>(call.status).reason)
            val report = log.entries.single { it.extras["event"] == "call_summary_failed" }
            assertEquals(RecordingLogger.Level.NON_FATAL, report.level)
            assertEquals("faulty", report.extras["call_id"])
            s.provider.last().statsFault = null
            val next = s.runtime.call(request("after")); runCurrent()
            next.hangup(); runCurrent()
            assertEquals("after", heard.single().callId)
        } finally {
            Log.setLogger(null)
        }
    }

    @Test fun anIncomingCallIsTimedFromItsPushToRingingAndFromTheAnswerToConnected() = runTest {
        val s = setup(); val heard = summaries(s)
        val push = CallPush(CallPushAction.RING, "in", CallingProvider.AGORA, expiresAt = Long.MAX_VALUE)
        s.runtime.handlePush(push.toData()); runCurrent()
        advanceTimeBy(700)
        val ring = assertNotNull(s.provider.invite("in")); runCurrent()
        ring.acceptsTo = CallPhase.CONNECTING
        // The user takes five seconds to answer. That wait isn't the provider's.
        advanceTimeBy(5_000)
        assertNotNull(s.runtime.currentCall.value).accept(); runCurrent()
        advanceTimeBy(900); ring.move(CallPhase.IN_CALL); runCurrent()
        ring.ended(CallEndReason.REMOTE_HANGUP); runCurrent()
        val summary = heard.single()
        assertEquals(CallDirection.INCOMING, summary.direction)
        assertEquals(700, summary.timeToRingMillis)
        assertEquals(900, summary.timeToConnectMillis)
        assertEquals(0, summary.reconnectCount)
        assertEquals(CallEndReason.REMOTE_HANGUP, summary.endReason)
    }

    @Test fun anIncomingCallWithNoPushHasNoTimeToRingAndADeclinedOneNeverConnected() = runTest {
        val s = setup(); val heard = summaries(s)
        s.provider.invite("in"); runCurrent()
        advanceTimeBy(2_000)
        assertNotNull(s.runtime.currentCall.value).reject(); runCurrent()
        val summary = heard.single()
        assertNull(summary.timeToRingMillis)
        assertNull(summary.timeToConnectMillis)
        assertFalse(summary.connected)
        assertEquals(0, summary.durationSeconds)
        assertEquals(CallEndReason.DECLINED, summary.endReason)
    }

    @Test fun aConnectedCallCountsItsMutesHoldsRouteChangesAndLongestReconnect() = runTest {
        val s = setup(wallClock = true); val heard = summaries(s)
        advanceTimeBy(50)
        val call = s.runtime.call(request("out")); runCurrent()
        // It rings for two seconds before the other phone answers.
        advanceTimeBy(2_000); s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        // Muted for 3 s, then again for the last 0.5 s of the call.
        advanceTimeBy(1_000); call.microphone.setMuted(true); runCurrent()
        advanceTimeBy(3_000); call.microphone.setMuted(false); runCurrent()
        // On hold once, for 2 s.
        s.provider.last().setOnHold(true); runCurrent()
        advanceTimeBy(2_000); s.provider.last().setOnHold(false); runCurrent()
        // To the speaker, back, and to the speaker again.
        call.audio.select(AudioRoute.SPEAKER); runCurrent()
        call.audio.select(AudioRoute.EARPIECE); runCurrent()
        call.audio.select(AudioRoute.SPEAKER); runCurrent()
        // Two drops, of 4 s and 1.5 s.
        s.provider.last().peerReconnects(); runCurrent()
        advanceTimeBy(4_000); s.provider.last().peerReconnects(back = true); runCurrent()
        s.provider.last().peerReconnects(); runCurrent()
        advanceTimeBy(1_500); s.provider.last().peerReconnects(back = true); runCurrent()
        call.microphone.setMuted(true); runCurrent()
        advanceTimeBy(500)
        call.hangup(); runCurrent()
        val summary = heard.single()
        assertEquals(2_000, summary.ringMillis)
        assertEquals(CallPhase.IN_CALL, summary.endedIn)
        assertEquals(2, summary.muteCount)
        assertEquals(3_500, summary.mutedMillis)
        assertEquals(1, summary.holdCount)
        assertEquals(2_000, summary.heldMillis)
        assertEquals(AudioRoute.SPEAKER, summary.audioRoute)
        assertEquals(3, summary.audioRouteChanges)
        assertEquals(2, summary.reconnectCount)
        assertEquals(4_000, summary.longestReconnectMillis)
        assertFalse(summary.fromPush)
        assertEquals(wallStart + 50, summary.startedAtEpochMillis)
        assertEquals(wallStart + 50 + 2_000 + 1_000 + 3_000 + 2_000 + 4_000 + 1_500 + 500, summary.endedAtEpochMillis)
    }

    @Test fun aCallNobodyAnswersRangUntilItEndedAndEndedWhileRinging() = runTest {
        val s = setup(); val heard = summaries(s)
        val call = s.runtime.call(request("out")); runCurrent()
        assertEquals(CallPhase.OUTGOING, call.phase)
        // Muted and on the speaker while it rings: neither is counted before the call connects.
        call.microphone.setMuted(true); runCurrent()
        call.audio.select(AudioRoute.SPEAKER); runCurrent()
        advanceTimeBy(30_000); s.provider.last().ended(CallEndReason.NO_ANSWER); runCurrent()
        val summary = heard.single()
        assertEquals(30_000, summary.ringMillis)
        assertEquals(CallPhase.OUTGOING, summary.endedIn)
        assertEquals(0, summary.muteCount)
        assertEquals(0, summary.mutedMillis)
        assertEquals(0, summary.longestReconnectMillis)
        assertEquals(0, summary.audioRouteChanges)
        assertEquals(AudioRoute.SPEAKER, summary.audioRoute)
    }

    @Test fun anIncomingCallTheProviderAnswersByItselfStillCountsAsConnected() = runTest {
        val s = setup(); val heard = summaries(s)
        val ring = assertNotNull(s.provider.invite("in")); runCurrent()
        // No accept(): the provider moves the call on.
        advanceTimeBy(4_000); ring.move(CallPhase.CONNECTING); runCurrent()
        advanceTimeBy(600); ring.move(CallPhase.IN_CALL); runCurrent()
        ring.ended(CallEndReason.REMOTE_HANGUP); runCurrent()
        val summary = heard.single()
        assertEquals(4_000, summary.ringMillis)
        assertEquals(600, summary.timeToConnectMillis)
        assertTrue(summary.connected)
    }

    @Test fun aCallThatConnectsMutedCountsOneMuteFromTheConnection() = runTest {
        val s = setup(); val heard = summaries(s)
        val call = s.runtime.call(request("out")); runCurrent()
        call.microphone.setMuted(true); runCurrent()
        advanceTimeBy(5_000); s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        advanceTimeBy(2_000); call.hangup(); runCurrent()
        val summary = heard.single()
        assertEquals(1, summary.muteCount)
        assertEquals(2_000, summary.mutedMillis)
    }

    @Test fun anIncomingCallRangUntilTheAnswerAndSaysWhetherAPushCameFirst() = runTest {
        val s = setup(); val heard = summaries(s)
        // With a push, answered after five seconds.
        s.runtime.handlePush(CallPush(CallPushAction.RING, "in-1", CallingProvider.AGORA, expiresAt = Long.MAX_VALUE).toData()); runCurrent()
        val ring = assertNotNull(s.provider.invite("in-1")); runCurrent()
        ring.acceptsTo = CallPhase.CONNECTING
        advanceTimeBy(5_000)
        assertNotNull(s.runtime.currentCall.value).accept(); runCurrent()
        advanceTimeBy(900); ring.move(CallPhase.IN_CALL); runCurrent()
        ring.ended(CallEndReason.REMOTE_HANGUP); runCurrent()
        assertEquals(5_000, heard[0].ringMillis)
        assertTrue(heard[0].fromPush)
        assertEquals(CallPhase.IN_CALL, heard[0].endedIn)
        // With no push, declined after two seconds.
        s.provider.invite("in-2"); runCurrent()
        advanceTimeBy(2_000)
        assertNotNull(s.runtime.currentCall.value).reject(); runCurrent()
        assertEquals(2_000, heard[1].ringMillis)
        assertFalse(heard[1].fromPush)
        assertEquals(CallPhase.INCOMING, heard[1].endedIn)
    }

    @Test fun aCallThatFailsBeforeItRingsSaysWhyAndHasNoTimes() = runTest {
        val s = setup(); val heard = summaries(s)
        // The fake fails a call whose data names no peer.
        s.runtime.call(CallRequest("bad", CallingProvider.AGORA, JsonObject(emptyMap()))); runCurrent()
        val summary = heard.single()
        assertNull(summary.timeToRingMillis)
        assertNull(summary.timeToConnectMillis)
        assertNull(summary.endReason)
        assertEquals(CallingErrorCode.INVALID_CONFIGURATION, summary.error?.code)
        assertNull(summary.ringMillis)
        assertEquals(CallPhase.PREPARING, summary.endedIn)
    }

    @Test fun aCallThatEndsWhileReconnectingCountsThatTimeToo() = runTest {
        val s = setup(); val heard = summaries(s)
        s.runtime.call(request("drops")); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        advanceTimeBy(6_000); s.provider.last().peerReconnects(); runCurrent()
        advanceTimeBy(3_000)
        val lost = CallingError(CallingErrorCode.CONNECTION_LOST, "The connection didn't come back.", providerCode = "17")
        s.provider.last().failed(lost); runCurrent()
        val summary = heard.single()
        assertEquals(1, summary.reconnectCount)
        assertEquals(3_000, summary.reconnectMillis)
        assertEquals(3_000, summary.longestReconnectMillis)
        assertEquals(CallPhase.RECONNECTING, summary.endedIn)
        // The error code, with the provider's own.
        assertEquals(lost, summary.error)
        assertTrue(summary.connected)
    }

    @Test fun aSummaryNamesThisPhonesUserAsTheProviderKnowsThem() = runTest {
        val s = setup(); val heard = summaries(s)
        s.provider.userId = "1001"
        val call = s.runtime.call(request("mine")); runCurrent()
        // A logout ends the call, and the provider has no user left when the summary is made.
        s.provider.userId = null
        call.hangup(); runCurrent()
        assertEquals("1001", heard.single().userId)
        assertEquals(JsonPrimitive("1001"), Json.parseToJsonElement(heard.single().toJson()).jsonObject["user_id"])
    }

    @Test fun aCallThatBeganBeforeTheLoginTakesTheUserAtItsEnd() = runTest {
        val s = setup(); val heard = summaries(s)
        val call = s.runtime.call(request("late")); runCurrent()
        s.provider.userId = "1002"
        call.hangup(); runCurrent()
        assertEquals("1002", heard.single().userId)
    }

    @Test fun aCallThatBeganBeforeTheLoginKeepsItsUserThroughALogout() = runTest {
        val s = setup(); val heard = summaries(s)
        val call = s.runtime.call(request("early")); runCurrent()
        s.provider.userId = "1003"
        call.microphone.setMuted(true); runCurrent()
        s.provider.userId = null
        call.hangup(); runCurrent()
        assertEquals("1003", heard.single().userId)
    }

    /** A call with samples, ended, with [samples] as the backend's `call_summary_max_samples`. Returns what was heard and what was uploaded. */
    private suspend fun TestScope.sampledCall(samples: Int?): Pair<CallSummary, JsonObject> {
        val s = setup(); val heard = summaries(s)
        val settings = if (samples == null) CallingSettings() else CallingSettings(callSummaryMaxSamples = samples)
        s.runtime.connectWith(ConnectRequest(listOf(ProviderConnect(CallingProvider.AGORA, buildJsonObject { put("user_id", "1001") })), settings)); runCurrent()
        val uploaded = mutableListOf<String>()
        s.runtime.setCallSummaryUploader { uploaded += it; CallSummaryUpload.SENT }; runCurrent()
        val call = s.runtime.call(request("sampled")); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        advanceTimeBy(2_000)
        s.provider.last().liveQuality.value = CallQuality(bytesSent = 5_000, networkQuality = NetworkQuality.GOOD); runCurrent()
        call.hangup(); runCurrent()
        return heard.single() to Json.parseToJsonElement(uploaded.single()).jsonObject
    }

    @Test fun theUploadedSummaryLeavesItsSamplesOutUnlessTheBackendAsksForThem() = runTest {
        val (heard, uploaded) = sampledCall(samples = null)
        // The app's own listener gets them all.
        assertEquals(1, heard.timeline.samples.size)
        assertTrue(heard.timeline.samplesIncluded)
        val timeline = uploaded.getValue("timeline").jsonObject
        assertTrue(timeline.getValue("samples").jsonArray.isEmpty())
        assertEquals(JsonPrimitive(false), timeline["samples_included"])
        // The events stay: they are small, and hold the unusual moments.
        assertTrue(timeline.getValue("events").jsonArray.isNotEmpty())
    }

    @Test fun theUploadedSummaryHasItsSamplesWhenTheBackendAsksForThem() = runTest {
        val (heard, uploaded) = sampledCall(samples = 720)
        val timeline = uploaded.getValue("timeline").jsonObject
        assertEquals(1, timeline.getValue("samples").jsonArray.size)
        assertEquals(JsonPrimitive(true), timeline["samples_included"])
        assertEquals(heard.toJson(), uploaded.toString())
    }

    @Test fun aFinishedCallsSummaryGoesToTheAppsUploaderAsItsJson() = runTest {
        val s = setup(); val heard = summaries(s)
        val uploaded = mutableListOf<String>()
        s.runtime.setCallSummaryUploader { uploaded += it; CallSummaryUpload.SENT }; runCurrent()
        val call = s.runtime.call(request("sent")); runCurrent()
        // No upload starts while the call is in progress.
        assertTrue(uploaded.isEmpty())
        call.hangup(); runCurrent()
        // The call never connected, so it has no samples to leave out: only the flag differs.
        val sent = Json.parseToJsonElement(uploaded.single()).jsonObject
        assertEquals(heard.single().callId, sent.getValue("call_id").jsonPrimitive.content)
        assertEquals(JsonPrimitive(false), sent.getValue("timeline").jsonObject["samples_included"])
    }

    @Test fun aSummaryThatDidNotGetThroughIsSentAfterTheNextCall() = runTest {
        val s = setup()
        val uploaded = mutableListOf<String>()
        var answer = CallSummaryUpload.TRY_LATER
        s.runtime.setCallSummaryUploader { uploaded += Json.parseToJsonElement(it).jsonObject.getValue("call_id").jsonPrimitive.content; answer }; runCurrent()
        s.runtime.call(request("first")).hangup(); runCurrent()
        assertEquals(listOf("first"), uploaded)
        answer = CallSummaryUpload.SENT
        advanceTimeBy(1_000)
        s.runtime.call(request("second")).hangup(); runCurrent()
        assertEquals(listOf("first", "first", "second"), uploaded)
    }

    @Test fun disconnectingTheOnlyProviderGivesWhatWaitsALastTryAndRemovesIt() = runTest {
        val s = setup()
        s.connectAgain(); runCurrent()
        val uploaded = mutableListOf<String>()
        s.runtime.setCallSummaryUploader { uploaded += it; CallSummaryUpload.TRY_LATER }; runCurrent()
        s.runtime.call(request("left")).hangup(); runCurrent()
        assertEquals(1, uploaded.size)
        s.runtime.disconnect(CallingProvider.AGORA); runCurrent()
        assertEquals(2, uploaded.size)
        // Removed at the logout: the next call's run finds only its own summary.
        s.connectAgain(); runCurrent()
        assertEquals(2, uploaded.size)
    }

    @Test fun disconnectingTheOnlyProviderAfterItsConnectionDroppedIsStillALogout() = runTest {
        val s = setup()
        s.connectAgain(); runCurrent()
        val uploaded = mutableListOf<String>()
        s.runtime.setCallSummaryUploader { uploaded += it; CallSummaryUpload.TRY_LATER }; runCurrent()
        s.runtime.call(request("left")).hangup(); runCurrent()
        s.provider.drop(CallingError(CallingErrorCode.PROVIDER_FAILURE, "the connection dropped")); runCurrent()
        val before = uploaded.size
        s.runtime.disconnect(CallingProvider.AGORA); runCurrent()
        assertEquals(before + 1, uploaded.size)
        s.connectAgain(); runCurrent()
        assertEquals(before + 1, uploaded.size)
    }

    @Test fun disconnectingOneOfTwoProvidersLeavesTheStoredSummaries() = runTest {
        val s = setup()
        val stream = FakeCallingProvider(backgroundScope, provider = CallingProvider.STREAM)
        s.runtime.register(stream)
        s.runtime.connectWith(ConnectRequest(listOf(
            ProviderConnect(CallingProvider.AGORA, buildJsonObject { put("user_id", "1001") }),
            ProviderConnect(CallingProvider.STREAM, buildJsonObject { put("user_id", "user-1") }),
        ))); runCurrent()
        val uploaded = mutableListOf<String>()
        s.runtime.setCallSummaryUploader { uploaded += it; CallSummaryUpload.TRY_LATER }; runCurrent()
        s.runtime.call(request("kept")).hangup(); runCurrent()
        assertEquals(1, uploaded.size)
        s.runtime.disconnect(CallingProvider.STREAM); runCurrent()
        assertEquals(1, uploaded.size)
        // Still stored: the next connect starts a run that tries it again.
        s.connectAgain(); runCurrent()
        assertEquals(2, uploaded.size)
    }

    @Test fun aSummaryAsJsonHasEveryFieldAndNullForWhatWasNotMeasured() = runTest {
        val s = setup(); val heard = summaries(s)
        val call = s.runtime.call(request("json")); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        s.provider.last().quality = CallQuality(
            localTalkMillis = 4_000, uplinkLossPercent = CallMeasure(1.5, 3.0, 2.0), sendKbps = Double.NaN,
            worstNetworkQuality = NetworkQuality.POOR, notes = setOf(CallQualityNote.SPEECH_BY_SERVER, CallQualityNote.REMOTE_TALK_BY_VOLUME),
        )
        s.provider.last().providerStats = buildJsonObject { put("sfu", "sfu-1") }
        s.provider.last().lasted(7)
        call.hangup(); runCurrent()
        val json = Json.parseToJsonElement(heard.single().toJson()).jsonObject
        assertEquals(setOf(
            "schema_version", "sdk_version", "platform", "call_id", "provider", "user_id", "direction", "connected", "duration_seconds", "time_to_ring_millis", "time_to_connect_millis",
            "ring_millis", "end_reason", "ended_in", "error", "reconnect_count", "reconnect_millis", "longest_reconnect_millis",
            "mute_count", "muted_millis", "hold_count", "held_millis", "audio_route", "audio_route_changes", "from_push",
            "started_at_epoch_millis", "ended_at_epoch_millis", "quality", "provider_stats", "timeline",
        ), json.keys)
        assertEquals(JsonPrimitive("json"), json["call_id"])
        assertEquals(JsonPrimitive("agora"), json["provider"])
        assertEquals(JsonNull, json["user_id"])
        assertEquals(JsonPrimitive("OUTGOING"), json["direction"])
        assertEquals(JsonPrimitive(7), json["duration_seconds"])
        assertEquals(JsonPrimitive("LOCAL_HANGUP"), json["end_reason"])
        assertEquals(JsonNull, json["error"])
        assertEquals(buildJsonObject { put("sfu", "sfu-1") }, json["provider_stats"])
        val quality = json.getValue("quality").jsonObject
        assertEquals(setOf(
            "local_talk_millis", "remote_talk_millis", "remote_audio_received", "uplink_loss_percent", "downlink_loss_percent",
            "round_trip_millis", "send_kbps", "receive_kbps", "bytes_sent", "bytes_received", "worst_network_quality",
            "network_quality", "notes",
        ), quality.keys)
        // Who is speaking now is only in the live quality's JSON.
        assertTrue(Json.parseToJsonElement(CallQuality().toJson()).jsonObject.keys.containsAll(setOf("local_speaking", "remote_speaking")))
        assertEquals(buildJsonObject { put("average", 1.5); put("worst", 3.0); put("latest", 2.0) }, quality["uplink_loss_percent"])
        assertEquals(JsonNull, quality["downlink_loss_percent"])
        // JSON has no "not a number".
        assertEquals(JsonNull, quality["send_kbps"])
        assertEquals("[\"REMOTE_TALK_BY_VOLUME\",\"SPEECH_BY_SERVER\"]", quality.getValue("notes").toString())
        val timeline = json.getValue("timeline").jsonObject
        assertEquals(setOf("events", "samples", "sample_interval_millis", "samples_included"), timeline.keys)
        assertEquals(JsonPrimitive(true), timeline["samples_included"])
        assertEquals(listOf("RINGING", "CONNECTED"), timeline.getValue("events").jsonArray.map { it.jsonObject.getValue("type").jsonPrimitive.content })
        // A quality's own JSON is the same, with who is speaking now added.
        val own = Json.parseToJsonElement(assertNotNull(heard.single().quality).toJson()).jsonObject
        assertEquals(quality, JsonObject(own - setOf("local_speaking", "remote_speaking")))
    }

    @Test fun theSummaryComesOnceAfterTheCallsLastEvent() = runTest {
        val s = setup()
        val order = mutableListOf<String>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { s.runtime.events.collect { order += it::class.simpleName.orEmpty() } }
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { s.runtime.callSummaries.collect { order += "summary ${it.callId}" } }
        val call = s.runtime.call(request("once")); runCurrent()
        call.hangup(); runCurrent()
        // A second hang-up changes nothing.
        call.hangup(); runCurrent()
        assertEquals(listOf("OutgoingCall", "CallEnded", "summary once"), order)
    }

    @Test fun theSummaryNamesTheProviderThatCarriedTheCall() = runTest {
        val s = setup(); val heard = summaries(s)
        val stream = FakeCallingProvider(backgroundScope, CallingProvider.STREAM).also { s.runtime.register(it) }
        s.runtime.call(CallRequest("on-stream", CallingProvider.STREAM, payload)); runCurrent()
        stream.last().failed(CallingError(CallingErrorCode.PROVIDER_FAILURE, "Stream is down.")); runCurrent()
        s.runtime.call(request("on-agora")).also { runCurrent() }.hangup(); runCurrent()
        assertEquals(listOf(CallingProvider.STREAM to "on-stream", CallingProvider.AGORA to "on-agora"), heard.map { it.provider to it.callId })
    }

    @Test fun theSummaryCarriesWhatTheProviderMeasured() = runTest {
        val s = setup(); val heard = summaries(s)
        val call = s.runtime.call(request("out")); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        val quality = CallQuality(localTalkMillis = 4_000, remoteAudioReceived = true, uplinkLossPercent = CallMeasure(1.5, 7.0), worstNetworkQuality = NetworkQuality.GOOD)
        val own = buildJsonObject { put("score", 4.2) }
        s.provider.last().quality = quality; s.provider.last().providerStats = own
        call.hangup(); runCurrent()
        val summary = heard.single()
        assertEquals(quality, summary.quality)
        assertEquals(own, summary.providerStats)
    }

    @Test fun theCallInProgressShowsItsNumbersSoFar() = runTest {
        val s = setup()
        assertNull(s.runtime.liveCallQuality.value)
        val call = s.runtime.call(request("out")); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        assertNull(s.runtime.liveCallQuality.value)
        val first = CallQuality(localTalkMillis = 1_000, worstNetworkQuality = NetworkQuality.GOOD)
        s.provider.last().liveQuality.value = first; runCurrent()
        assertEquals(first, s.runtime.liveCallQuality.value)
        val later = first.copy(localTalkMillis = 3_000)
        s.provider.last().liveQuality.value = later; runCurrent()
        assertEquals(later, s.runtime.liveCallQuality.value)
        // Gone with the call, and a late value from the provider changes nothing.
        val ended = s.provider.last()
        call.hangup(); runCurrent()
        assertNull(s.runtime.liveCallQuality.value)
        ended.liveQuality.value = later; runCurrent()
        assertNull(s.runtime.liveCallQuality.value)
        // The next call starts empty.
        s.runtime.call(request("next")); runCurrent()
        assertNull(s.runtime.liveCallQuality.value)
    }

    @Test fun theCallInProgressShowsItsProvidersOwnNumbersSoFar() = runTest {
        val s = setup()
        assertNull(s.runtime.liveProviderStats.value)
        val call = s.runtime.call(request("out")); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        assertNull(s.runtime.liveProviderStats.value)
        // A list is among the values: Swift can't read one from the object, so it reads the text.
        val own = buildJsonObject { put("jitter_millis", 7); put("codecs", JsonArray(listOf(JsonPrimitive("opus")))) }
        s.provider.last().liveProviderStats.value = own; runCurrent()
        assertEquals(own, s.runtime.liveProviderStats.value)
        assertEquals("""{"jitter_millis":7,"codecs":["opus"]}""", s.runtime.liveProviderStatsJson.value)
        // Gone with the call, and a late value from the provider changes nothing.
        val ended = s.provider.last()
        call.hangup(); runCurrent()
        assertNull(s.runtime.liveProviderStats.value)
        assertNull(s.runtime.liveProviderStatsJson.value)
        ended.liveProviderStats.value = own; runCurrent()
        assertNull(s.runtime.liveProviderStats.value)
        assertNull(s.runtime.liveProviderStatsJson.value)
    }

    @Test fun theTimelineSaysWhatHappenedAndWhen() = runTest {
        val s = setup(); val heard = summaries(s)
        val call = s.runtime.call(request("out")); runCurrent()
        advanceTimeBy(2_000); s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        advanceTimeBy(1_000); call.microphone.setMuted(true); runCurrent()
        advanceTimeBy(3_000); call.microphone.setMuted(false); runCurrent()
        s.provider.last().setOnHold(true); runCurrent()
        advanceTimeBy(2_000); s.provider.last().setOnHold(false); runCurrent()
        call.audio.select(AudioRoute.SPEAKER); runCurrent()
        s.provider.last().peerReconnects(); runCurrent()
        advanceTimeBy(4_000); s.provider.last().peerReconnects(back = true); runCurrent()
        call.hangup(); runCurrent()
        val events = heard.single().timeline.events
        assertEquals(
            listOf(
                CallTimelineEventType.RINGING to 0L, CallTimelineEventType.CONNECTED to 2_000L,
                CallTimelineEventType.MUTED to 3_000L, CallTimelineEventType.UNMUTED to 6_000L,
                CallTimelineEventType.HELD to 6_000L, CallTimelineEventType.RESUMED to 8_000L,
                CallTimelineEventType.AUDIO_ROUTE_CHANGED to 8_000L,
                CallTimelineEventType.RECONNECTING to 8_000L, CallTimelineEventType.RECONNECTED to 12_000L,
            ),
            events.map { it.type to it.atMillis },
        )
        assertEquals(AudioRoute.SPEAKER, events.single { it.type == CallTimelineEventType.AUDIO_ROUTE_CHANGED }.audioRoute)
    }

    /** A report of the numbers at this moment, as a provider gives it. */
    private fun report(loss: Double? = null, delay: Double? = null, grade: NetworkQuality? = null, received: Long? = null) = CallQuality(
        downlinkLossPercent = loss?.let { CallMeasure(it, it, it) }, roundTripMillis = delay?.let { CallMeasure(it, it, it) },
        networkQuality = grade, bytesReceived = received,
    )

    @Test fun theTimelineMarksWhereTheNumbersTurnUnusualAndWhereTheyAreNormalAgain() = runTest {
        val s = setup(); val heard = summaries(s)
        val call = s.runtime.call(request("out")); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        val live = s.provider.last().liveQuality
        live.value = report(loss = 2.0, delay = 80.0, grade = NetworkQuality.GOOD); runCurrent()
        advanceTimeBy(2_000); live.value = report(loss = 12.0, delay = 450.0, grade = NetworkQuality.POOR); runCurrent()
        // Worse still, and then between the two levels: the stretch goes on, with no new mark.
        advanceTimeBy(2_000); live.value = report(loss = 30.0, delay = 350.0, grade = NetworkQuality.POOR); runCurrent()
        advanceTimeBy(2_000); live.value = report(loss = 7.0, delay = 320.0, grade = NetworkQuality.POOR); runCurrent()
        advanceTimeBy(2_000); live.value = report(loss = 1.0, delay = 90.0, grade = NetworkQuality.EXCELLENT); runCurrent()
        call.hangup(); runCurrent()
        val unusual = heard.single().timeline.events.filter { it.type !in setOf(CallTimelineEventType.RINGING, CallTimelineEventType.CONNECTED) }
        assertEquals(
            listOf(
                Triple(CallTimelineEventType.HIGH_LOSS, 2_000L, 12.0), Triple(CallTimelineEventType.HIGH_DELAY, 2_000L, 450.0),
                Triple(CallTimelineEventType.POOR_NETWORK, 2_000L, null),
                // Each end says the worst of its stretch.
                Triple(CallTimelineEventType.LOSS_NORMAL, 8_000L, 30.0), Triple(CallTimelineEventType.DELAY_NORMAL, 8_000L, 450.0),
                Triple(CallTimelineEventType.NETWORK_RECOVERED, 8_000L, null),
            ),
            unusual.map { Triple(it.type, it.atMillis, it.value) },
        )
        // The loss was in what this phone received. Only the two loss marks say a direction.
        assertEquals(listOf(CallLossDirection.DOWNLINK, null, null, CallLossDirection.DOWNLINK, null, null), unusual.map { it.direction })
        val events = Json.parseToJsonElement(heard.single().toJson()).jsonObject.getValue("timeline").jsonObject.getValue("events").jsonArray
        // In the JSON an event's own values are in its data, under keys that name their unit. A mark with none has no data.
        assertEquals(
            listOf(
                """{"at_millis":2000,"type":"HIGH_LOSS","data":{"percent":12.0,"direction":"DOWNLINK"}}""",
                """{"at_millis":2000,"type":"HIGH_DELAY","data":{"millis":450.0}}""",
                """{"at_millis":2000,"type":"POOR_NETWORK"}""",
                """{"at_millis":8000,"type":"LOSS_NORMAL","data":{"worst_percent":30.0,"direction":"DOWNLINK"}}""",
                """{"at_millis":8000,"type":"DELAY_NORMAL","data":{"worst_millis":450.0}}""",
                """{"at_millis":8000,"type":"NETWORK_RECOVERED"}""",
            ),
            events.map { it.toString() }.filter { "RINGING" !in it && "CONNECTED" !in it },
        )
    }

    @Test fun aLossMarkSaysWhichWayTheWorstLossWas() {
        val recorder = TimelineRecorder(startedAt = 0)
        fun report(up: Double, down: Double) = CallQuality(uplinkLossPercent = CallMeasure(up, up, up), downlinkLossPercent = CallMeasure(down, down, down))
        recorder.sample(report(up = 12.0, down = 3.0), now = 2_000)
        // The other way turns worse within the same stretch: its end names that way.
        recorder.sample(report(up = 8.0, down = 40.0), now = 4_000)
        recorder.sample(report(up = 0.0, down = 0.0), now = 6_000)
        assertEquals(
            listOf(Triple(CallTimelineEventType.HIGH_LOSS, 12.0, CallLossDirection.UPLINK), Triple(CallTimelineEventType.LOSS_NORMAL, 40.0, CallLossDirection.DOWNLINK)),
            recorder.timeline().events.map { Triple(it.type, it.value, it.direction) },
        )
    }

    @Test fun theTimelineMarksWhenNothingArrivesFromTheOtherPersonButNotOnHold() = runTest {
        val s = setup(); val heard = summaries(s)
        val call = s.runtime.call(request("out")); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        val live = s.provider.last().liveQuality
        live.value = report(received = 1_000); runCurrent()
        advanceTimeBy(2_000); live.value = report(received = 5_000); runCurrent()
        // The count stands still for well over the provider's pace.
        advanceTimeBy(2_000); live.value = report(received = 5_000, delay = 50.0); runCurrent()
        advanceTimeBy(4_000); live.value = report(received = 5_000, delay = 51.0); runCurrent()
        advanceTimeBy(2_000); live.value = report(received = 9_000); runCurrent()
        // On hold nothing is played here, so nothing arriving is no fault.
        s.provider.last().setOnHold(true); runCurrent()
        advanceTimeBy(2_000); live.value = report(received = 9_000, delay = 52.0); runCurrent()
        advanceTimeBy(6_000); live.value = report(received = 9_000, delay = 53.0); runCurrent()
        call.hangup(); runCurrent()
        val types = heard.single().timeline.events.map { it.type to it.atMillis }
        assertEquals(
            listOf(CallTimelineEventType.NO_AUDIO_ARRIVING to 8_000L, CallTimelineEventType.AUDIO_ARRIVING to 10_000L),
            types.filter { it.first == CallTimelineEventType.NO_AUDIO_ARRIVING || it.first == CallTimelineEventType.AUDIO_ARRIVING },
        )
    }

    @Test fun theOtherPhonesHoldIsMarkedAndIsNoSilence() = runTest {
        val s = setup(); val heard = summaries(s)
        val call = s.runtime.call(request("out")); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        val live = s.provider.last().liveQuality
        live.value = report(received = 1_000); runCurrent()
        advanceTimeBy(2_000); live.value = report(received = 5_000); runCurrent()
        s.provider.last().peerHolds(); runCurrent()
        // Nothing arrives for well over the provider's pace, as the other phone said it would.
        advanceTimeBy(2_000); live.value = report(received = 5_000, delay = 50.0); runCurrent()
        advanceTimeBy(8_000); live.value = report(received = 5_000, delay = 51.0); runCurrent()
        s.provider.last().peerHolds(held = false); runCurrent()
        // The first report after the hold has the same count.
        advanceTimeBy(1_000); live.value = report(received = 5_000, delay = 52.0); runCurrent()
        advanceTimeBy(2_000); live.value = report(received = 8_000); runCurrent()
        call.hangup(); runCurrent()
        assertEquals(
            listOf(CallTimelineEventType.CONNECTED to 0L, CallTimelineEventType.PEER_HELD to 2_000L, CallTimelineEventType.PEER_RESUMED to 12_000L),
            heard.single().timeline.events.map { it.type to it.atMillis }.filter { it.first != CallTimelineEventType.RINGING },
        )
        // The hold is the other phone's: this phone's own count stays at none.
        assertEquals(0, heard.single().holdCount)
    }

    @Test fun silenceAfterTheOtherPhoneResumesIsStillMarked() = runTest {
        val s = setup(); val heard = summaries(s)
        val call = s.runtime.call(request("out")); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        val live = s.provider.last().liveQuality
        live.value = report(received = 1_000); runCurrent()
        s.provider.last().peerHolds(); runCurrent()
        advanceTimeBy(6_000); s.provider.last().peerHolds(held = false); runCurrent()
        live.value = report(received = 1_000, delay = 50.0); runCurrent()
        advanceTimeBy(2_000); live.value = report(received = 5_000); runCurrent()
        // The count stands still for well over the provider's pace, with no hold to explain it.
        advanceTimeBy(2_000); live.value = report(received = 5_000, delay = 51.0); runCurrent()
        advanceTimeBy(4_000); live.value = report(received = 5_000, delay = 52.0); runCurrent()
        call.hangup(); runCurrent()
        assertEquals(1, heard.single().timeline.events.count { it.type == CallTimelineEventType.NO_AUDIO_ARRIVING })
    }

    @Test fun theOtherPhonesHoldStandsWhileThatPhoneReconnects() = runTest {
        val s = setup(); val heard = summaries(s)
        val call = s.runtime.call(request("out")); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        s.provider.last().peerHolds(); runCurrent()
        // Its status now says only that it reconnects. It is still on hold when it is back.
        advanceTimeBy(2_000); s.provider.last().peerReconnects(); runCurrent()
        advanceTimeBy(3_000); s.provider.last().peerHolds(); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        advanceTimeBy(1_000); s.provider.last().peerHolds(held = false); runCurrent()
        call.hangup(); runCurrent()
        val peer = heard.single().timeline.events.filter { it.type == CallTimelineEventType.PEER_HELD || it.type == CallTimelineEventType.PEER_RESUMED }
        assertEquals(listOf(CallTimelineEventType.PEER_HELD to 0L, CallTimelineEventType.PEER_RESUMED to 6_000L), peer.map { it.type to it.atMillis })
    }

    @Test fun aHoldTheOtherPhoneReportsBeforeTheCallConnectsIsNotMarked() = runTest {
        val s = setup(); val heard = summaries(s)
        val call = s.runtime.call(request("out")); runCurrent()
        s.provider.last().peerHolds(); runCurrent()
        s.provider.last().peerHolds(held = false); runCurrent()
        call.hangup(); runCurrent()
        assertTrue(heard.single().timeline.events.none { it.type == CallTimelineEventType.PEER_HELD || it.type == CallTimelineEventType.PEER_RESUMED })
    }

    @Test fun theFirstReportAfterAHoldIsNotTakenForSilence() = runTest {
        val s = setup(); val heard = summaries(s)
        val call = s.runtime.call(request("out")); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        val live = s.provider.last().liveQuality
        live.value = report(received = 1_000); runCurrent()
        advanceTimeBy(2_000); live.value = report(received = 5_000); runCurrent()
        // On hold the count stands still for long, which is no fault there.
        s.provider.last().setOnHold(true); runCurrent()
        advanceTimeBy(2_000); live.value = report(received = 5_000, delay = 50.0); runCurrent()
        advanceTimeBy(8_000); live.value = report(received = 5_000, delay = 51.0); runCurrent()
        // The first report after the hold has the same count.
        s.provider.last().setOnHold(false); runCurrent()
        advanceTimeBy(1_000); live.value = report(received = 5_000, delay = 52.0); runCurrent()
        advanceTimeBy(2_000); live.value = report(received = 8_000); runCurrent()
        call.hangup(); runCurrent()
        assertTrue(heard.single().timeline.events.none { it.type == CallTimelineEventType.NO_AUDIO_ARRIVING })
    }

    @Test fun theSendRateAfterAHoldOrAReconnectLeavesTheGapOut() {
        val recorder = TimelineRecorder(startedAt = 0)
        recorder.sample(CallQuality(bytesSent = 1_000), now = 0)
        recorder.event(CallTimelineEventType.HELD, 3_000); recorder.event(CallTimelineEventType.RESUMED, 13_000)
        // The first count after the hold is only what to compare with: a rate from it would spread over the hold.
        recorder.sample(CallQuality(bytesSent = 9_000), now = 14_000)
        recorder.sample(CallQuality(bytesSent = 11_000), now = 19_000)
        recorder.event(CallTimelineEventType.RECONNECTING, 20_000); recorder.event(CallTimelineEventType.RECONNECTED, 30_000)
        recorder.sample(CallQuality(bytesSent = 12_000), now = 31_000)
        assertEquals(listOf(null, null, 3.2, null), recorder.timeline().samples.map { it.sendKbps })
    }

    @Test fun aRateAfterAHoldCountsOnlyWhatCameAfterIt() {
        val rate = ByteRate()
        rate.at(1_000, 0); assertEquals(16.0, rate.at(5_000, 2_000))
        // Held from 3 s to 13 s. The first count after it is only what to compare with.
        rate.restart()
        assertNull(rate.at(9_000, 14_000))
        assertEquals(8.0, rate.at(11_000, 16_000))
        // A rate of zero from the hold doesn't outlast it either.
        assertEquals(0.0, rate.at(11_000, 30_000))
        rate.restart()
        assertNull(rate.at(11_000, 31_000))
    }

    @Test fun theFirstReportAfterAReconnectIsNotTakenForSilence() = runTest {
        val s = setup(); val heard = summaries(s)
        val call = s.runtime.call(request("out")); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        val live = s.provider.last().liveQuality
        live.value = report(received = 1_000); runCurrent()
        advanceTimeBy(2_000); live.value = report(received = 5_000); runCurrent()
        s.provider.last().peerReconnects(); runCurrent()
        // Nothing arrives for twenty seconds, and the first report after it has the same count.
        advanceTimeBy(20_000); s.provider.last().peerReconnects(back = true); runCurrent()
        live.value = report(received = 5_000, delay = 50.0); runCurrent()
        advanceTimeBy(2_000); live.value = report(received = 8_000); runCurrent()
        call.hangup(); runCurrent()
        assertTrue(heard.single().timeline.events.none { it.type == CallTimelineEventType.NO_AUDIO_ARRIVING })
    }

    @Test fun aCallThatConnectsLongAfterItsAnswerIsMarkedSlow() = runTest {
        val s = setup(); val heard = summaries(s)
        val ring = assertNotNull(s.provider.invite("in")); runCurrent()
        ring.acceptsTo = CallPhase.CONNECTING
        val call = assertNotNull(s.runtime.currentCall.value)
        advanceTimeBy(20_000); call.accept(); runCurrent()
        advanceTimeBy(6_000); ring.move(CallPhase.IN_CALL); runCurrent()
        call.hangup(); runCurrent()
        val slow = heard.single().timeline.events.single { it.type == CallTimelineEventType.SLOW_CONNECT }
        assertEquals(26_000L, slow.atMillis); assertEquals(6_000.0, slow.value)
    }

    @Test fun aLongRingBeforeAQuickConnectIsNotSlow() = runTest {
        val s = setup(); val heard = summaries(s)
        val call = s.runtime.call(request("out")); runCurrent()
        // The other person takes their time to answer, then the call connects at once.
        advanceTimeBy(25_000); s.provider.last().move(CallPhase.CONNECTING); runCurrent()
        advanceTimeBy(1_000); s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        call.hangup(); runCurrent()
        assertTrue(heard.single().timeline.events.none { it.type == CallTimelineEventType.SLOW_CONNECT })
    }

    @Test fun anIncomingCallsTimelineStartsWithItsRingAndAnswer() = runTest {
        val s = setup(); val heard = summaries(s)
        val ring = assertNotNull(s.provider.invite("in")); runCurrent()
        ring.acceptsTo = CallPhase.CONNECTING
        val call = assertNotNull(s.runtime.currentCall.value)
        advanceTimeBy(1_500); call.accept(); runCurrent()
        advanceTimeBy(500); ring.move(CallPhase.IN_CALL); runCurrent()
        call.hangup(); runCurrent()
        assertEquals(
            listOf(CallTimelineEventType.RINGING to 0L, CallTimelineEventType.ANSWERED to 1_500L, CallTimelineEventType.CONNECTED to 2_000L),
            heard.single().timeline.events.map { it.type to it.atMillis },
        )
    }

    @Test fun theTimelineSamplesTheCallEveryFiveSecondsAtMost() = runTest {
        val s = setup(); val heard = summaries(s)
        val call = s.runtime.call(request("out")); runCurrent()
        // Before the two phones are in the call nothing is sampled.
        s.provider.last().liveQuality.value = CallQuality(bytesSent = 0); runCurrent()
        advanceTimeBy(1_000); s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        // A report every two seconds, as Agora gives: 5,000 bytes sent in each, which is 20 kbps.
        for (report in 1..8) {
            advanceTimeBy(2_000)
            s.provider.last().liveQuality.value = CallQuality(
                bytesSent = report * 5_000L, roundTripMillis = CallMeasure(40.0, 90.0, report.toDouble()),
                networkQuality = NetworkQuality.GOOD, localSpeaking = report == 1,
            )
            runCurrent()
        }
        call.hangup(); runCurrent()
        val timeline = heard.single().timeline
        assertEquals(5_000, timeline.sampleIntervalMillis)
        // The reports at 3, 9 and 15 s: the first, then each first one five seconds or more after the last taken.
        assertEquals(listOf(3_000L, 9_000L, 15_000L), timeline.samples.map { it.atMillis })
        // Each holds the value at its moment, not the average.
        assertEquals(listOf(1.0, 4.0, 7.0), timeline.samples.map { it.roundTripMillis })
        assertEquals(listOf(true, false, false), timeline.samples.map { it.localSpeaking })
        assertEquals(NetworkQuality.GOOD, timeline.samples.first().networkQuality)
        assertEquals(20.0, timeline.samples.last().sendKbps)
        assertNull(timeline.samples.last().receiveKbps)
    }

    @Test fun aSampleWaitsForTheProvidersNextReportSoItHoldsNumbersOfItsOwnTime() {
        val recorder = TimelineRecorder(startedAt = 0)
        fun report(bytes: Long, loss: Double, speaking: Boolean = false) =
            CallQuality(bytesReceived = bytes, downlinkLossPercent = CallMeasure(loss, loss, loss), remoteSpeaking = speaking)
        // A provider that reports every ten seconds, and says who speaks in between.
        recorder.sample(report(1_000, 0.0), now = 1_000)
        recorder.sample(report(1_000, 0.0, speaking = true), now = 9_000)
        recorder.sample(report(2_000, 20.0), now = 11_000)
        recorder.sample(report(2_000, 20.0, speaking = true), now = 13_000)
        recorder.sample(report(2_000, 20.0), now = 18_000)
        recorder.sample(report(3_000, 1.0), now = 21_000)
        // The old loss isn't written again at 9 s or 18 s: each report is one sample, at its own time.
        assertEquals(listOf(1_000L to 0.0, 11_000L to 20.0, 21_000L to 1.0), recorder.timeline().samples.map { it.atMillis to it.downlinkLossPercent })
    }

    @Test fun aReportThatCameTooSoonAfterASampleIsTakenWithTheNextOne() {
        val recorder = TimelineRecorder(startedAt = 0)
        recorder.sample(CallQuality(bytesSent = 1), now = 0)
        recorder.sample(CallQuality(bytesSent = 2), now = 2_000)
        // The same numbers again, once a sample is due: the report at 2 s is still unsampled.
        recorder.sample(CallQuality(bytesSent = 2, localSpeaking = true), now = 6_000)
        assertEquals(listOf(0L, 6_000L), recorder.timeline().samples.map { it.atMillis })
    }

    @Test fun aChangeOfNetworkGradeAloneIsANewReport() {
        val recorder = TimelineRecorder(startedAt = 0)
        recorder.sample(CallQuality(networkQuality = NetworkQuality.GOOD), now = 0)
        recorder.sample(CallQuality(networkQuality = NetworkQuality.POOR), now = 5_000)
        recorder.sample(CallQuality(networkQuality = NetworkQuality.GOOD), now = 10_000)
        assertEquals(listOf(NetworkQuality.GOOD, NetworkQuality.POOR, NetworkQuality.GOOD), recorder.timeline().samples.map { it.networkQuality })
    }

    @Test fun aProviderThatStopsReportingStillGetsASampleNowAndThen() {
        val recorder = TimelineRecorder(startedAt = 0)
        for (second in 0..40) recorder.sample(CallQuality(localSpeaking = second % 2 == 0), now = second * 1_000L)
        assertEquals(listOf(0L, 15_000L, 30_000L), recorder.timeline().samples.map { it.atMillis })
    }

    @Test fun aLongCallsSamplesAreThinnedNotCutOff() {
        val recorder = TimelineRecorder(startedAt = 0)
        // Nearly two hours, a report every five seconds.
        for (report in 0 until 1_400) recorder.sample(CallQuality(bytesSent = report * 1_000L), now = report * 5_000L)
        val timeline = recorder.timeline()
        assertEquals(10_000, timeline.sampleIntervalMillis)
        assertTrue(timeline.samples.size in 360..720)
        assertEquals(0, timeline.samples.first().atMillis)
        assertTrue(timeline.samples.last().atMillis > 6_900_000)
        // A slow provider's counts stand between its reports; a count that stops for long is silence.
        val rate = ByteRate()
        rate.at(0, 0); assertEquals(16.0, rate.at(20_000, 10_000))
        assertEquals(16.0, rate.at(20_000, 14_000)); assertEquals(0.0, rate.at(20_000, 26_000))
    }

    @Test fun aProviderThatMeasuresNothingLeavesTheQualityEmpty() = runTest {
        val s = setup(); val heard = summaries(s)
        val call = s.runtime.call(request("out")); runCurrent()
        call.hangup(); runCurrent()
        assertNull(heard.single().quality)
        assertNull(heard.single().providerStats)
    }
}
