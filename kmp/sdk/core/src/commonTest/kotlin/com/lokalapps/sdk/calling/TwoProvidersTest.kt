package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.summaries.MemorySummaryFiles
import com.lokalapps.sdk.calling.internal.ringing.IncomingCallAlerts
import com.lokalapps.sdk.calling.internal.runtime.*

import com.lokalapps.sdk.calling.testkit.FakeCallingProvider
import com.lokalapps.sdk.calling.testkit.TwoFakeProviders
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

/**
 * Agora and Stream logged in at once. A call belongs to one provider for its whole life, there is one call at a
 * time across both, and core never moves a call to the other provider: the backend picks the provider per call.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TwoProvidersTest : CallingRuntimeTestBase() {
    private val now = 1_000_000L
    private val loginData = buildJsonObject { put("user_id", "1001") }
    private val both = ConnectRequest(listOf(ProviderConnect(CallingProvider.AGORA, loginData), ProviderConnect(CallingProvider.STREAM, loginData)))
    private val refusedToken = CallingError(CallingErrorCode.CREDENTIAL_FAILURE, "The token was refused.")

    private fun callOn(provider: CallingProvider, callId: String = "call-${provider.code}") = CallRequest(callId, provider, payload)
    private fun ringPush(provider: CallingProvider, callId: String) =
        CallPush(CallPushAction.RING, callId, provider, expiresAt = now + 30_000)

    /** Records what the platform is told, as iOS's CallKit would be. */
    private class Alerts : IncomingCallAlerts {
        val heard = mutableListOf<String>()
        override fun ringing(call: CallHandle) { heard += "ringing ${call.callId}" }
        override fun ringPushed(push: CallPush, expired: Boolean) { heard += "ring push ${push.callId}" }
        override fun notRinging(callId: String) { heard += "not ringing $callId" }
        override fun cancelPushed(callId: String, reason: CallEndReason, provider: CallingProvider) { heard += "cancel push $callId over ${provider.code}" }
        override fun pushNotOwned(push: CallPush) { heard += "push not owned ${push.callId} over ${push.provider.code}" }
    }

    private class Two internal constructor(
        internal val runtime: CallingRuntime, val agora: FakeCallingProvider, val stream: FakeCallingProvider,
        val events: MutableList<CallingEvent>, val alerts: Alerts, val phone: FakePhoneCalls,
    ) {
        val rings get() = events.filterIsInstance<CallingEvent.IncomingCall>().map { it.callId }
    }

    private fun TestScope.two(connected: Boolean = true): Two {
        val alerts = Alerts()
        val phone = FakePhoneCalls()
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone(), phone, RecordingAudioLog(), incomingAlerts = { alerts },
            backgroundAudio = { null }, wallMillis = { now }, elapsedMillis = { testScheduler.currentTime })
        val fakes = TwoFakeProviders(backgroundScope, connected)
        val events = mutableListOf<CallingEvent>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { runtime.events.collect { events += it } }
        fakes.all.forEach { runtime.register(it) }
        return Two(runtime, fakes.agora, fakes.stream, events, alerts, phone)
    }

    private fun Two.state(provider: CallingProvider) = runtime.connections.value.getValue(provider).state
    private val Two.currentProvider get() = runtime.currentCall.value?.context?.call?.provider

    /** An outgoing call on Agora that the other phone answered. */
    private fun TestScope.inCallOnAgora(t: Two): CallHandle {
        val call = t.runtime.call(callOn(CallingProvider.AGORA)); runCurrent()
        t.agora.last().move(CallPhase.IN_CALL); runCurrent()
        assertEquals(CallPhase.IN_CALL, call.phase)
        return call
    }

    // Login.

    @Test fun bothProvidersConnectAtOnce() = runTest {
        val t = two(connected = false)
        val result = t.runtime.connectWith(both); runCurrent()
        assertEquals(ConnectResult.Applied(mapOf(CallingProvider.AGORA to ProviderOutcome.Online, CallingProvider.STREAM to ProviderOutcome.Online)), result)
        assertEquals(ConnectionState.CONNECTED, t.state(CallingProvider.AGORA))
        assertEquals(ConnectionState.CONNECTED, t.state(CallingProvider.STREAM))
    }

    @Test fun oneConnectsAndTheOtherFailsAndTheGoodOneTakesCalls() = runTest {
        val t = two(connected = false)
        t.stream.connectResult = CommandResult.Rejected(CallingError(CallingErrorCode.PROVIDER_FAILURE, "Stream is down."))
        val result = assertIs<ConnectResult.Applied>(t.runtime.connectWith(both)); runCurrent()
        assertEquals(ProviderOutcome.Online, result.providers[CallingProvider.AGORA])
        assertIs<ProviderOutcome.Failed>(result.providers[CallingProvider.STREAM])
        assertEquals(ConnectionState.CONNECTED, t.state(CallingProvider.AGORA))
        assertEquals(ConnectionState.DISCONNECTED, t.state(CallingProvider.STREAM))
        val call = t.runtime.call(callOn(CallingProvider.AGORA)); runCurrent()
        assertEquals(CallPhase.OUTGOING, call.phase)
    }

    @Test fun oneDropsWhileTheOtherStaysAndOnlyTheDroppedOneComesBack() = runTest {
        val t = two(connected = false)
        t.runtime.connectWith(both); runCurrent()
        t.stream.drop(CallingError(CallingErrorCode.CONNECTION_LOST, "Lost.")); runCurrent()
        assertEquals(ConnectionState.CONNECTED, t.state(CallingProvider.STREAM))
        // Agora was handed the same data again and stayed online.
        assertEquals(ConnectionState.CONNECTED, t.state(CallingProvider.AGORA))
        assertEquals(loginData, t.agora.connectedWith)
    }

    @Test fun aRefusedTokenOnOneIsTriedAgainWhileTheOtherTakesCalls() = runTest {
        val t = two(connected = false)
        t.stream.connectResult = CommandResult.Rejected(refusedToken)
        val result = assertIs<ConnectResult.Applied>(t.runtime.connectWith(both)); runCurrent()
        assertEquals(ProviderOutcome.Failed(refusedToken), result.providers[CallingProvider.STREAM])
        assertEquals(refusedToken, t.runtime.connections.value.getValue(CallingProvider.STREAM).error)
        // Agora works meanwhile.
        val call = t.runtime.call(callOn(CallingProvider.AGORA)); runCurrent()
        assertEquals(CallPhase.OUTGOING, call.phase)
        // The backend's next data brings a good token.
        t.stream.connectResult = CommandResult.Accepted
        advanceTimeBy(AutoConnect.RETRY_DELAYS.first() + 1); runCurrent()
        assertEquals(ConnectionState.CONNECTED, t.state(CallingProvider.STREAM))
        assertIs<CallStatus.Ongoing>(call.status)
    }

    @Test fun theSdksOwnRetryForOneLeavesTheConnectedOneAlone() = runTest {
        val t = two(connected = false)
        t.stream.connectResult = CommandResult.Rejected(refusedToken)
        t.runtime.connectWith(both); runCurrent()
        assertEquals(1, t.agora.connects.size)
        // Two retries for Stream. Agora is connected, so neither gives it data again: a provider that logs in
        // again for new data would drop its connection each time.
        advanceTimeBy(AutoConnect.RETRY_DELAYS[0] + 1); runCurrent()
        advanceTimeBy(AutoConnect.RETRY_DELAYS[1] + 1); runCurrent()
        assertTrue(t.stream.connects.size >= 3)
        assertEquals(1, t.agora.connects.size)
        assertEquals(ConnectionState.CONNECTED, t.state(CallingProvider.AGORA))
    }

    @Test fun aRetryForOneDuringACallOnTheOtherLeavesNothingToApplyAfterTheCall() = runTest {
        val t = two(connected = false)
        t.stream.connectResult = CommandResult.Rejected(refusedToken)
        t.runtime.connectWith(both); runCurrent()
        val call = t.runtime.call(callOn(CallingProvider.AGORA)); runCurrent()
        t.agora.last().move(CallPhase.IN_CALL); runCurrent()
        advanceTimeBy(AutoConnect.RETRY_DELAYS[0] + 1); runCurrent()
        call.hangup(); runCurrent()
        // Nothing waited for the call's end: Agora is not connected again while the call is still leaving.
        assertEquals(1, t.agora.connects.size)
        assertEquals(ConnectionState.CONNECTED, t.state(CallingProvider.AGORA))
    }

    @Test fun aProviderListedAgainDuringItsCallIsNotDisconnectedAfterIt() = runTest {
        val t = two(connected = false)
        t.stream.connectResult = CommandResult.Rejected(refusedToken)
        t.runtime.connectWith(both); runCurrent()
        val call = inCallOnAgora(t)
        // One retry's data leaves Agora out, so its disconnect waits for the call. The next lists it again.
        t.runtime.setConnectRequestProvider { ConnectRequest(listOf(ProviderConnect(CallingProvider.STREAM, loginData))) }
        advanceTimeBy(AutoConnect.RETRY_DELAYS[0] + 1); runCurrent()
        t.runtime.setConnectRequestProvider { both }
        advanceTimeBy(AutoConnect.RETRY_DELAYS[1] + 1); runCurrent()
        call.hangup(); runCurrent()
        assertEquals(ConnectionState.CONNECTED, t.state(CallingProvider.AGORA))
    }

    @Test fun theAppsOwnConnectStillGivesAConnectedProviderItsNewData() = runTest {
        val t = two()
        val before = t.agora.connects.size
        t.runtime.connectWith(both); runCurrent()
        assertEquals(before + 1, t.agora.connects.size)
    }

    @Test fun disconnectingOneLeavesACallOnTheOtherAlone() = runTest {
        val t = two()
        val call = inCallOnAgora(t)
        assertEquals(CommandResult.Accepted, t.runtime.disconnect(CallingProvider.STREAM)); runCurrent()
        assertEquals(ConnectionState.DISCONNECTED, t.state(CallingProvider.STREAM))
        assertEquals(ConnectionState.CONNECTED, t.state(CallingProvider.AGORA))
        assertEquals(CallPhase.IN_CALL, call.phase)
    }

    // Making a call.

    @Test fun aCallOnAProviderThatIsNotConnectedFailsAndNeverMovesToTheOther() = runTest {
        val t = two(connected = false)
        // The backend's connect data lists Agora only.
        t.runtime.connectWith(ConnectRequest(listOf(ProviderConnect(CallingProvider.AGORA, loginData)))); runCurrent()
        val call = t.runtime.call(callOn(CallingProvider.STREAM)); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_UNAVAILABLE, assertIs<CallStatus.Failed>(call.status).error.code)
        assertTrue(t.agora.started.isEmpty())
        assertTrue(t.stream.started.isEmpty())
    }

    @Test fun whenBothPeopleCallEachOtherAcrossProvidersTheRingIsBusy() = runTest {
        val t = two()
        val ours = t.runtime.call(callOn(CallingProvider.AGORA, "ours")); runCurrent()
        val theirs = assertNotNull(t.stream.invite("theirs")); runCurrent()
        assertEquals(RejectReason.BUSY, theirs.lastRejectReason)
        assertEquals(CallPhase.OUTGOING, ours.phase)
        assertTrue(t.rings.isEmpty())
    }

    // Getting a call.

    @Test fun aRingOnOneDuringACallOnTheOtherIsBusy() = runTest {
        val t = two()
        val call = inCallOnAgora(t)
        val ring = assertNotNull(t.stream.invite("second")); runCurrent()
        assertEquals(RejectReason.BUSY, ring.lastRejectReason)
        assertEquals(0, ring.ringingCalls)
        assertEquals(listOf("not ringing second"), t.alerts.heard)
        assertTrue(t.rings.isEmpty())
        assertEquals(CallPhase.IN_CALL, call.phase)
    }

    @Test fun ofTwoRingsAtOnceTheFirstRingsAndTheSecondIsBusy() = runTest {
        val t = two()
        val first = assertNotNull(t.agora.invite("first"))
        val second = assertNotNull(t.stream.invite("second"))
        runCurrent()
        assertEquals(listOf("first"), t.rings)
        assertEquals(CallingProvider.AGORA, t.currentProvider)
        assertEquals(1, first.ringingCalls)
        assertEquals(RejectReason.BUSY, second.lastRejectReason)
    }

    @Test fun theSameCallIdOnBothProvidersRingsOnceOnTheFirst() = runTest {
        val t = two()
        t.stream.answerBusyItself = false
        t.agora.invite("same"); runCurrent()
        val copy = assertNotNull(t.stream.invite("same")); runCurrent()
        assertEquals(listOf("same"), t.rings)
        assertEquals(CallingProvider.AGORA, t.currentProvider)
        // The copy is dropped, not answered: BUSY would tell the caller the ringing call is busy.
        assertEquals(0, copy.ringingCalls)
        assertNotEquals(RejectReason.BUSY, copy.lastRejectReason)
        // After the call ends, its ID still belongs to Agora: it doesn't ring again over Stream.
        assertNotNull(t.runtime.currentCall.value).reject(); runCurrent()
        val late = assertNotNull(t.stream.invite("same")); runCurrent()
        assertEquals(listOf("same"), t.rings)
        assertEquals(0, late.ringingCalls)
    }

    @Test fun aRingOverTheProviderItsPushDidNotNameIsDropped() = runTest {
        val t = two()
        // The push says the call is Stream's. The call ID is Stream's from then on.
        t.runtime.handlePush(ringPush(CallingProvider.STREAM, "pushed").toData()); runCurrent()
        val ring = assertNotNull(t.agora.invite("pushed")); runCurrent()
        assertTrue(t.rings.isEmpty())
        assertEquals(0, ring.ringingCalls)
        assertNotEquals(RejectReason.BUSY, ring.lastRejectReason)
        // Stream's own ring for it still rings.
        t.stream.invite("pushed"); runCurrent()
        assertEquals(listOf("pushed"), t.rings)
        assertEquals(CallingProvider.STREAM, t.currentProvider)
    }

    @Test fun aDroppedRingIsReportedWithBothProviders() = runTest {
        val log = com.lokalapps.sdk.core.testkit.RecordingLogger().also { com.lokalapps.sdk.core.logging.Log.setLogger(it) }
        try {
            val t = two()
            t.agora.invite("same"); runCurrent()
            t.stream.invite("same"); runCurrent()
            val report = log.entries.single { it.level == com.lokalapps.sdk.core.testkit.RecordingLogger.Level.NON_FATAL }
            assertEquals("call_id_on_two_providers", report.extras["event"])
            assertEquals("same", report.extras["call_id"])
            assertEquals("stream", report.extras["provider"])
            assertEquals("agora", report.extras["owner"])
        } finally {
            com.lokalapps.sdk.core.logging.Log.setLogger(null)
        }
    }

    @Test fun aPushOverTheWrongProviderIsNotHandedToEitherProvider() = runTest {
        val t = two()
        t.agora.invite("same"); runCurrent()
        t.runtime.handlePush(ringPush(CallingProvider.STREAM, "same").toData()); runCurrent()
        assertTrue(t.stream.pushes.isEmpty())
        assertTrue(t.agora.pushes.isEmpty())
        // The ringing call is left alone. The platform hears whose push it was, to end only what it showed for it.
        assertEquals(listOf("ringing same", "ring push same", "push not owned same over stream"), t.alerts.heard)
        assertEquals(CallPhase.INCOMING, assertNotNull(t.runtime.currentCall.value).phase)
    }

    @Test fun aLongCallKeepsItsCallIdThroughManyOtherCalls() = runTest {
        val t = two()
        val call = inCallOnAgora(t)
        // More new call IDs than the runtime remembers.
        repeat(60) { t.runtime.handlePush(ringPush(CallingProvider.STREAM, "other-$it").toData()); runCurrent() }
        val handed = t.stream.pushes.size
        // A cancel over the other provider is still dropped, not handed to that provider.
        t.runtime.handlePush(CallPush(CallPushAction.CANCEL, call.callId, CallingProvider.STREAM).toData()); runCurrent()
        assertEquals(handed, t.stream.pushes.size)
        assertEquals(CallPhase.IN_CALL, call.phase)
    }

    @Test fun aCallOutWithACallIdAnotherProviderHadFails() = runTest {
        val t = two()
        t.runtime.call(callOn(CallingProvider.AGORA, "same")).also { runCurrent() }.hangup(); runCurrent()
        val again = t.runtime.call(callOn(CallingProvider.STREAM, "same")); runCurrent()
        assertEquals(CallingErrorCode.INVALID_CONFIGURATION, assertIs<CallStatus.Failed>(again.status).error.code)
        assertTrue(t.stream.started.isEmpty())
    }

    @Test fun aPushForAProviderThatIsNotConnectedConnectsIt() = runTest {
        val t = two(connected = false)
        t.runtime.setConnectRequestProvider { both }
        val push = ringPush(CallingProvider.STREAM, "pushed")
        assertTrue(t.runtime.handlePush(push.toData())); runCurrent()
        assertEquals(listOf(push), t.stream.pushes)
        assertTrue(t.agora.pushes.isEmpty())
        assertEquals(ConnectionState.CONNECTED, t.state(CallingProvider.STREAM))
    }

    @Test fun aStalePushedCallOnOneLeavesTheRingOnTheOtherAlone() = runTest {
        val t = two()
        t.stream.invite("live"); runCurrent()
        t.runtime.handlePush(ringPush(CallingProvider.AGORA, "stale").toData()); runCurrent()
        t.agora.pushedCallIsOver("stale"); runCurrent()
        assertEquals(listOf("ringing live", "ring push stale", "not ringing stale"), t.alerts.heard)
        assertEquals(CallPhase.INCOMING, assertNotNull(t.runtime.currentCall.value).phase)
        assertEquals("live", t.runtime.currentCall.value?.callId)
    }

    // During a call.

    @Test fun aBackendMessageOverTheOtherProviderIsPassedOnAsItCame() = runTest {
        val t = two()
        val call = inCallOnAgora(t)
        val messages = mutableListOf<BackendMessage>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { t.runtime.backendMessages.collect { messages += it } }
        val body = buildJsonObject { put("call_id", call.callId); put("event", "credits_low") }
        t.stream.backendSends(body); runCurrent()
        assertEquals(listOf(BackendMessage(CallingProvider.STREAM, body)), messages)
        assertEquals(CallPhase.IN_CALL, call.phase)
    }

    @Test fun aHeldCallOnOneStillMakesARingOnTheOtherBusy() = runTest {
        val t = two()
        val call = inCallOnAgora(t)
        t.phone.onCall.value = true; runCurrent()
        assertTrue(call.state.value.onHold)
        val ring = assertNotNull(t.stream.invite("second")); runCurrent()
        assertEquals(RejectReason.BUSY, ring.lastRejectReason)
        assertTrue(call.state.value.onHold)
    }

    @Test fun endRejectAndHoldReachOnlyTheCallsOwnProvider() = runTest {
        val t = two()
        val call = inCallOnAgora(t)
        t.phone.onCall.value = true; runCurrent()
        assertTrue((t.agora.last().state.value as ProviderCallState.Ongoing).onHold)
        t.phone.onCall.value = false; runCurrent()
        call.hangup(); runCurrent()
        assertEquals(ProviderCallState.Ended(CallEndReason.LOCAL_HANGUP), t.agora.last().state.value)
        // Stream never heard of that call.
        assertTrue(t.stream.started.isEmpty())
        assertNull(t.stream.current)
        // A ring on Stream is declined on Stream.
        val ring = assertNotNull(t.stream.invite("ring")); runCurrent()
        assertNotNull(t.runtime.currentCall.value).reject(); runCurrent()
        assertEquals(RejectReason.DECLINED, ring.lastRejectReason)
        assertEquals(1, t.agora.started.size)
        assertSame(t.agora.last(), t.agora.current)
    }

    // Backup: a call fails on one provider, and the backend makes a new call, with a new ID, on the other.

    @Test fun aBackupCallStartsOnTheOtherProviderRightAfterTheFailure() = runTest {
        val t = two()
        val first = t.runtime.call(callOn(CallingProvider.AGORA, "first")); runCurrent()
        t.agora.last().failed(CallingError(CallingErrorCode.PROVIDER_FAILURE, "Agora is down.")); runCurrent()
        assertIs<CallStatus.Failed>(first.status)
        // The failed call's audio may still be recording for a moment.
        t.phone.recording = true
        val backup = t.runtime.call(callOn(CallingProvider.STREAM, "backup")); runCurrent()
        assertEquals(CallPhase.OUTGOING, backup.phase)
        assertEquals("backup", t.stream.last().context.callId)
        assertEquals(1, t.agora.started.size)
    }

    @Test fun theOldRingArrivingLateDuringTheBackupCallIsBusy() = runTest {
        val t = two()
        t.stream.invite("backup"); runCurrent()
        val old = assertNotNull(t.agora.invite("first")); runCurrent()
        assertEquals(RejectReason.BUSY, old.lastRejectReason)
        assertEquals(listOf("backup"), t.rings)
        assertEquals(CallPhase.INCOMING, assertNotNull(t.runtime.currentCall.value).phase)
    }

    @Test fun aCallCoreFailsIsFailedThroughItsOwnProviderSoTheOtherPhoneIsTold() = runTest {
        val t = two()
        t.runtime.setCallStepHandler { throw IllegalStateException("The backend said no.") }
        val ring = assertNotNull(t.agora.invite("ring")); runCurrent()
        assertNotNull(t.runtime.currentCall.value).accept(); runCurrent()
        // The provider ends its own call, which is what sends END.
        assertIs<ProviderCallState.Failed>(ring.state.value)
        assertNull(t.stream.current)
    }
}
