package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.summaries.MemorySummaryFiles
import com.lokalapps.sdk.calling.internal.runtime.*

import com.lokalapps.sdk.calling.testkit.FakeCallingProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionTest {
    private val loginData = buildJsonObject { put("user_id", "1001") }
    private fun connectAgora() = ConnectRequest(listOf(ProviderConnect(CallingProvider.AGORA, loginData)))

    @Test fun registeredProviderIsListedAsDisconnectedBeforeConnect() = runTest {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone())
        assertTrue(runtime.connections.value.isEmpty())
        runtime.register(FakeCallingProvider(backgroundScope, connected = false))
        assertEquals(mapOf(CallingProvider.AGORA to ProviderConnection()), runtime.connections.value)
    }

    private fun applied(outcome: ProviderOutcome) = ConnectResult.Applied(mapOf(CallingProvider.AGORA to outcome))
    private fun TestScope.connected(): Pair<CallingRuntime, FakeCallingProvider> {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone()); val provider = FakeCallingProvider(backgroundScope, connected = false)
        runtime.register(provider)
        return runtime to provider
    }

    @Test fun connectHandsTheProvidersDataToItAndReportsItsOutcomeAndStatus() = runTest {
        val (runtime, provider) = connected()
        assertEquals(applied(ProviderOutcome.Online), runtime.connectWith(connectAgora()))
        assertSame(loginData, provider.connects.single())
        assertEquals(ConnectionState.CONNECTED, runtime.connections.value.getValue(CallingProvider.AGORA).state)
    }

    @Test fun aConnectWhileEveryListedProviderIsConnectedSkipsTheBackendUnlessForced() = runTest {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone()); val provider = FakeCallingProvider(backgroundScope, connected = false)
        runtime.register(provider)
        var asked = 0
        runtime.setConnectRequestProvider { asked++; connectAgora() }
        // Nothing connected yet: it asks.
        assertEquals(ConnectResult.Applied(mapOf(CallingProvider.AGORA to ProviderOutcome.Online)), runtime.connect()); runCurrent()
        assertEquals(1, asked)
        // Connected: it answers at once.
        assertEquals(ConnectResult.Applied(mapOf(CallingProvider.AGORA to ProviderOutcome.Online)), runtime.connect())
        assertEquals(1, asked)
        assertEquals(1, provider.connects.size)
        runtime.connect(forceFetchConfig = true); runCurrent()
        assertEquals(2, asked)
    }

    @Test fun aConnectAsksTheBackendWhenAListedProviderIsNotConnected() = runTest {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone()); val provider = FakeCallingProvider(backgroundScope, connected = false)
        runtime.register(provider)
        var asked = 0
        runtime.setConnectRequestProvider { asked++; connectAgora() }
        runtime.connect(); runCurrent()
        // The app disconnected it: the next connect asks again and brings it back.
        runtime.disconnect(CallingProvider.AGORA); runCurrent()
        assertEquals(ConnectResult.Applied(mapOf(CallingProvider.AGORA to ProviderOutcome.Online)), runtime.connect()); runCurrent()
        assertEquals(2, asked)
        assertEquals(ConnectionState.CONNECTED, runtime.connections.value.getValue(CallingProvider.AGORA).state)
    }

    @Test fun withoutDataNothingChanges() = runTest {
        val (runtime, provider) = connected()
        assertEquals(CallingErrorCode.INVALID_STATE, assertIs<ConnectResult.NoData>(runtime.connect()).error.code)
        runtime.connectWith(connectAgora())
        // Logged out, or the backend failed: the user stays as they are.
        assertEquals(CallingErrorCode.INVALID_STATE, assertIs<ConnectResult.NoData>(runtime.connectWith(null)).error.code)
        runtime.setConnectRequestProvider { error("backend down") }
        assertEquals(CallingErrorCode.PROVIDER_FAILURE, assertIs<ConnectResult.NoData>(runtime.connect(forceFetchConfig = true)).error.code)
        assertEquals(1, provider.connects.size)
        assertEquals(ConnectionState.CONNECTED, runtime.connections.value.getValue(CallingProvider.AGORA).state)
    }

    @Test fun aProviderThatNeverAnswersTimesOutAndItsLateAnswerIsNotApplied() = runTest {
        val (runtime, provider) = connected()
        val backend = CompletableDeferred<ConnectRequest?>()
        runtime.setConnectRequestProvider { backend.await() }
        val result = async { runtime.connect() }
        advanceTimeBy(CONNECT_DATA_WAIT_MILLIS - 1); runCurrent()
        assertFalse(result.isCompleted)
        advanceTimeBy(2); runCurrent()
        assertEquals(CallingErrorCode.TIMEOUT, assertIs<ConnectResult.NoData>(result.await()).error.code)
        backend.complete(connectAgora()); runCurrent()
        assertTrue(provider.connects.isEmpty())
    }

    @Test fun connectDataTheAppCannotReadIsInvalidConfiguration() = runTest {
        val (runtime, provider) = connected()
        runtime.setConnectRequestProvider { ConnectRequest.fromJson("""{"providers":"agora"}""") }
        val error = assertIs<ConnectResult.NoData>(runtime.connect()).error
        assertEquals(CallingErrorCode.INVALID_CONFIGURATION, error.code)
        assertEquals("The connect data can't be read: providers must be a list", error.message)
        assertTrue(provider.connects.isEmpty())
    }

    @Test fun providersThisSdkDoesNotKnowAreReportedAndTheOthersConnect() = runTest {
        val (runtime, _) = connected()
        val request = ConnectRequest.fromJson(
            """{"providers":[{"provider":"agora","provider_data":{"user_id":"1001"}},{"provider":"newcomer","provider_data":{}}]}""")
        assertEquals(ConnectResult.Applied(mapOf(CallingProvider.AGORA to ProviderOutcome.Online), listOf("newcomer")), runtime.connectWith(request))
    }

    @Test fun theBackendsSettingsAndPushChoiceReachTheProvider() = runTest {
        val (runtime, provider) = connected()
        runtime.connectWith(ConnectRequest.fromJson(
            """{"settings":{"incoming_call_ring_timeout_millis":45000},"providers":[{"provider":"agora","provider_data":{"user_id":"1001"}}]}"""))
        // What the backend left out keeps its default.
        assertEquals(CallingSettings(incomingCallRingTimeoutMillis = 45_000, callReconnectTimeoutMillis = 30_000), provider.settings)
        runtime.call(CallRequest.fromJson("""{"call_id":"c1","provider":"agora","provider_data":{"peer":"1002"},"push_wakes_callee":false}""")); runCurrent()
        assertEquals(listOf(false), provider.pushWakesCallees)
    }

    @Test fun callsFailUntilTheProviderIsConnected() = runTest {
        val (runtime, provider) = connected()
        val request = CallRequest("backend-call", CallingProvider.AGORA, buildJsonObject { put("peer", "remote-user") })
        val offline = runtime.call(request); runCurrent()
        val error = assertIs<CallStatus.Failed>(offline.state.value.status).error
        assertEquals(CallingErrorCode.PROVIDER_UNAVAILABLE, error.code)
        assertEquals("not_connected", error.providerCode)
        assertTrue(provider.started.isEmpty())
        runtime.connectWith(connectAgora())
        val online = runtime.call(request); runCurrent()
        assertIs<CallStatus.Ongoing>(online.state.value.status)
    }

    @Test fun rejectedConnectIsReturnedAndShownInStatus() = runTest {
        val (runtime, provider) = connected()
        val error = CallingError(CallingErrorCode.CREDENTIAL_FAILURE, "Bad token.")
        provider.connectResult = CommandResult.Rejected(error)
        assertEquals(applied(ProviderOutcome.Failed(error)), runtime.connectWith(connectAgora()))
        assertEquals(ProviderConnection(ConnectionState.DISCONNECTED, error), runtime.connections.value.getValue(CallingProvider.AGORA))
    }

    @Test fun unregisteredProviderGetsItsOwnFailure() = runTest {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone())
        val outcome = assertIs<ConnectResult.Applied>(runtime.connectWith(connectAgora())).providers.getValue(CallingProvider.AGORA)
        assertEquals(CallingErrorCode.UNSUPPORTED_PROVIDER, assertIs<ProviderOutcome.Failed>(outcome).error.code)
    }

    @Test fun repeatedProviderFailsWithoutConnecting() = runTest {
        val (runtime, provider) = connected()
        val entry = ProviderConnect(CallingProvider.AGORA, loginData)
        val outcome = assertIs<ConnectResult.Applied>(runtime.connectWith(ConnectRequest(listOf(entry, entry)))).providers.getValue(CallingProvider.AGORA)
        assertEquals(CallingErrorCode.INVALID_CONFIGURATION, assertIs<ProviderOutcome.Failed>(outcome).error.code)
        assertTrue(provider.connects.isEmpty())
    }

    @Test fun aProviderTheDataNoLongerListsIsDisconnected() = runTest {
        val (runtime, _) = connected()
        runtime.connectWith(connectAgora())
        assertEquals(applied(ProviderOutcome.Offline), runtime.connectWith(ConnectRequest(emptyList())))
        assertEquals(ConnectionState.DISCONNECTED, runtime.connections.value.getValue(CallingProvider.AGORA).state)
        // Already offline: nothing to report.
        assertEquals(ConnectResult.Applied(emptyMap()), runtime.connectWith(ConnectRequest(emptyList())))
        assertEquals(applied(ProviderOutcome.Online), runtime.connectWith(connectAgora()))
    }

    @Test fun duringACallNewDataAndDisconnectingWaitForTheCallToEnd() = runTest {
        val (runtime, provider) = connected()
        runtime.connectWith(connectAgora())
        val newData = buildJsonObject { put("user_id", "1002") }
        suspend fun inCall(): CallHandle = runtime.call(CallRequest(nextId(), CallingProvider.AGORA, buildJsonObject { put("peer", "remote-user") })).also { runCurrent() }

        // The same data changes nothing, even during a call.
        val first = inCall()
        assertEquals(applied(ProviderOutcome.Online), runtime.connectWith(connectAgora()))
        // New data waits, then applies when the call ends.
        assertEquals(applied(ProviderOutcome.AfterCall), runtime.connectWith(ConnectRequest(listOf(ProviderConnect(CallingProvider.AGORA, newData)))))
        assertSame(loginData, provider.connectedWith)
        first.hangup(); runCurrent()
        assertSame(newData, provider.connectedWith)

        // Dropped during a call: disconnected when it ends, and the call goes on meanwhile.
        val second = inCall()
        assertEquals(applied(ProviderOutcome.AfterCall), runtime.connectWith(ConnectRequest(emptyList())))
        assertIs<CallStatus.Ongoing>(second.state.value.status)
        assertEquals(ConnectionState.CONNECTED, runtime.connections.value.getValue(CallingProvider.AGORA).state)
        second.hangup(); runCurrent()
        assertEquals(ConnectionState.DISCONNECTED, runtime.connections.value.getValue(CallingProvider.AGORA).state)
    }

    @Test fun theLatestDataReplacesAChangeStillWaitingForACall() = runTest {
        val (runtime, provider) = connected()
        runtime.connectWith(connectAgora())
        val call = runtime.call(CallRequest(nextId(), CallingProvider.AGORA, buildJsonObject { put("peer", "remote-user") })); runCurrent()
        runtime.connectWith(ConnectRequest(emptyList()))
        // The backend lists it again, with the same data: nothing is left to do after the call.
        assertEquals(applied(ProviderOutcome.Online), runtime.connectWith(connectAgora()))
        call.hangup(); runCurrent()
        assertEquals(ConnectionState.CONNECTED, runtime.connections.value.getValue(CallingProvider.AGORA).state)
        assertEquals(2, provider.connects.size)
    }

    @Test fun anAppDisconnectCancelsAChangeWaitingForACall() = runTest {
        val (runtime, provider) = connected()
        runtime.connectWith(connectAgora())
        val call = runtime.call(CallRequest(nextId(), CallingProvider.AGORA, buildJsonObject { put("peer", "remote-user") })); runCurrent()
        runtime.connectWith(ConnectRequest(listOf(ProviderConnect(CallingProvider.AGORA, buildJsonObject { put("user_id", "1002") }))))
        runtime.disconnect(CallingProvider.AGORA); runCurrent()
        assertIs<CallStatus.Ended>(call.state.value.status)
        assertNull(provider.connectedWith)
        assertEquals(ConnectionState.DISCONNECTED, runtime.connections.value.getValue(CallingProvider.AGORA).state)
    }

    @Test fun aReplacedManualSourceCannotOverwriteTheNewConnection() = runTest {
        val (runtime, provider) = connected()
        val oldData = CompletableDeferred<ConnectRequest>()
        runtime.setConnectRequestProvider { oldData.await() }
        val old = async { runtime.connect() }; runCurrent()
        val newer = buildJsonObject { put("user_id", "2002") }
        runtime.setConnectRequestProvider { ConnectRequest(listOf(ProviderConnect(CallingProvider.AGORA, newer))) }
        assertIs<ConnectResult.Applied>(runtime.connect())
        oldData.complete(connectAgora()); runCurrent()
        assertEquals(CallingErrorCode.INVALID_STATE, assertIs<ConnectResult.NoData>(old.await()).error.code)
        assertEquals(listOf(newer), provider.connects)
        assertSame(newer, provider.connectedWith)
    }

    @Test fun removingAndReinstallingTheSameSourceInvalidatesItsPendingData() = runTest {
        val (runtime, provider) = connected()
        val data = CompletableDeferred<ConnectRequest>()
        val source = ConnectRequestProvider { data.await() }
        runtime.setConnectRequestProvider(source)
        val pending = async { runtime.connect() }; runCurrent()
        runtime.setConnectRequestProvider(null)
        runtime.setConnectRequestProvider(source)
        data.complete(connectAgora()); runCurrent()
        assertIs<ConnectResult.NoData>(pending.await())
        assertTrue(provider.connects.isEmpty())
    }

    @Test fun removedManualSourceCannotQueueOldSettingsDuringACall() = runTest {
        val (runtime, provider) = connected()
        runtime.connectWith(connectAgora())
        val call = runtime.call(CallRequest(nextId(), CallingProvider.AGORA, buildJsonObject { put("peer", "remote-user") }))
        runCurrent()
        val data = CompletableDeferred<ConnectRequest>()
        runtime.setConnectRequestProvider { data.await() }
        val pending = async { runtime.connect(forceFetchConfig = true) }; runCurrent()
        runtime.setConnectRequestProvider(null)
        data.complete(ConnectRequest(emptyList())); runCurrent()
        assertIs<ConnectResult.NoData>(pending.await())
        call.hangup(); runCurrent()
        assertEquals(ConnectionState.CONNECTED, provider.connection.value.state)
        assertSame(loginData, provider.connectedWith)
    }

    private var ids = 0
    private fun nextId() = "call-${++ids}"

    @Test fun disconnectIsReflectedInStatus() = runTest {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone()); val provider = FakeCallingProvider(backgroundScope, connected = false)
        runtime.register(provider)
        runtime.connectWith(connectAgora())
        runtime.disconnect(CallingProvider.AGORA); runCurrent()
        assertEquals(ConnectionState.DISCONNECTED, runtime.connections.value.getValue(CallingProvider.AGORA).state)
    }

    @Test fun providerCredentialRequestsReachTheHostWithTheProviderNameAndReturnItsAnswer() = runTest {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone()); val provider = FakeCallingProvider(backgroundScope, connected = false)
        runtime.register(provider)
        runtime.connectWith(connectAgora())
        val asked = buildJsonObject { put("scope", "media"); put("channel_name", "c-42") }
        val answer = buildJsonObject { put("rtc_token", "fresh") }
        val requests = mutableListOf<CredentialRequest>()
        runtime.setCredentialProvider { request -> requests += request; CredentialAnswer.fromJson(answer) }
        assertSame(answer, provider.requestCredentials(asked))
        assertEquals(CredentialRequest(CallingProvider.AGORA, asked), requests.single())
    }

    @Test fun aCredentialRequestIsSentAsTheProviderCodeAndItsData() {
        val request = CredentialRequest(CallingProvider.AGORA, buildJsonObject { put("scope", "signaling"); put("user_id", "1001") })
        assertEquals("""{"provider":"agora","data":{"scope":"signaling","user_id":"1001"}}""", request.toJson())
    }

    @Test fun missingOrFailingCredentialProviderGivesTheProviderNull() = runTest {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone()); val provider = FakeCallingProvider(backgroundScope, connected = false)
        runtime.register(provider)
        runtime.connectWith(connectAgora())
        val asked = buildJsonObject { put("scope", "signaling") }
        assertNull(provider.requestCredentials(asked))
        runtime.setCredentialProvider { error("backend down") }
        assertNull(provider.requestCredentials(asked))
        runtime.setCredentialProvider { CredentialAnswer.fromJson(buildJsonObject {}) }
        runtime.setCredentialProvider(null)
        assertNull(provider.requestCredentials(asked))
    }
}
