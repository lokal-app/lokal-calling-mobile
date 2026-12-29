package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.summaries.MemorySummaryFiles
import com.lokalapps.sdk.calling.internal.runtime.*

import com.lokalapps.sdk.calling.testkit.FakeCallingProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.*

/** The SDK connects by itself, with fresh data from the app: for a call push, and when a connection the app made drops for good. */
@OptIn(ExperimentalCoroutinesApi::class)
class AutoConnectTest {
    private fun request(userId: String = "expert") = ConnectRequest(listOf(ProviderConnect(CallingProvider.AGORA, buildJsonObject { put("user_id", userId) })))
    private val FakeCallingProvider.users get() = connects.map { it["user_id"]?.jsonPrimitive?.content }
    private var asked = 0
    private val app = ConnectRequestProvider { asked++; request() }
    private val lost = CallingError(CallingErrorCode.CONNECTION_LOST, "Signaling disconnected.")
    private val offline = CallingError(CallingErrorCode.PROVIDER_FAILURE, "Offline.")

    private fun TestScope.setup(): Pair<CallingRuntime, FakeCallingProvider> {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone())
        val provider = FakeCallingProvider(backgroundScope, connected = false)
        runtime.register(provider)
        return runtime to provider
    }

    private val CallingRuntime.agora get() = connections.value[CallingProvider.AGORA]?.state

    @Test fun nothingConnectsByItselfBeforeTheAppConnects() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app); runCurrent()
        advanceTimeBy(600_000); runCurrent()
        assertTrue(provider.connects.isEmpty())
        assertEquals(0, asked)
    }

    @Test fun aConnectionLostForGoodIsConnectedAgainWithFreshData() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        provider.drop(CallingError(CallingErrorCode.CREDENTIAL_FAILURE, "Token expired.")); runCurrent()
        assertEquals(2, provider.connects.size)
        // Once for the app's connect, once for the SDK's.
        assertEquals(2, asked)
        assertEquals(ConnectionState.CONNECTED, runtime.agora)
    }

    @Test fun withoutTheAppsDataNothingConnects() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        runtime.setConnectRequestProvider(null)
        provider.drop(lost); runCurrent()
        advanceTimeBy(600_000); runCurrent()
        assertEquals(1, provider.connects.size)
        assertEquals(ConnectionState.DISCONNECTED, runtime.agora)
    }

    @Test fun failedAttemptsAreTriedAgainLater() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        provider.connectResult = CommandResult.Rejected(offline)
        provider.drop(lost); runCurrent()
        assertEquals(2, provider.connects.size)
        advanceTimeBy(4_999); runCurrent()
        assertEquals(2, provider.connects.size)
        advanceTimeBy(2); runCurrent()
        assertEquals(3, provider.connects.size)
        provider.connectResult = CommandResult.Accepted
        advanceTimeBy(15_001); runCurrent()
        assertEquals(4, provider.connects.size)
        assertEquals(ConnectionState.CONNECTED, runtime.agora)
        // Once connected, it stops.
        advanceTimeBy(600_000); runCurrent()
        assertEquals(4, provider.connects.size)
    }

    @Test fun noDataFromTheAppStopsRetriesUntilTheAppConnects() = runTest {
        val (runtime, provider) = setup()
        var loggedIn = true
        runtime.setConnectRequestProvider { asked++; if (loggedIn) request() else null }
        runtime.connect(); runCurrent()
        // The user logs out, and then the connection drops: one ask, then nothing more.
        loggedIn = false
        provider.drop(lost); runCurrent()
        advanceTimeBy(600_000); runCurrent()
        assertEquals(2, asked)
        assertEquals(1, provider.connects.size)
        // A call push still asks once.
        runtime.handlePush(push(CallPushAction.RING)); runCurrent()
        assertEquals(3, asked)
        // They log in again and the app connects: a later drop is repaired again.
        loggedIn = true
        runtime.connect(); runCurrent()
        provider.drop(lost); runCurrent()
        assertEquals(3, provider.connects.size)
    }

    @Test fun aProviderThatThrowsIsAskedAgainLater() = runTest {
        val (runtime, provider) = setup()
        var backendDown = false
        runtime.setConnectRequestProvider { if (backendDown) error("backend down") else request() }
        runtime.connect(); runCurrent()
        backendDown = true
        provider.drop(lost); runCurrent()
        assertEquals(1, provider.connects.size)
        backendDown = false
        advanceTimeBy(5_001); runCurrent()
        assertEquals(2, provider.connects.size)
        assertEquals(ConnectionState.CONNECTED, runtime.agora)
    }

    @Test fun aProviderThatNeverAnswersIsAskedAgainLater() = runTest {
        val (runtime, provider) = setup()
        var backendStuck = false
        runtime.setConnectRequestProvider { if (backendStuck) awaitCancellation() else request() }
        runtime.connect(); runCurrent()
        backendStuck = true
        provider.drop(lost); runCurrent()
        advanceTimeBy(CONNECT_DATA_WAIT_MILLIS + 1); runCurrent()
        assertEquals(1, provider.connects.size)
        // The stuck ask counts as a failed attempt: the next one comes after the first retry delay.
        backendStuck = false
        advanceTimeBy(5_001); runCurrent()
        assertEquals(2, provider.connects.size)
        assertEquals(ConnectionState.CONNECTED, runtime.agora)
    }

    @Test fun signedInOnAnotherDeviceIsLeftAlone() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        provider.drop(CallingError(CallingErrorCode.SIGNED_IN_ELSEWHERE, "Signed in on another device.")); runCurrent()
        advanceTimeBy(600_000); runCurrent()
        assertEquals(1, provider.connects.size)
    }

    @Test fun aConfigurationErrorIsNotRetriedButARingPushTriesOnce() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        val refused = CallingError(CallingErrorCode.INVALID_CONFIGURATION, "Agora refused the sign-in (33).")
        provider.drop(refused); runCurrent()
        advanceTimeBy(600_000); runCurrent()
        assertEquals(1, provider.connects.size)
        runtime.handlePush(push(CallPushAction.RING)); runCurrent()
        assertEquals(2, provider.connects.size)
    }

    @Test fun aProviderTheAppDisconnectedIsLeftAloneUntilTheAppConnectsIt() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        runtime.disconnect(CallingProvider.AGORA); runCurrent()
        advanceTimeBy(600_000); runCurrent()
        assertEquals(1, provider.connects.size)
        // The app connects it again; after that, a drop is repaired again.
        runtime.connect(); runCurrent()
        provider.drop(lost); runCurrent()
        assertEquals(3, provider.connects.size)
    }

    private fun push(action: CallPushAction) = CallPush(action, "call-1", CallingProvider.AGORA, expiresAt = Long.MAX_VALUE).toData()

    @Test fun aRingPushConnects() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app); runCurrent()
        runtime.handlePush(push(CallPushAction.RING)); runCurrent()
        assertEquals(1, provider.connects.size)
        assertEquals(ConnectionState.CONNECTED, runtime.agora)
        // Already connected: the next push needs no connect.
        runtime.handlePush(push(CallPushAction.RING)); runCurrent()
        assertEquals(1, provider.connects.size)
    }

    @Test fun aRingPushDuringTheAppsConnectWaitsForItInsteadOfAskingAgain() = runTest {
        val (runtime, provider) = setup()
        val fetched = CompletableDeferred<Unit>()
        var calls = 0
        runtime.setConnectRequestProvider { calls++; fetched.await(); request() }
        // A push started the app, and the app connects at startup.
        val connecting = async { runtime.connect() }; runCurrent()
        runtime.handlePush(push(CallPushAction.RING)); runCurrent()
        assertEquals(1, calls)
        fetched.complete(Unit); runCurrent()
        assertIs<ConnectResult.Applied>(connecting.await())
        assertEquals(1, calls)
        assertEquals(1, provider.connects.size)
        assertEquals(ConnectionState.CONNECTED, runtime.agora)
    }

    @Test fun aRingPushStillConnectsWhenTheAppsConnectFails() = runTest {
        val (runtime, provider) = setup()
        val fetched = CompletableDeferred<Unit>()
        var calls = 0
        runtime.setConnectRequestProvider { if (++calls == 1) { fetched.await(); throw IllegalStateException("Backend down.") } else request() }
        val connecting = async { runtime.connect() }; runCurrent()
        runtime.handlePush(push(CallPushAction.RING)); runCurrent()
        fetched.complete(Unit); runCurrent()
        assertIs<ConnectResult.NoData>(connecting.await())
        assertEquals(2, calls)
        assertEquals(1, provider.connects.size)
        assertEquals(ConnectionState.CONNECTED, runtime.agora)
    }

    @Test fun aRingPushWithNoConnectRequestProviderIsReported() = runTest {
        val log = com.lokalapps.sdk.core.testkit.RecordingLogger().also { com.lokalapps.sdk.core.logging.Log.setLogger(it) }
        try {
            val (runtime, provider) = setup()
            runtime.handlePush(push(CallPushAction.RING)); runCurrent()
            assertTrue(provider.connects.isEmpty())
            val report = log.entries.single { it.level == com.lokalapps.sdk.core.testkit.RecordingLogger.Level.NON_FATAL }
            assertEquals("no_connect_request_provider", report.extras["event"])
            assertEquals("a call push arrived", report.extras["why"])
        } finally {
            com.lokalapps.sdk.core.logging.Log.setLogger(null)
        }
    }

    @Test fun providersThisSdkDoesNotKnowAreSkippedAndReported() = runTest {
        val log = com.lokalapps.sdk.core.testkit.RecordingLogger().also { com.lokalapps.sdk.core.logging.Log.setLogger(it) }
        try {
            val (runtime, provider) = setup()
            runtime.setConnectRequestProvider { request().copy(unknownProviders = listOf("newcomer")) }
            assertIs<ConnectResult.Applied>(runtime.connect()); runCurrent()
            assertEquals(1, provider.connects.size)
            val report = log.entries.single { it.level == com.lokalapps.sdk.core.testkit.RecordingLogger.Level.NON_FATAL }
            assertEquals("unknown_provider_in_connect_data", report.extras["event"])
            assertEquals("newcomer", report.extras["providers"])
        } finally {
            com.lokalapps.sdk.core.logging.Log.setLogger(null)
        }
    }

    @Test fun aRingPushThatCanNotConnectIsTriedAgainLater() = runTest {
        val (runtime, provider) = setup()
        provider.connectResult = CommandResult.Rejected(offline)
        runtime.setConnectRequestProvider(app); runCurrent()
        runtime.handlePush(push(CallPushAction.RING)); runCurrent()
        assertEquals(1, provider.connects.size)
        provider.connectResult = CommandResult.Accepted
        advanceTimeBy(5_001); runCurrent()
        assertEquals(2, provider.connects.size)
        assertEquals(ConnectionState.CONNECTED, runtime.agora)
    }

    @Test fun aRingPushCutsARetryDelayShort() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        provider.connectResult = CommandResult.Rejected(offline)
        provider.drop(lost); runCurrent()
        assertEquals(2, provider.connects.size)
        provider.connectResult = CommandResult.Accepted
        runtime.handlePush(push(CallPushAction.RING)); runCurrent()
        assertEquals(3, provider.connects.size)
        assertEquals(ConnectionState.CONNECTED, runtime.agora)
    }

    @Test fun aCancelPushOrAProviderTheAppDisconnectedIsNotConnected() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app); runCurrent()
        runtime.handlePush(push(CallPushAction.CANCEL)); runCurrent()
        assertTrue(provider.connects.isEmpty())
        runtime.connect(); runCurrent()
        runtime.disconnect(CallingProvider.AGORA); runCurrent()
        runtime.handlePush(push(CallPushAction.RING)); runCurrent()
        assertEquals(1, provider.connects.size)
    }

    @Test fun aRingPushDoesNotSignOutAnotherDevice() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        provider.drop(CallingError(CallingErrorCode.SIGNED_IN_ELSEWHERE, "Signed in on another device.")); runCurrent()
        runtime.handlePush(push(CallPushAction.RING)); runCurrent()
        assertEquals(1, provider.connects.size)
    }

    // The app's data can take a while to come (a backend fetch). Meanwhile the app may change its mind.

    @Test fun aDisconnectWhileTheAppFetchesDataIsNotUndone() = runTest {
        val (runtime, provider) = setup()
        val fetched = CompletableDeferred<Unit>()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        runtime.setConnectRequestProvider { fetched.await(); request() }
        provider.drop(lost); runCurrent()
        // The user logs out while the SDK waits for the app's data.
        runtime.disconnect(CallingProvider.AGORA); runCurrent()
        fetched.complete(Unit); runCurrent()
        advanceTimeBy(600_000); runCurrent()
        assertEquals(1, provider.connects.size)
    }

    @Test fun dataFetchedBeforeTheAppSwitchedUsersIsDropped() = runTest {
        val (runtime, provider) = setup()
        val fetched = CompletableDeferred<Unit>()
        var user = "expert"
        var gate: CompletableDeferred<Unit>? = null
        runtime.setConnectRequestProvider { val asked = user; gate?.await(); request(asked) }
        runtime.connect(); runCurrent()
        gate = fetched
        provider.drop(lost); runCurrent()
        // The expert logs out and a customer logs in before the expert's data arrives.
        runtime.disconnect(CallingProvider.AGORA); runCurrent()
        user = "customer"; gate = null
        runtime.connect(); runCurrent()
        fetched.complete(Unit); runCurrent()
        advanceTimeBy(600_000); runCurrent()
        assertEquals(listOf("expert", "customer"), provider.users)
        assertEquals(ConnectionState.CONNECTED, runtime.agora)
    }

    @Test fun dataFromARemovedOrReplacedSourceIsDropped() = runTest {
        val (runtime, provider) = setup()
        val fetched = CompletableDeferred<Unit>()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        runtime.setConnectRequestProvider { fetched.await(); request("old") }
        provider.drop(lost); runCurrent()
        runtime.setConnectRequestProvider(null); runCurrent()
        fetched.complete(Unit); runCurrent()
        assertEquals(1, provider.connects.size)

        val again = CompletableDeferred<Unit>()
        runtime.setConnectRequestProvider { again.await(); request("old") }; runCurrent()
        runtime.setConnectRequestProvider { request("new") }; runCurrent()
        again.complete(Unit); runCurrent()
        // The replaced source's data is dropped; the next retry asks the new one.
        assertEquals(1, provider.connects.size)
        advanceTimeBy(5_001); runCurrent()
        assertEquals(listOf("expert", "new"), provider.users)
    }

    @Test fun aDisconnectWhileARingPushFetchesDataIsNotUndone() = runTest {
        val (runtime, provider) = setup()
        val fetched = CompletableDeferred<Unit>()
        runtime.setConnectRequestProvider { fetched.await(); request() }; runCurrent()
        runtime.handlePush(push(CallPushAction.RING)); runCurrent()
        runtime.disconnect(CallingProvider.AGORA); runCurrent()
        fetched.complete(Unit); runCurrent()
        advanceTimeBy(600_000); runCurrent()
        assertTrue(provider.connects.isEmpty())
    }

    @Test fun afterShutdownTheAppsNextConnectTurnsItBackOn() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        runtime.shutdown(); runCurrent()
        // The app uses the SDK again.
        runtime.connect(); runCurrent()
        assertEquals(2, provider.connects.size)
        // A drop is repaired again.
        provider.connectResult = CommandResult.Rejected(offline)
        provider.drop(lost); runCurrent()
        assertEquals(3, provider.connects.size)
        // And a call push connects at once instead of waiting out the retry delay.
        provider.connectResult = CommandResult.Accepted
        runtime.handlePush(push(CallPushAction.RING)); runCurrent()
        assertEquals(4, provider.connects.size)
        assertEquals(ConnectionState.CONNECTED, runtime.agora)
    }

    @Test fun shutdownStopsIt() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        provider.connectResult = CommandResult.Rejected(offline)
        provider.drop(lost); runCurrent()
        runtime.shutdown(); runCurrent()
        advanceTimeBy(600_000); runCurrent()
        assertEquals(2, provider.connects.size)
    }

    // The SDK's own connects apply the latest data whole, as the app's do.

    @Test fun aDropIsNotRepairedOnceTheDataNoLongerListsTheProvider() = runTest {
        val (runtime, provider) = setup()
        var listed = true
        runtime.setConnectRequestProvider { if (listed) request() else ConnectRequest(emptyList()) }
        runtime.connect(); runCurrent()
        listed = false
        provider.drop(lost); runCurrent()
        advanceTimeBy(600_000); runCurrent()
        assertEquals(1, provider.connects.size)
        assertEquals(ConnectionState.DISCONNECTED, runtime.agora)
    }

    @Test fun aRingPushForAProviderTheDataDoesNotListConnectsNothing() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider { ConnectRequest(emptyList()) }; runCurrent()
        runtime.handlePush(push(CallPushAction.RING)); runCurrent()
        advanceTimeBy(600_000); runCurrent()
        assertTrue(provider.connects.isEmpty())
    }

    // A call made while the provider isn't connected waits for it, instead of failing at once.

    private val callRequest = CallRequest("backend-call", CallingProvider.AGORA, buildJsonObject { put("peer", "1002") })

    @Test fun aCallWaitsWhileTheProviderReconnects() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        provider.reconnecting(); runCurrent()
        val call = runtime.call(callRequest)
        advanceTimeBy(2_000); runCurrent()
        assertEquals(CallPhase.PREPARING, assertIs<CallStatus.Ongoing>(call.state.value.status).phase)
        // The app sees it while it waits.
        assertSame(call, runtime.currentCall.value)
        assertTrue(provider.started.isEmpty())
        provider.reconnected(); runCurrent()
        assertEquals(1, provider.started.size)
        assertIs<CallStatus.Ongoing>(call.state.value.status)
    }

    @Test fun aCallConnectsADroppedProviderAtOnce() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        provider.connectResult = CommandResult.Rejected(offline)
        provider.drop(lost); runCurrent()
        assertEquals(2, provider.connects.size)
        provider.connectResult = CommandResult.Accepted
        // Without waiting out the 5 s retry delay.
        val call = runtime.call(callRequest); runCurrent()
        assertEquals(3, provider.connects.size)
        assertEquals(1, provider.started.size)
        assertIs<CallStatus.Ongoing>(call.state.value.status)
    }

    @Test fun aCallFailsWhenTheProviderDoesNotConnectInTime() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        provider.reconnecting(); runCurrent()
        val call = runtime.call(callRequest)
        advanceTimeBy(14_999); runCurrent()
        assertIs<CallStatus.Ongoing>(call.state.value.status)
        advanceTimeBy(2); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_UNAVAILABLE, assertIs<CallStatus.Failed>(call.state.value.status).error.code)
        provider.reconnected(); runCurrent()
        assertTrue(provider.started.isEmpty())
    }

    @Test fun aCallStopsWaitingOnceTheAppGivesNoData() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        val answer = CompletableDeferred<Unit>()
        runtime.setConnectRequestProvider { answer.await(); null }
        provider.drop(lost); runCurrent()
        val call = runtime.call(callRequest); runCurrent()
        assertIs<CallStatus.Ongoing>(call.state.value.status)
        // The user logged out on the backend: there's nothing to connect with, so the call fails at once.
        answer.complete(Unit); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_UNAVAILABLE, assertIs<CallStatus.Failed>(call.state.value.status).error.code)
        assertEquals(0L, currentTime)
    }

    @Test fun aCallStopsWaitingOnceTheDataNoLongerListsTheProvider() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        val answer = CompletableDeferred<Unit>()
        runtime.setConnectRequestProvider { answer.await(); ConnectRequest(emptyList()) }
        provider.drop(lost); runCurrent()
        val call = runtime.call(callRequest); runCurrent()
        answer.complete(Unit); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_UNAVAILABLE, assertIs<CallStatus.Failed>(call.state.value.status).error.code)
        assertEquals(0L, currentTime)
    }

    @Test fun aCallKeepsWaitingWhenTheBackendFailsAndConnectsOnTheRetry() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        var calls = 0
        runtime.setConnectRequestProvider { if (++calls <= 2) throw IllegalStateException("Backend down.") else request() }
        provider.drop(lost); runCurrent()
        val call = runtime.call(callRequest); runCurrent()
        assertEquals(2, calls)
        assertIs<CallStatus.Ongoing>(call.state.value.status)
        // The retry 5 s later is inside the call's 15 s wait.
        advanceTimeBy(5_001); runCurrent()
        assertEquals(1, provider.started.size)
        assertIs<CallStatus.Ongoing>(call.state.value.status)
    }

    @Test fun aCallDoesNotWaitForAProviderTheAppDisconnected() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        runtime.disconnect(CallingProvider.AGORA); runCurrent()
        val call = runtime.call(callRequest); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_UNAVAILABLE, assertIs<CallStatus.Failed>(call.state.value.status).error.code)
        assertEquals(1, provider.connects.size)
    }

    // A call made before any connect: the app forgot to connect, so the SDK connects for the call, as for a call push.

    @Test fun aCallMadeBeforeAnyConnectConnectsFirst() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app); runCurrent()
        val call = runtime.call(callRequest); runCurrent()
        assertEquals(1, asked)
        assertEquals(1, provider.connects.size)
        assertEquals(ConnectionState.CONNECTED, runtime.agora)
        assertEquals(1, provider.started.size)
        assertIs<CallStatus.Ongoing>(call.state.value.status)
    }

    @Test fun aCallMadeBeforeAnyConnectWaitsForTheAppsData() = runTest {
        val (runtime, provider) = setup()
        val answer = CompletableDeferred<Unit>()
        runtime.setConnectRequestProvider { answer.await(); request() }; runCurrent()
        val call = runtime.call(callRequest)
        advanceTimeBy(2_000); runCurrent()
        assertEquals(CallPhase.PREPARING, assertIs<CallStatus.Ongoing>(call.state.value.status).phase)
        assertTrue(provider.started.isEmpty())
        answer.complete(Unit); runCurrent()
        assertEquals(1, provider.started.size)
        assertIs<CallStatus.Ongoing>(call.state.value.status)
    }

    @Test fun aCallMadeDuringTheAppsFirstConnectWaitsForItInsteadOfAskingAgain() = runTest {
        val (runtime, provider) = setup()
        val answer = CompletableDeferred<Unit>()
        runtime.setConnectRequestProvider { asked++; answer.await(); request() }
        val connecting = async { runtime.connect() }; runCurrent()
        val call = runtime.call(callRequest); runCurrent()
        assertEquals(CallPhase.PREPARING, assertIs<CallStatus.Ongoing>(call.state.value.status).phase)
        answer.complete(Unit); runCurrent()
        connecting.await()
        assertEquals(1, asked)
        assertEquals(1, provider.connects.size)
        assertEquals(1, provider.started.size)
        assertIs<CallStatus.Ongoing>(call.state.value.status)
    }

    @Test fun aCallMadeBeforeAnyConnectFailsAtOnceWhenTheBackendFails() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider { asked++; throw IllegalStateException("Backend down.") }; runCurrent()
        val call = runtime.call(callRequest); runCurrent()
        // No data lists the provider, so nothing tries again: the call doesn't wait out its 15 s.
        assertEquals(CallingErrorCode.PROVIDER_UNAVAILABLE, assertIs<CallStatus.Failed>(call.state.value.status).error.code)
        assertEquals(0L, currentTime)
        assertEquals(1, asked)
        assertTrue(provider.connects.isEmpty())
    }

    @Test fun aCallMadeBeforeAnyConnectFailsAtOnceWithoutAConnectRequestProvider() = runTest {
        val (runtime, provider) = setup()
        val call = runtime.call(callRequest); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_UNAVAILABLE, assertIs<CallStatus.Failed>(call.state.value.status).error.code)
        assertTrue(provider.connects.isEmpty())
        assertEquals(0L, currentTime)
    }

    @Test fun aCallMadeBeforeAnyConnectFailsAtOnceWhenTheAppGivesNoData() = runTest {
        val (runtime, provider) = setup()
        // The user is logged out: there's nobody to connect.
        runtime.setConnectRequestProvider { null }; runCurrent()
        val call = runtime.call(callRequest); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_UNAVAILABLE, assertIs<CallStatus.Failed>(call.state.value.status).error.code)
        assertTrue(provider.connects.isEmpty())
        assertEquals(0L, currentTime)
    }

    @Test fun aCallMadeBeforeAnyConnectFailsAtOnceWhenTheDataDoesNotListItsProvider() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider { ConnectRequest(emptyList()) }; runCurrent()
        val call = runtime.call(callRequest); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_UNAVAILABLE, assertIs<CallStatus.Failed>(call.state.value.status).error.code)
        assertTrue(provider.connects.isEmpty())
        assertEquals(0L, currentTime)
    }

    // A call to a provider the latest connect data doesn't list: the app is asked for fresh data, once.

    @Test fun aCallToAProviderTheDataDoesNotListAsksForFreshDataAndConnects() = runTest {
        val (runtime, provider) = setup()
        var listed = false
        runtime.setConnectRequestProvider { asked++; if (listed) request() else ConnectRequest(emptyList()) }
        runtime.connect(); runCurrent()
        assertTrue(provider.connects.isEmpty())
        // The backend lists it by now, and its call data names it.
        listed = true
        val call = runtime.call(callRequest); runCurrent()
        assertEquals(2, asked)
        assertEquals(1, provider.connects.size)
        assertEquals(1, provider.started.size)
        assertIs<CallStatus.Ongoing>(call.state.value.status)
    }

    @Test fun aCallToAProviderTheDataDoesNotListWaitsForTheFreshData() = runTest {
        val (runtime, provider) = setup()
        val answer = CompletableDeferred<Unit>()
        var fresh = false
        runtime.setConnectRequestProvider { if (fresh) { answer.await(); request() } else ConnectRequest(emptyList()) }
        runtime.connect(); runCurrent()
        fresh = true
        val call = runtime.call(callRequest)
        advanceTimeBy(2_000); runCurrent()
        assertEquals(CallPhase.PREPARING, assertIs<CallStatus.Ongoing>(call.state.value.status).phase)
        assertTrue(provider.started.isEmpty())
        answer.complete(Unit); runCurrent()
        assertEquals(1, provider.started.size)
        assertIs<CallStatus.Ongoing>(call.state.value.status)
    }

    @Test fun aCallFailsAtOnceWhenTheFreshDataDoesNotListItsProviderEither() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider { asked++; ConnectRequest(emptyList()) }
        runtime.connect(); runCurrent()
        val call = runtime.call(callRequest); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_UNAVAILABLE, assertIs<CallStatus.Failed>(call.state.value.status).error.code)
        // Asked once more for the call, and no more after that.
        assertEquals(2, asked)
        advanceTimeBy(600_000); runCurrent()
        assertEquals(2, asked)
        assertTrue(provider.connects.isEmpty())
    }

    @Test fun aCallToAProviderTheDataDoesNotListFailsAtOnceWhenTheBackendFails() = runTest {
        val (runtime, provider) = setup()
        var down = false
        runtime.setConnectRequestProvider { asked++; if (down) throw IllegalStateException("Backend down.") else ConnectRequest(emptyList()) }
        runtime.connect(); runCurrent()
        down = true
        val call = runtime.call(callRequest); runCurrent()
        // Nothing lists the provider, so nothing tries again: the call doesn't wait out its 15 s.
        assertEquals(CallingErrorCode.PROVIDER_UNAVAILABLE, assertIs<CallStatus.Failed>(call.state.value.status).error.code)
        assertEquals(0L, currentTime)
        assertEquals(2, asked)
        assertTrue(provider.connects.isEmpty())
    }

    @Test fun aCallMadeAfterShutdownDoesNotConnect() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app); runCurrent()
        runtime.shutdown(); runCurrent()
        val call = runtime.call(callRequest); runCurrent()
        assertIs<CallStatus.Failed>(call.state.value.status)
        assertTrue(provider.connects.isEmpty())
        assertEquals(0, asked)
    }

    @Test fun hangingUpWhileWaitingEndsTheCall() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app)
        runtime.connect(); runCurrent()
        provider.reconnecting(); runCurrent()
        val call = runtime.call(callRequest); runCurrent()
        call.hangup(); runCurrent()
        assertFalse(call.state.value.status is CallStatus.Ongoing)
        provider.reconnected(); runCurrent()
        assertTrue(provider.started.isEmpty())
    }

    @Test fun theConnectRequestProviderIsToldWhichProvidersThisAppIncludes() = runTest {
        val (runtime, provider) = setup()
        val told = mutableListOf<ConfigurableProviders>()
        runtime.setConnectRequestProvider { told += it; request() }
        runtime.connect(); runCurrent()
        provider.drop(lost); runCurrent()
        // The app's connect, then the SDK's own.
        assertEquals(2, told.size)
        assertTrue(told.all { it.providers.map { p -> p.provider } == listOf(CallingProvider.AGORA) })
    }

    // The app's own connect: data still coming when the app logs out is dropped, so the logout isn't undone.

    @Test fun theAppsConnectDataComingWhenItShutsDownIsDropped() = runTest {
        val (runtime, provider) = setup()
        val fetched = CompletableDeferred<Unit>()
        runtime.setConnectRequestProvider { fetched.await(); request() }
        val result = async { runtime.connect() }; runCurrent()
        // The user logs out while the backend is still answering.
        runtime.shutdown(); runCurrent()
        fetched.complete(Unit); runCurrent()
        assertIs<ConnectResult.NoData>(result.await())
        assertTrue(provider.connects.isEmpty())
        advanceTimeBy(600_000); runCurrent()
        assertTrue(provider.connects.isEmpty())
    }

    @Test fun theAppsConnectDataComingWhenItDisconnectsIsDropped() = runTest {
        val (runtime, provider) = setup()
        val fetched = CompletableDeferred<Unit>()
        runtime.setConnectRequestProvider { fetched.await(); request() }
        val result = async { runtime.connect() }; runCurrent()
        runtime.disconnect(CallingProvider.AGORA); runCurrent()
        fetched.complete(Unit); runCurrent()
        assertIs<ConnectResult.NoData>(result.await())
        assertTrue(provider.connects.isEmpty())
    }

    @Test fun twoOverlappingConnectsBothApplyNewestLast() = runTest {
        val (runtime, provider) = setup()
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        var calls = 0
        runtime.setConnectRequestProvider { if (++calls == 1) { first.await(); request("old") } else { second.await(); request("new") } }
        val older = async { runtime.connect() }; runCurrent()
        val newer = async { runtime.connect() }; runCurrent()
        first.complete(Unit); runCurrent()
        second.complete(Unit); runCurrent()
        assertIs<ConnectResult.Applied>(older.await())
        assertIs<ConnectResult.Applied>(newer.await())
        assertEquals(listOf("old", "new"), provider.users)
    }

    @Test fun aConnectAfterTheShutdownStillApplies() = runTest {
        val (runtime, provider) = setup()
        runtime.setConnectRequestProvider(app)
        runtime.shutdown(); runCurrent()
        assertIs<ConnectResult.Applied>(runtime.connect())
        assertEquals(1, provider.connects.size)
    }

    // The SDK's own scope runs a new coroutine at once, up to its first wait (Dispatchers.Main.immediate). So does this one.
    @Test fun aCallsAskIsOverWhenTheBackendFailsBeforeTheAttemptEverWaits() = runTest {
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val connections = MutableStateFlow(emptyMap<CallingProvider, ProviderConnection>())
        val autoConnect = AutoConnect(scope, connections, apply = {}, configurable = { ConfigurableProviders("test", emptyList()) })
        autoConnect.setProvider { throw IllegalStateException("Backend down.") }
        assertTrue(autoConnect.connectForCall(CallingProvider.AGORA))
        // The attempt already failed, and no data lists the provider: the call must not wait for it.
        assertFalse(autoConnect.mayConnect(CallingProvider.AGORA))
    }

    private fun TestScope.autoConnect(
        connections: MutableStateFlow<Map<CallingProvider, ProviderConnection>> = MutableStateFlow(emptyMap()),
        appConnects: MutableStateFlow<Int> = MutableStateFlow(0),
    ): AutoConnect {
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        return AutoConnect(scope, connections, apply = {}, configurable = { ConfigurableProviders("test", emptyList()) }, appConnects = appConnects)
    }

    @Test fun aSecondCallKeepsWaitingWhileTheFirstCallsAskIsStillOut() = runTest {
        val autoConnect = autoConnect()
        autoConnect.setProvider { awaitCancellation() }
        assertTrue(autoConnect.connectForCall(CallingProvider.AGORA))
        assertTrue(autoConnect.connectForCall(CallingProvider.AGORA))
        // The second call's attempt replaced the first, and is still asking.
        assertTrue(autoConnect.mayConnect(CallingProvider.AGORA))
    }

    @Test fun aCallToAClosedProviderTheDataDoesNotListAsksForFreshData() = runTest {
        // After a shutdown, and a connect whose data doesn't list the provider.
        val autoConnect = autoConnect(MutableStateFlow(mapOf(CallingProvider.AGORA to ProviderConnection(ConnectionState.CLOSED))))
        autoConnect.setProvider { asked++; request() }
        autoConnect.listed(emptySet())
        autoConnect.connectForCall(CallingProvider.AGORA)
        assertEquals(1, asked)
    }

    @Test fun aCallDoesNotConnectAgainWhenTheAppsConnectEndedWithAFailureThatTryingAgainCannotFix() = runTest {
        val connections = MutableStateFlow(mapOf(CallingProvider.AGORA to ProviderConnection(ConnectionState.DISCONNECTED)))
        val appConnects = MutableStateFlow(1)
        val autoConnect = autoConnect(connections, appConnects)
        autoConnect.setProvider { asked++; request() }
        assertTrue(autoConnect.connectForCall(CallingProvider.AGORA))
        val refused = CallingError(CallingErrorCode.INVALID_CONFIGURATION, "Agora refused the sign-in (33).")
        connections.value = mapOf(CallingProvider.AGORA to ProviderConnection(ConnectionState.DISCONNECTED, refused))
        appConnects.value = 0
        assertEquals(0, asked)
        assertFalse(autoConnect.mayConnect(CallingProvider.AGORA))
    }

    @Test fun aRingPushThatWaitedForTheAppsConnectStillTriesOnceAfterAConfigurationError() = runTest {
        val connections = MutableStateFlow(mapOf(CallingProvider.AGORA to ProviderConnection(ConnectionState.DISCONNECTED)))
        val appConnects = MutableStateFlow(1)
        val autoConnect = autoConnect(connections, appConnects)
        autoConnect.setProvider { asked++; request() }
        autoConnect.wake(CallingProvider.AGORA)
        val refused = CallingError(CallingErrorCode.INVALID_CONFIGURATION, "Agora refused the sign-in (33).")
        connections.value = mapOf(CallingProvider.AGORA to ProviderConnection(ConnectionState.DISCONNECTED, refused))
        appConnects.value = 0
        assertEquals(1, asked)
    }

    @Test fun aRingPushThatWaitedForTheAppsConnectCannotRingWhenItEndedSignedInElsewhere() = runTest {
        val connections = MutableStateFlow(mapOf(CallingProvider.AGORA to ProviderConnection(ConnectionState.DISCONNECTED)))
        val appConnects = MutableStateFlow(1)
        val autoConnect = autoConnect(connections, appConnects)
        autoConnect.setProvider { asked++; request() }
        val cantRing = mutableListOf<String>()
        autoConnect.wake(CallingProvider.AGORA) { cantRing += it }
        val elsewhere = CallingError(CallingErrorCode.SIGNED_IN_ELSEWHERE, "Signed in on another device.")
        connections.value = mapOf(CallingProvider.AGORA to ProviderConnection(ConnectionState.DISCONNECTED, elsewhere))
        appConnects.value = 0
        // Connecting would sign the other device out, so it isn't tried, and the push is told why it can't ring.
        assertEquals(0, asked)
        assertEquals(listOf("agora is signed in on another device"), cantRing)
    }
}
