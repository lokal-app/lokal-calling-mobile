package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.agora.*
import com.lokalapps.sdk.calling.agora.common.*
import com.lokalapps.sdk.calling.agora.signaling.*
import com.lokalapps.sdk.calling.agora.media.AudioStats

import com.lokalapps.sdk.calling.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.coroutines.flow.collect
import kotlinx.serialization.json.*
import com.lokalapps.sdk.core.testkit.runSdkTest
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class AgoraSdkTest {
    @Test fun aShutdownDuringACallKeepsTheCallsNumbers() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        assertIs<CommandResult.Accepted>(handler.connect(connectData(), noCredentials)); runCurrent()
        val call = handler.startCall("out", payload(), null); runCurrent()
        bridge.events.onAudioStats("out", AudioStats.Speaking(local = false, millis = 200)); runCurrent()
        handler.dispose(); runCurrent()
        assertEquals(CallEndReason.DISPOSED, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        assertEquals(200, assertNotNull(call.quality).remoteTalkMillis)
    }

    @Test fun aHangUpGivesTheCallItsNumbers() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        assertIs<CommandResult.Accepted>(handler.connect(connectData(), noCredentials)); runCurrent()
        val call = handler.startCall("out", payload(), null); runCurrent()
        assertNull(call.quality)
        bridge.events.onAudioStats("out", AudioStats.AgoraCallId("agora-1")); runCurrent()
        // The numbers so far come with each channel report.
        assertNull(call.liveQuality.value)
        bridge.events.onAudioStats("out", AudioStats.Channel(0, 0, 20, 30, 28, 5_000, 4_000)); runCurrent()
        assertEquals(5_000, assertNotNull(call.liveQuality.value).bytesSent)
        // Agora's own numbers so far come with it.
        assertEquals("agora-1", assertNotNull(call.liveProviderStats.value)["agora_call_id"]?.jsonPrimitive?.content)
        assertIs<CommandResult.Accepted>(call.hangup()); runCurrent()
        assertNull(call.liveQuality.value)
        assertNull(call.liveProviderStats.value)
        assertNotNull(call.quality)
        assertEquals("agora-1", call.providerStats?.get("agora_call_id")?.jsonPrimitive?.content)
        handler.dispose(); runCurrent()
    }

    private val config = AgoraConnectionConfig(1001u, AgoraCredentials("a".repeat(32), "rtm", "rtc"))
    private fun connectData(rtmToken: String = "rtm", userId: JsonPrimitive = JsonPrimitive(1001)) = buildJsonObject {
        put("app_id", "a".repeat(32)); put("user_id", userId); put("rtm_token", rtmToken)
    }
    /** What the backend sends for a connect: the providers to be on, here Agora with [data]. */
    private fun backendConnect(data: JsonObject) = buildJsonObject {
        putJsonArray("providers") { addJsonObject { put("provider", "agora"); put("provider_data", data) } }
    }
    /** What the backend sends for a call. */
    private fun backendCall(callId: String, data: JsonObject) = buildJsonObject {
        put("call_id", callId); put("provider", "agora"); put("provider_data", data)
    }
    private fun payload(rtcToken: String? = "rtc") = buildJsonObject {
        put("peer_id", 1002); put("channel_name", "room"); rtcToken?.let { put("rtc_token", it) }
    }
    private val noCredentials = CredentialSource { null }

    @Test fun callsNeedAConnectionAndThenUseTheConnectedSession() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        assertEquals(AgoraCallingHandler.NOT_CONNECTED, assertIs<ProviderReadiness.NotReady>(handler.readiness()).reasonCode)
        val offline = assertIs<CommandResult.Rejected>(handler.call("early", payload()))
        assertEquals(CallingErrorCode.PROVIDER_UNAVAILABLE, offline.error.code)
        assertEquals(0, bridge.connections)
        assertIs<CommandResult.Accepted>(handler.connect(connectData(), noCredentials)); runCurrent()
        assertEquals(ProviderReadiness.Ready, handler.readiness())
        assertEquals(ProviderConnection(ConnectionState.CONNECTED), handler.connection.value)
        assertIs<CommandResult.Accepted>(handler.call("backend", payload())); runCurrent()
        assertEquals(1, bridge.connections)
        val signal = Json.decodeFromString<Signal>(assertNotNull(bridge.sent))
        assertEquals("backend", signal.callId); assertEquals("room", signal.channel)
        assertEquals("backend", (handler.state.value as? SessionCallState.Ongoing)?.context?.callId)
        handler.dispose(); runCurrent()
    }

    @Test fun connectingAgainWhileAgoraReconnectsWaitsForItInsteadOfLoggingInAgain() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        assertIs<CommandResult.Accepted>(handler.connect(connectData(), noCredentials)); runCurrent()
        bridge.events.onSignalingReconnecting(); runCurrent()
        // The app connects again, for example when the user comes back to it.
        val again = async { handler.connect(connectData(), noCredentials) }; runCurrent()
        assertFalse(again.isCompleted)
        bridge.events.onReady(); runCurrent()
        assertIs<CommandResult.Accepted>(again.await())
        assertEquals(1, bridge.connections)

        // Still reconnecting when the wait ends: the app hears so, and Agora keeps trying.
        bridge.events.onSignalingReconnecting(); runCurrent()
        val slow = async { handler.connect(connectData(), noCredentials) }
        advanceTimeBy(15_001); runCurrent()
        assertEquals(CallingErrorCode.TIMEOUT, assertIs<CommandResult.Rejected>(slow.await()).error.code)
        assertEquals(ConnectionState.RECONNECTING, handler.connection.value.state)
        assertEquals(1, bridge.connections)
        handler.dispose(); runCurrent()
    }

    @Test fun connectingWithANewTokenForTheSameUserRenewsItInPlace() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        assertIs<CommandResult.Accepted>(handler.connect(connectData(), noCredentials)); runCurrent()
        assertIs<CommandResult.Accepted>(handler.call("backend", payload())); runCurrent()

        // Even during a call, a new token alone neither signs out nor touches the call.
        assertIs<CommandResult.Accepted>(handler.connect(connectData(rtmToken = "rtm-2"), noCredentials)); runCurrent()
        assertEquals(listOf("rtm-2"), bridge.renewedTokens)
        assertEquals(1, bridge.connections); assertEquals(0, bridge.disconnections)
        assertEquals("backend", (handler.state.value as? SessionCallState.Ongoing)?.context?.callId)
        // The renewed token is now the current one: the same data again changes nothing.
        assertIs<CommandResult.Accepted>(handler.connect(connectData(rtmToken = "rtm-2"), noCredentials)); runCurrent()
        assertEquals(listOf("rtm-2"), bridge.renewedTokens)

        // Agora refuses a token: the app hears why, the old token stays in use, and the same data tries again.
        bridge.refuseRenewal = CallingError(CallingErrorCode.CREDENTIAL_FAILURE, "Token refused.")
        assertEquals(CallingErrorCode.CREDENTIAL_FAILURE, assertIs<CommandResult.Rejected>(handler.connect(connectData(rtmToken = "bad"), noCredentials)).error.code)
        bridge.refuseRenewal = null
        assertIs<CommandResult.Accepted>(handler.connect(connectData(rtmToken = "bad"), noCredentials)); runCurrent()
        assertEquals(listOf("rtm-2", "bad", "bad"), bridge.renewedTokens)
        assertEquals(1, bridge.connections)
        handler.dispose(); runCurrent()
    }

    @Test fun connectingAsAnotherUserSignsInAgain() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        assertIs<CommandResult.Accepted>(handler.connect(connectData(), noCredentials)); runCurrent()
        assertIs<CommandResult.Accepted>(handler.connect(connectData(rtmToken = "rtm-2", userId = JsonPrimitive(1003)), noCredentials)); runCurrent()
        assertTrue(bridge.renewedTokens.isEmpty())
        assertEquals(2, bridge.connections)
        assertEquals("1003", bridge.connected?.userId)
        handler.dispose(); runCurrent()
    }

    @Test fun theBackendsRingTimeApplies() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        handler.connect(connectData(), noCredentials, CallingSettings(incomingCallRingTimeoutMillis = 5_000)); runCurrent()
        handler.call("backend", payload()); runCurrent()
        // Nobody answers: the shorter ringing time from the settings applies.
        advanceTimeBy(5_001); runCurrent()
        assertEquals(CallEndReason.NO_ANSWER, assertIs<SessionCallState.Ended>(handler.state.value).reason)
        handler.dispose(); runCurrent()
    }

    /** A push as the backend sends it: only the backend makes pushes, so tests read them from JSON too. */
    private fun backendPush(json: JsonObject): CallPush = Json.decodeFromJsonElement(CallPush.serializer(), json)

    @OptIn(kotlin.time.ExperimentalTime::class)
    private fun ringPush(id: String, providerData: JsonObject) = backendPush(buildJsonObject {
        put("action", "ring"); put("call_id", id); put("provider", "agora")
        put("expires_at", kotlin.time.Clock.System.now().toEpochMilliseconds() + 30_000)
        put("provider_data", providerData); putJsonObject("metadata") { put("caller_name", "User B") }
    })

    @Test fun aRingPushRingsOnceTheAppConnects() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        handler.receivePush(ringPush("pushed", buildJsonObject { put("caller_id", 1002); put("channel_name", "room") })); runCurrent()
        assertIs<CommandResult.Accepted>(handler.connect(connectData(), noCredentials)); runCurrent()
        val ringing = assertIs<SessionCallState.Ongoing>(handler.state.value)
        assertEquals("pushed", ringing.context.callId)
        assertEquals(CallPhase.INCOMING, ringing.phase)
        handler.dispose(); runCurrent()
    }

    @Test fun aRingPushsAudioTokenIsReadAndUsedOnAnswer() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        handler.receivePush(ringPush("pushed", buildJsonObject { put("caller_id", 1002); put("channel_name", "room"); put("rtc_token", "from-push") })); runCurrent()
        // The host has no tokens: the push's is the only one.
        assertIs<CommandResult.Accepted>(handler.connect(connectData(), noCredentials)); runCurrent()
        assertIs<CommandResult.Accepted>(handler.accept("pushed")); runCurrent()
        assertEquals("pushed", bridge.joined)
        assertEquals("from-push", bridge.joinedToken)
        handler.dispose(); runCurrent()
    }

    private val caller = buildJsonObject { put("caller_id", 1002); put("channel_name", "room") }
    private fun cancelPush(id: String) = backendPush(buildJsonObject { put("action", "cancel"); put("call_id", id); put("provider", "agora") })

    // Push order isn't guaranteed: the caller's cancel can arrive before its ring, even in a fresh process.

    @Test fun aCancelPushBeforeAnyConnectStopsALaterRingPush() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        handler.receivePush(cancelPush("pushed")); runCurrent()
        handler.receivePush(ringPush("pushed", caller)); runCurrent()
        assertIs<CommandResult.Accepted>(handler.connect(connectData(), noCredentials)); runCurrent()
        assertIsNot<SessionCallState.Ongoing>(handler.state.value)
        handler.dispose(); runCurrent()
    }

    @Test fun aCancelPushBeforeAnyConnectStopsARingAfterTheConnect() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        handler.receivePush(cancelPush("pushed")); runCurrent()
        assertIs<CommandResult.Accepted>(handler.connect(connectData(), noCredentials)); runCurrent()
        handler.receivePush(ringPush("pushed", caller)); runCurrent()
        assertIsNot<SessionCallState.Ongoing>(handler.state.value)
        // Nor does a late invitation for it.
        val invite = Signal("pushed", SignalAction.INVITE, "room", SystemCallClock().wallMillis() + 30_000)
        bridge.events.onMessage("1002", Json.encodeToString(Signal.serializer(), invite)); runCurrent()
        assertIsNot<SessionCallState.Ongoing>(handler.state.value)
        handler.dispose(); runCurrent()
    }

    @Test fun aCancelPushAfterDisposeStopsALaterRingPush() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        assertIs<CommandResult.Accepted>(handler.connect(connectData(), noCredentials)); runCurrent()
        handler.dispose(); runCurrent()
        handler.receivePush(cancelPush("pushed")); runCurrent()
        handler.receivePush(ringPush("pushed", caller)); runCurrent()
        assertIs<CommandResult.Accepted>(handler.connect(connectData(), noCredentials)); runCurrent()
        assertIsNot<SessionCallState.Ongoing>(handler.state.value)
        handler.dispose(); runCurrent()
    }

    @Test fun aRingPushWithoutTheCallerOrChannelIsIgnored() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        assertIs<CommandResult.Accepted>(handler.connect(connectData(), noCredentials)); runCurrent()
        handler.receivePush(ringPush("no-caller", buildJsonObject { put("channel_name", "room") })); runCurrent()
        handler.receivePush(ringPush("blank", buildJsonObject { put("caller_id", " "); put("channel_name", "room") })); runCurrent()
        handler.receivePush(ringPush("not-a-number", buildJsonObject { put("caller_id", "ravi"); put("channel_name", "room") })); runCurrent()
        assertIsNot<SessionCallState.Ongoing>(handler.state.value)
        handler.dispose(); runCurrent()
    }

    @Test fun publicConfigurationReachesAllProviderTimers() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        handler.connect(connectData(), noCredentials, CallingSettings(11_000, 22_000, 3_000, 4_000, 5_000, 6_000)); runCurrent()
        val options = assertNotNull(bridge.connected).options
        assertEquals(11_000L, options.invitationTimeoutMillis)
        assertEquals(22_000L, options.reconnectTimeoutMillis)
        assertEquals(3_000L, options.disconnectDetectionTimeoutMillis)
        assertEquals(4_000L, options.connectionTimeoutMillis)
        assertEquals(5_000L, options.mediaTimeoutMillis)
        assertEquals(6_000L, options.operationTimeoutMillis)
        handler.dispose(); runCurrent()
    }

    @Test fun newSettingsForTheSameUserApplyWithoutSigningInAgain() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        handler.connect(connectData(), noCredentials); runCurrent()
        assertEquals(30_000, bridge.connected?.options?.reconnectTimeoutMillis)
        assertIs<CommandResult.Accepted>(handler.connect(connectData(), noCredentials, CallingSettings(incomingCallRingTimeoutMillis = 5_000))); runCurrent()
        assertEquals(1, bridge.connections)
        // Calls from now on ring for the new time.
        handler.call("backend", payload()); runCurrent()
        advanceTimeBy(5_001); runCurrent()
        assertEquals(CallEndReason.NO_ANSWER, assertIs<SessionCallState.Ended>(handler.state.value).reason)
        handler.dispose(); runCurrent()
    }

    @Test fun invalidConnectDataFailsBeforeNativeInitializationAndDoesNotEchoTokens() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        // Each bad payload, and what its error message names.
        val invalid = listOf(
            buildJsonObject { put("rtm_token", "private-token") } to "missing app_id, user_id",
            buildJsonObject {
                put("app_id", "app"); put("user_id", 1001)
                put("rtm_token", buildJsonObject { put("value", "private-token") })
            } to "wrong type",
        )
        for ((data, problem) in invalid) {
            val outcome = assertIs<CommandResult.Rejected>(handler.connect(data, noCredentials))
            assertEquals(CallingErrorCode.INVALID_CONFIGURATION, outcome.error.code)
            assertContains(outcome.error.message, problem)
            assertFalse(outcome.error.message.contains("private-token"))
        }
        assertEquals(0, bridge.connections)
    }

    @Test fun aUserIdThatIsNotANumberIsInvalidData() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        // Agora's servers know users only by number, so the backend sends one.
        val outcome = assertIs<CommandResult.Rejected>(handler.connect(connectData(userId = JsonPrimitive("asha")), noCredentials))
        assertEquals(CallingErrorCode.INVALID_CONFIGURATION, outcome.error.code)
        assertEquals(0, bridge.connections)
        val call = assertIs<CommandResult.Rejected>(handler.call("backend", buildJsonObject { put("peer_id", "ravi"); put("channel_name", "room") }))
        assertEquals(CallingErrorCode.INVALID_CONFIGURATION, call.error.code)
    }

    @Test fun malformedCallPayloadFailsWithoutNativeInitializationAndDoesNotEchoTokens() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        val outcome = assertIs<CommandResult.Rejected>(handler.call("backend", buildJsonObject { put("rtc_token", "private-token") }))
        assertEquals(CallingErrorCode.INVALID_CONFIGURATION, outcome.error.code)
        assertContains(outcome.error.message, "missing peer_id, channel_name")
        assertEquals(0, bridge.connections)
        assertFalse(outcome.error.message.contains("private-token"))
    }

    @Test fun connectFailureCancelsConnectionDeadline() = runTest {
        val handler = AgoraCallingHandler({ FakeTransport(failConnect = true) }, backgroundScope)
        val outcome = handler.connect(connectData(), noCredentials)
        assertEquals(CallingErrorCode.PROVIDER_FAILURE, assertIs<CommandResult.Rejected>(outcome).error.code)
        advanceTimeBy(16_000); runCurrent()
        assertFalse(handler.connection.value.connecting)
        handler.dispose(); runCurrent()
    }

    @Test fun cancellingConnectDisconnectsNativeClients() = runTest {
        val bridge = FakeTransport(ready = false); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        val job = launch { handler.connect(connectData(), noCredentials) }
        runCurrent(); assertTrue(handler.connection.value.connecting)
        job.cancelAndJoin(); runCurrent()
        assertTrue(bridge.disconnections > 0)
        assertFalse(handler.connection.value.ready)
        handler.dispose(); runCurrent()
    }

    @Test fun disconnectStopsPendingAndQueuedPreparationWithoutCancellingTheHost() = runTest {
        val bridge = FakeTransport(ready = false)
        val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        val first = backgroundScope.async { handler.prepare(config) }
        val queued = backgroundScope.async { handler.prepare(config.copy(uid = 1003u)) }
        runCurrent()
        val oldEvents = bridge.events
        assertIs<CommandResult.Accepted>(handler.disconnect()); runCurrent()
        assertIs<CommandResult.Rejected>(first.await())
        assertIs<CommandResult.Rejected>(queued.await())
        assertTrue(currentCoroutineContext().isActive)
        assertEquals(1, bridge.connections)
        assertFalse(handler.connection.value.ready)
        oldEvents.onReady(); runCurrent()
        assertFalse(handler.connection.value.ready)
        bridge.autoReady = true
        assertIs<CommandResult.Accepted>(handler.prepare(config))
        assertEquals(2, bridge.connections)
        handler.dispose(); runCurrent()
    }

    @Test fun disposeInvalidatesPreparationBeforeNativeSessionCreation() = runTest {
        val bridge = FakeTransport()
        val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        val pending = backgroundScope.async(start = CoroutineStart.UNDISPATCHED) { handler.prepare(config) }
        handler.dispose(); runCurrent()
        assertIs<CommandResult.Rejected>(pending.await())
        assertEquals(0, bridge.connections)
        assertEquals(ConnectionState.CLOSED, handler.connection.value.state)
    }

    @Test fun aConnectRightAfterDisposeWaitsForTheReleaseAndIgnoresOldSessionWork() = runTest {
        val old = FakeTransport(); val fresh = FakeTransport()
        var creations = 0
        val handler = AgoraCallingHandler({ if (creations++ == 0) old else fresh }, backgroundScope)
        val renewing = CredentialSource { buildJsonObject { put("rtm_token", "renewed") } }
        assertIs<CommandResult.Accepted>(handler.connect(connectData(), renewing))
        // A token renewal is stuck inside the native SDK when dispose arrives.
        old.waitForRenewal = CompletableDeferred()
        old.events.onCredentialsExpiring(AgoraCredentialScope.SIGNALING); runCurrent()
        assertEquals(listOf("renewed"), old.renewedTokens)
        handler.dispose()
        assertEquals(ConnectionState.CLOSED, handler.connection.value.state)
        // A connect at once waits for the old session's release, then signs in with a new one.
        assertIs<CommandResult.Accepted>(handler.prepare(config))
        assertTrue(old.disconnections > 0)
        assertEquals(2, creations)
        assertTrue(handler.connection.value.ready)
        // The old session's late work changes nothing.
        assertNotNull(old.waitForRenewal).complete(Unit); runCurrent()
        assertTrue(handler.connection.value.ready)
        old.events.onFailure(CallingError(CallingErrorCode.CONNECTION_LOST, "Old session")); runCurrent()
        assertTrue(handler.connection.value.ready)
        handler.dispose(); runCurrent()
    }

    @Test fun aSlowTokenRenewalHoldsUpNoCall() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        val renewing = CredentialSource { buildJsonObject { put("rtm_token", "renewed") } }
        assertIs<CommandResult.Accepted>(handler.connect(connectData(), renewing)); runCurrent()
        // Agora is slow to answer a token renewal. Calls go on meanwhile.
        bridge.waitForRenewal = CompletableDeferred()
        bridge.events.onCredentialsExpiring(AgoraCredentialScope.SIGNALING); runCurrent()
        assertEquals(listOf("renewed"), bridge.renewedTokens)
        val call = handler.startCall("out", payload(), null); runCurrent()
        assertEquals(CallPhase.OUTGOING, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        assertIs<CommandResult.Accepted>(call.hangup()); runCurrent()
        assertEquals(CallEndReason.CANCELLED, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        assertEquals(listOf("out:INVITE", "out:END"), bridge.signals())
        assertNotNull(bridge.waitForRenewal).complete(Unit); runCurrent()
        assertIsNot<SessionCallState.Ongoing>(handler.state.value)
        handler.dispose(); runCurrent()
    }

    @Test fun aNewTokenForTheSameUserWaitsForAgoraWithoutHoldingUpCalls() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        assertIs<CommandResult.Accepted>(handler.connect(connectData(), noCredentials)); runCurrent()
        bridge.waitForRenewal = CompletableDeferred()
        val connecting = async { handler.connect(connectData(rtmToken = "rtm-2"), noCredentials) }; runCurrent()
        assertEquals(listOf("rtm-2"), bridge.renewedTokens)
        assertFalse(connecting.isCompleted)
        // A call starts while Agora answers.
        val call = handler.startCall("out", payload(), null); runCurrent()
        assertEquals(CallPhase.OUTGOING, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        assertNotNull(bridge.waitForRenewal).complete(Unit); runCurrent()
        assertIs<CommandResult.Accepted>(connecting.await())
        handler.dispose(); runCurrent()
    }

    @Test fun aCallHungUpBeforeSetupRunsSendsNothing() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        assertIs<CommandResult.Accepted>(handler.connect(connectData(), noCredentials)); runCurrent()
        val call = handler.startCall("early", payload(), null)
        assertIs<CommandResult.Accepted>(call.hangup()); runCurrent()
        assertEquals(CallEndReason.CANCELLED, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        assertEquals(emptyList(), bridge.signals())
        assertIsNot<SessionCallState.Ongoing>(handler.state.value)
        handler.dispose(); runCurrent()
    }

    @Test fun aCallHungUpOnceItRingsTellsTheOtherPhone() = runTest {
        val bridge = FakeTransport(); val handler = AgoraCallingHandler({ bridge }, backgroundScope)
        assertIs<CommandResult.Accepted>(handler.connect(connectData(), noCredentials)); runCurrent()
        val call = handler.startCall("out", payload(), null); runCurrent()
        assertEquals(CallPhase.OUTGOING, assertIs<ProviderCallState.Ongoing>(call.state.value).phase)
        assertIs<CommandResult.Accepted>(call.hangup()); runCurrent()
        assertEquals(CallEndReason.CANCELLED, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        assertEquals(listOf("out:INVITE", "out:END"), bridge.signals())
        assertIsNot<SessionCallState.Ongoing>(handler.state.value)
        handler.dispose(); runCurrent()
    }

    @Test fun publicSdkConnectsRoutesBackendRequestsAndFetchesTokensThroughTheHost() = runSdkTest {
        // On iOS the public SDK was created at startup on the real main queue, which the blocked test thread
        // never runs, so connect would wait for ever. Android runs it; the coordinator tests cover the rest on iOS.
        if (publicSdkRunsOnTheRealMainQueue) return@runSdkTest
        try {
            val bridge = FakeTransport()
            var nativeCreations = 0
            val handler = AgoraCallingHandler({ nativeCreations++; bridge }, backgroundScope)
            val events = mutableListOf<CallingEvent>()
            backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
                LokalCallingSdk.events.collect { events += it }
            }
            LokalCallingSdk.register(handler)
            runCurrent()
            val offline = LokalCallingSdk.providerStatus().unavailable.single()
            assertEquals(AgoraCallingHandler.NOT_CONNECTED, offline.reasonCode)
            assertEquals(agoraMetadata.vendorSdkVersions, offline.metadata.vendorSdkVersions)
            assertEquals(ProviderConnection(), LokalCallingSdk.connections.value[CallingProvider.AGORA])
            assertEquals(0, nativeCreations)

            val credentialRequests = mutableListOf<CredentialRequest>()
            LokalCallingSdk.setCredentialProvider { request -> credentialRequests += request; CredentialAnswer.fromJson(buildJsonObject { put("rtc_token", "host-media-token") }) }
            LokalCallingSdk.setConnectRequestProvider { ConnectRequest.fromJson(backendConnect(connectData())) }
            val result = LokalCallingSdk.connect()
            runCurrent()
            assertEquals(ConnectResult.Applied(mapOf(CallingProvider.AGORA to ProviderOutcome.Online)), result)
            // Removed at once: with it set, a later drop in this test would start the SDK's own reconnect on the
            // real main dispatcher, which outlives the test.
            LokalCallingSdk.setConnectRequestProvider(null)
            assertEquals(ConnectionState.CONNECTED, LokalCallingSdk.connections.value[CallingProvider.AGORA]?.state)
            assertEquals(CallingProvider.AGORA, LokalCallingSdk.providerStatus().available.single().provider)

            val outgoing = LokalCallingSdk.call(backendCall("backend", payload()))
            val id = outgoing.callId
            runCurrent()
            assertEquals(CallPhase.OUTGOING, assertIs<CallStatus.Ongoing>(outgoing.state.value.status).phase)
            assertEquals(1, bridge.connections)
            assertEquals("backend", LokalCallingSdk.currentCall.value?.context?.callId)
            assertIs<CommandResult.Accepted>(outgoing.hangup()); runCurrent()
            assertEquals(1, events.count { it.callId == id && it is CallingEvent.CallEnded })
            assertTrue(credentialRequests.isEmpty()) // The outgoing call carried its own media token.

            val callerData = buildJsonObject { put("caller", "Asha") }
            val signal = Signal("business-id", SignalAction.INVITE, "room", SystemCallClock().wallMillis() + 30_000, metadata = callerData)
            bridge.events.onMessage("1002", Json.encodeToString(Signal.serializer(), signal)); runCurrent()
            val incoming = events.filterIsInstance<CallingEvent.IncomingCall>().single()
            assertEquals(CallingProvider.AGORA, incoming.call.provider)
            assertEquals("business-id", incoming.call.providerData["call_id"]?.jsonPrimitive?.content)
            assertEquals(JsonPrimitive(1002), incoming.call.providerData["peer_id"])
            assertEquals("business-id", incoming.callId)
            // The caller's data reaches the app, so it can show who is ringing.
            assertEquals(callerData, incoming.metadata)
            assertFalse("rtc_token" in incoming.call.providerData)
            assertSame(incoming.handle, LokalCallingSdk.currentCall.value)
            assertIs<CommandResult.Accepted>(incoming.handle.accept()); runCurrent()
            // The invitation carried no media token, so Agora asked the host for one, and a fresh Signaling token with it.
            val asked = credentialRequests.single()
            assertEquals(CallingProvider.AGORA, asked.provider)
            assertEquals(Json.parseToJsonElement("""{"user_id":1001,"tokens":[{"scope":"signaling"},{"scope":"media","channel_name":"room","call_id":"business-id"}]}"""), asked.data)
            assertEquals(signal.callId, bridge.joined)
            assertEquals("host-media-token", bridge.joinedToken)
            bridge.events.onLocalJoined(signal.callId)
            bridge.events.onRemoteJoined(signal.callId, "1002"); runCurrent()
            assertEquals(1, events.count { it is CallingEvent.CallConnected && it.callId == incoming.callId })
            assertIs<CommandResult.Accepted>(incoming.handle.hangup()); runCurrent()
            assertIs<CommandResult.Rejected>(incoming.handle.accept())
            assertEquals(1, events.count { it is CallingEvent.CallEnded && it.callId == incoming.callId })
            val endedIncoming = assertNotNull(LokalCallingSdk.currentCall.value).state.value
            bridge.events.onMessage("1002", Json.encodeToString(Signal.serializer(), signal)); runCurrent()
            assertSame(endedIncoming, assertNotNull(LokalCallingSdk.currentCall.value).state.value)
            assertEquals(1, events.filterIsInstance<CallingEvent.IncomingCall>().size)

            // Both users call each other at once. Their call ID is smaller, so theirs goes on:
            // ours ends CANCELLED and theirs rings. Core must not turn it away as busy.
            val ours = LokalCallingSdk.call(backendCall("m-ours", payload())); runCurrent()
            val theirs = Signal("a-theirs", SignalAction.INVITE, "room", SystemCallClock().wallMillis() + 30_000)
            bridge.events.onMessage("1002", Json.encodeToString(Signal.serializer(), theirs)); runCurrent()
            assertEquals(CallEndReason.CANCELLED, assertIs<CallStatus.Ended>(ours.state.value.status).reason)
            val crossed = events.filterIsInstance<CallingEvent.IncomingCall>().last()
            assertEquals("a-theirs", crossed.callId)
            assertSame(crossed.handle, LokalCallingSdk.currentCall.value)
            assertEquals(CallPhase.INCOMING, assertIs<CallStatus.Ongoing>(crossed.handle.state.value.status).phase)
            assertIs<CommandResult.Accepted>(crossed.handle.reject()); runCurrent()

            val failedCall = LokalCallingSdk.call(backendCall("backend-failure", payload()))
            val failedId = failedCall.callId
            runCurrent()
            val nativeError = CallingError(CallingErrorCode.CONNECTION_LOST, "Media disconnected", "native-code")
            bridge.events.onFailure(nativeError, failedId); runCurrent()
            val failed = assertNotNull(LokalCallingSdk.currentCall.value).state.value
            assertEquals(nativeError, assertIs<CallStatus.Failed>(failed.status).error)
            assertEquals(1, events.count { it is CallingEvent.CallFailed && it.callId == failedId })
            assertTrue(events.none { it is CallingEvent.CallEnded && it.callId == failedId })
            LokalCallingSdk.shutdown(); runCurrent()
            assertSame(failed, assertNotNull(LokalCallingSdk.currentCall.value).state.value)
            assertEquals(ConnectionState.CLOSED, LokalCallingSdk.connections.value[CallingProvider.AGORA]?.state)
        } finally {
            LokalCallingSdk.setCredentialProvider(null)
        }
    }

    @Test fun onlyMessagesInASupportedFormatAreRead() {
        val protocol = CallProtocol()
        val signal = Signal("business-call", SignalAction.INVITE, "room", 31_000)
        assertEquals(signal, protocol.decode(protocol.encode(signal)))
        assertNull(protocol.decode(protocol.encode(signal.copy(version = 2))))
        // An invitation without a call ID cannot be answered, so it is ignored.
        assertNull(protocol.decode(protocol.encode(signal.copy(callId = ""))))
        assertNull(protocol.decode("not json"))
    }

    private class FakeTransport(private val failConnect: Boolean = false, private val ready: Boolean = true) : AgoraTransport {
        lateinit var events: AgoraTransportEvents
        var joined: String? = null
        var joinedToken: String? = null
        var autoReady = ready
        var waitForRenewal: CompletableDeferred<Unit>? = null
        val renewedTokens = mutableListOf<String>()
        var connections = 0; var disconnections = 0; var sent: String? = null
        private val allSent = mutableListOf<String>()
        /** Every message sent, as "callId:ACTION". */
        fun signals() = allSent.map { Json.decodeFromString<Signal>(it).let { s -> "${s.callId}:${s.action}" } }
        override fun connect(config: AgoraConnectionConfig, events: AgoraTransportEvents) {
            this.events = events
            connected = config
            connections++
            if (failConnect) events.onFailure(CallingError(CallingErrorCode.PROVIDER_FAILURE, "Login refused."))
            else if (autoReady) events.onReady()
        }
        override fun publish(recipient: String, body: String, messageId: String) { sent = body; allSent += body }
        override fun joinAudio(callId: String, channel: String, uid: UInt, credentials: AgoraCredentials, onSpeaker: Boolean, disconnectDetectionTimeoutMillis: Long) { joined = callId; joinedToken = credentials.rtcToken }
        override fun leaveAudio() {}
        override fun watchAudioDevices(callId: String) {}
        override fun stopWatchingAudioDevices() {}
        var connected: AgoraConnectionConfig? = null
        override fun setMicrophoneMuted(muted: Boolean) = CommandResult.Accepted
    override fun setOnHold(onHold: Boolean, microphoneMuted: Boolean) = CommandResult.Accepted
    override fun setMicrophoneOn(on: Boolean) = CommandResult.Accepted
        override fun setAudioRoute(route: AudioRoute) = CommandResult.Accepted
        override suspend fun renewCredentials(credentials: AgoraCredentials, scope: AgoraCredentialScope): CallingError? {
            renewedTokens += if (scope == AgoraCredentialScope.MEDIA) credentials.rtcToken else credentials.rtmToken
            waitForRenewal?.await()
            return refuseRenewal
        }
        var refuseRenewal: CallingError? = null
        override fun disconnect() { disconnections++ }
    }
}

/** Whether the public SDK object runs on the platform's real main queue in tests: true on iOS, where tests can't drive it. */
internal expect val publicSdkRunsOnTheRealMainQueue: Boolean
