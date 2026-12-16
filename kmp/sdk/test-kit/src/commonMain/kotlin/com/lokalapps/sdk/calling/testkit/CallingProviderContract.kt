package com.lokalapps.sdk.calling.testkit

import com.lokalapps.sdk.calling.*
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

/** One provider under test plus its simulated native and remote side. */
interface ProviderTestDriver {
    val handler: CallingProviderHandler
    /** Connect data that brings the provider online, and data it must refuse as invalid configuration. */
    val connectData: JsonObject
    val invalidConnectData: JsonObject
    /** Business call ID and provider data the provider can set up. */
    val validCallId: String
    val validProviderData: JsonObject
    /** Provider data the provider must refuse as invalid configuration. */
    val invalidProviderData: JsonObject
    /** Optional: keeps the next outgoing setup pending until [releaseSetup], for providers with slow setup. */
    fun holdSetup() {}
    fun releaseSetup() {}
    /** The remote side answers [call]; once settled it is IN_CALL. */
    fun remoteAnswers(call: ProviderCall)
    /** The remote side sends an invitation carrying [metadata]; the provider emits it on incomingCalls. */
    fun remoteInvites(metadata: JsonObject? = null)
    /**
     * The remote side ends [call] the way a real peer would: it hangs up a connected call,
     * or withdraws its invitation while this phone is still ringing.
     */
    fun remoteHangsUp(call: ProviderCall)
}

/**
 * Rules every provider must pass. Subclass it in the provider module's commonTest and supply a driver.
 * Each test runs a fresh driver inside its own TestScope.
 */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class CallingProviderContract {
    protected abstract fun TestScope.createDriver(): ProviderTestDriver

    /** Runs [body] on a fresh driver, connected first unless [connected] is false. */
    private fun contractTest(connected: Boolean = true, body: suspend TestScope.(ProviderTestDriver) -> Unit) = runTest {
        val driver = createDriver()
        try {
            if (connected) assertIs<CommandResult.Accepted>(driver.handler.connect(driver.connectData, noCredentials))
            runCurrent()
            body(driver)
        } finally { driver.handler.dispose(); runCurrent() }
    }

    private val noCredentials = CredentialSource { null }

    private fun TestScope.record(call: ProviderCall): List<ProviderCallState> = mutableListOf<ProviderCallState>().also { states ->
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { call.state.collect { states += it } }
    }

    private fun TestScope.incoming(driver: ProviderTestDriver): List<ProviderCall> = mutableListOf<ProviderCall>().also { calls ->
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { driver.handler.incomingCalls.collect { calls += it } }
    }

    private fun ProviderTestDriver.start(callId: String = validCallId) =
        handler.startCall(callId, validProviderData)

    /** States end with exactly one terminal entry and never return to Ongoing after it. */
    private fun assertSingleOutcome(states: List<ProviderCallState>) {
        val terminal = states.indexOfFirst { it !is ProviderCallState.Ongoing }
        assertTrue(terminal >= 0, "The call never ended: $states")
        assertEquals(states.lastIndex, terminal, "The call changed after it ended: $states")
    }

    private fun ProviderCall.phase() = (state.value as? ProviderCallState.Ongoing)?.phase

    @Test fun connectBringsTheProviderOnlineAndMakesItReady() = contractTest(connected = false) { driver ->
        assertNotEquals(ConnectionState.CONNECTED, driver.handler.connection.value.state)
        assertIs<ProviderReadiness.NotReady>(driver.handler.readiness())
        assertIs<CommandResult.Accepted>(driver.handler.connect(driver.connectData, noCredentials)); runCurrent()
        assertEquals(ConnectionState.CONNECTED, driver.handler.connection.value.state)
        assertEquals(ProviderReadiness.Ready, driver.handler.readiness())
    }

    @Test fun connectingAgainWithTheSameDataKeepsTheProviderOnline() = contractTest { driver ->
        assertIs<CommandResult.Accepted>(driver.handler.connect(driver.connectData, noCredentials)); runCurrent()
        assertEquals(ConnectionState.CONNECTED, driver.handler.connection.value.state)
        assertEquals(ProviderReadiness.Ready, driver.handler.readiness())
    }

    @Test fun invalidConnectDataIsRefusedAndLeavesTheProviderOffline() = contractTest(connected = false) { driver ->
        val result = driver.handler.connect(driver.invalidConnectData, noCredentials); runCurrent()
        assertEquals(CallingErrorCode.INVALID_CONFIGURATION, assertIs<CommandResult.Rejected>(result).error.code)
        assertNotEquals(ConnectionState.CONNECTED, driver.handler.connection.value.state)
    }

    @Test fun outgoingCallStartsPreparingAndKeepsTheCallIdItWasGiven() = contractTest { driver ->
        driver.holdSetup()
        val call = driver.start()
        assertEquals(CallPhase.PREPARING, call.phase())
        assertEquals(driver.validCallId, call.context.callId)
        driver.releaseSetup(); runCurrent()
        call.hangup(); runCurrent()
    }

    @Test fun aCallStartedWhileOfflineFailsInsteadOfThrowing() = contractTest(connected = false) { driver ->
        val call = driver.start(); runCurrent()
        val failed = assertIs<ProviderCallState.Failed>(call.state.value)
        assertEquals(CallingErrorCode.PROVIDER_UNAVAILABLE, failed.error.code)
    }

    @Test fun invalidProviderDataFailsTheCallInsteadOfThrowing() = contractTest { driver ->
        val call = driver.handler.startCall(driver.validCallId, driver.invalidProviderData)
        runCurrent()
        val failed = assertIs<ProviderCallState.Failed>(call.state.value)
        assertEquals(CallingErrorCode.INVALID_CONFIGURATION, failed.error.code)
    }

    @Test fun hangupDuringSetupCancelsTheCallAndSetupCannotReviveIt() = contractTest { driver ->
        driver.holdSetup()
        val call = driver.start()
        val states = record(call)
        // Hang up before running anything, so setup is still pending even without holdSetup.
        assertIs<CommandResult.Accepted>(call.hangup()); runCurrent()
        assertEquals(CallEndReason.CANCELLED, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        driver.releaseSetup(); runCurrent()
        assertSingleOutcome(states)
    }

    @Test fun hangingUpWhileTheOtherPhoneRingsCancels() = contractTest { driver ->
        val call = driver.start(); runCurrent()
        assertEquals(CallPhase.OUTGOING, call.phase())
        assertIs<CommandResult.Accepted>(call.hangup()); runCurrent()
        assertEquals(CallEndReason.CANCELLED, assertIs<ProviderCallState.Ended>(call.state.value).reason)
    }

    @Test fun coreCanEndACallForAReasonOrFailIt() = contractTest { driver ->
        val call = driver.start()
        val states = record(call)
        runCurrent()
        driver.remoteAnswers(call); runCurrent()
        assertIs<CommandResult.Accepted>(call.end(CallEndReason.REFUSED)); runCurrent()
        assertEquals(CallEndReason.REFUSED, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        assertSingleOutcome(states)

        val failing = driver.start("${driver.validCallId}-failing"); runCurrent()
        assertIs<CommandResult.Accepted>(failing.fail(CallingError(CallingErrorCode.TIMEOUT, "The accept check timed out."))); runCurrent()
        assertEquals(CallingErrorCode.TIMEOUT, assertIs<ProviderCallState.Failed>(failing.state.value).error.code)
    }

    @Test fun endingDuringSetupKeepsTheReasonAndSetupCannotReviveIt() = contractTest { driver ->
        driver.holdSetup()
        val call = driver.start()
        val states = record(call)
        assertIs<CommandResult.Accepted>(call.end(CallEndReason.REFUSED)); runCurrent()
        assertEquals(CallEndReason.REFUSED, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        driver.releaseSetup(); runCurrent()
        assertSingleOutcome(states)
    }

    @Test fun anOutgoingCallRefusesAcceptAndRejectAndGoesOn() = contractTest { driver ->
        val call = driver.start(); runCurrent()
        for (result in listOf(call.accept(), call.reject(RejectReason.DECLINED), call.reject(RejectReason.BUSY))) {
            assertEquals(CallingErrorCode.INVALID_STATE, assertIs<CommandResult.Rejected>(result).error.code)
        }
        runCurrent()
        assertEquals(CallPhase.OUTGOING, call.phase())
        call.hangup(); runCurrent()
    }

    @Test fun newCallsStartOnTheRouteCoreChose() = contractTest { driver ->
        driver.handler.setStartOnSpeaker(false)
        val outgoing = driver.start()
        // From its very first state, and still once setup has run.
        assertEquals(AudioRoute.EARPIECE, assertIs<ProviderCallState.Ongoing>(outgoing.state.value).audioRoute)
        runCurrent()
        assertEquals(AudioRoute.EARPIECE, assertIs<ProviderCallState.Ongoing>(outgoing.state.value).audioRoute)
        assertIs<CommandResult.Accepted>(outgoing.hangup()); runCurrent()
        driver.handler.setStartOnSpeaker(true)
        val calls = incoming(driver)
        driver.remoteInvites(); runCurrent()
        assertEquals(AudioRoute.SPEAKER, assertIs<ProviderCallState.Ongoing>(calls.single().state.value).audioRoute)
    }

    @Test fun muteAndSpeakerChosenWhileRingingAreKeptOnceConnected() = contractTest { driver ->
        // Outgoing: chosen while the other side rings.
        val outgoing = driver.start(); runCurrent()
        assertEquals(CallPhase.OUTGOING, outgoing.phase())
        assertIs<CommandResult.Accepted>(outgoing.setMicrophoneMuted(true)); runCurrent()
        assertIs<CommandResult.Accepted>(outgoing.selectAudioRoute(AudioRoute.EARPIECE)); runCurrent()
        driver.remoteAnswers(outgoing); runCurrent()
        val connected = assertIs<ProviderCallState.Ongoing>(outgoing.state.value)
        assertEquals(CallPhase.IN_CALL, connected.phase)
        assertTrue(connected.microphoneMuted); assertEquals(AudioRoute.EARPIECE, connected.audioRoute)
        assertIs<CommandResult.Accepted>(outgoing.hangup()); runCurrent()

        // Incoming: chosen while this phone rings, before answering.
        val calls = incoming(driver)
        driver.remoteInvites(); runCurrent()
        val ringing = calls.single()
        assertIs<CommandResult.Accepted>(ringing.setMicrophoneMuted(true)); runCurrent()
        assertTrue(assertIs<ProviderCallState.Ongoing>(ringing.state.value).microphoneMuted)
        assertIs<CommandResult.Accepted>(ringing.reject(RejectReason.DECLINED)); runCurrent()
    }

    @Test fun answeredCallConnectsAppliesAudioControlsAndEndsOnLocalHangup() = contractTest { driver ->
        val call = driver.start()
        val states = record(call)
        runCurrent()
        driver.remoteAnswers(call); runCurrent()
        assertEquals(CallPhase.IN_CALL, call.phase())
        assertIs<CommandResult.Accepted>(call.setMicrophoneMuted(true)); runCurrent()
        assertIs<CommandResult.Accepted>(call.selectAudioRoute(AudioRoute.EARPIECE)); runCurrent()
        val ongoing = assertIs<ProviderCallState.Ongoing>(call.state.value)
        assertTrue(ongoing.microphoneMuted)
        assertEquals(AudioRoute.EARPIECE, ongoing.audioRoute)
        assertIs<CommandResult.Accepted>(call.hangup()); runCurrent()
        assertEquals(CallEndReason.LOCAL_HANGUP, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        assertSingleOutcome(states)
    }

    @Test fun finishedCallKeepsItsOutcomeAndRejectsEveryCommand() = contractTest { driver ->
        val call = driver.start()
        runCurrent()
        call.hangup(); runCurrent()
        val outcome = call.state.value
        assertIs<ProviderCallState.Ended>(outcome)
        for (result in listOf(call.accept(), call.reject(), call.hangup(), call.setMicrophoneMuted(true), call.selectAudioRoute(AudioRoute.EARPIECE))) {
            assertEquals(CallingErrorCode.INVALID_STATE, assertIs<CommandResult.Rejected>(result).error.code)
        }
        runCurrent()
        assertEquals(outcome, call.state.value)
    }

    @Test fun remoteHangupEndsTheCall() = contractTest { driver ->
        val call = driver.start()
        val states = record(call)
        runCurrent()
        driver.remoteAnswers(call); runCurrent()
        driver.remoteHangsUp(call); runCurrent()
        assertEquals(CallEndReason.REMOTE_HANGUP, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        assertSingleOutcome(states)
    }

    @Test fun invitationIsEmittedOnceAsIncomingAndCanBeAccepted() = contractTest { driver ->
        val calls = incoming(driver)
        driver.remoteInvites(); runCurrent()
        val call = calls.single()
        assertEquals(CallPhase.INCOMING, call.phase())
        assertIs<CommandResult.Accepted>(call.accept()); runCurrent()
        assertNotEquals(CallPhase.INCOMING, call.phase())
        assertEquals(1, calls.size)
        call.hangup(); runCurrent()
    }

    @Test fun aWithdrawnInvitationEndsAsCancelledAndCanNoLongerBeAccepted() = contractTest { driver ->
        val calls = incoming(driver)
        driver.remoteInvites(); runCurrent()
        val call = calls.single()
        driver.remoteHangsUp(call); runCurrent()
        assertEquals(CallEndReason.CANCELLED, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        assertEquals(CallingErrorCode.INVALID_STATE, assertIs<CommandResult.Rejected>(call.accept()).error.code)
    }

    @Test fun metadataTravelsWithTheCallUnchanged() = contractTest { driver ->
        val metadata = buildJsonObject { put("name", "Asha"); put("note", "call me back") }
        val outgoing = driver.handler.startCall(driver.validCallId, driver.validProviderData, metadata)
        assertEquals(metadata, outgoing.context.metadata)
        outgoing.hangup(); runCurrent()
        val calls = incoming(driver)
        driver.remoteInvites(metadata); runCurrent()
        assertEquals(metadata, calls.single().context.metadata)
    }

    @Test fun rejectedInvitationEndsWithTheMatchingReason() = contractTest { driver ->
        for ((reason, expected) in listOf(RejectReason.DECLINED to CallEndReason.DECLINED, RejectReason.BUSY to CallEndReason.BUSY)) {
            val calls = incoming(driver)
            driver.remoteInvites(); runCurrent()
            val call = calls.single()
            assertIs<CommandResult.Accepted>(call.reject(reason)); runCurrent()
            assertEquals(expected, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        }
    }

    @Test fun disconnectEndsTheCurrentCallAndGoesOffline() = contractTest { driver ->
        val call = driver.start()
        val states = record(call)
        runCurrent()
        driver.remoteAnswers(call); runCurrent()
        assertIs<CommandResult.Accepted>(driver.handler.disconnect()); runCurrent()
        assertIs<ProviderCallState.Ended>(call.state.value)
        assertSingleOutcome(states)
        // And the provider is offline until it connects again.
        assertNotEquals(ConnectionState.CONNECTED, driver.handler.connection.value.state)
        assertIs<ProviderReadiness.NotReady>(driver.handler.readiness())
    }

    @Test fun disposeEndsTheCurrentCallAsDisposed() = contractTest { driver ->
        val call = driver.start()
        val states = record(call)
        runCurrent()
        driver.remoteAnswers(call); runCurrent()
        driver.handler.dispose(); runCurrent()
        assertEquals(CallEndReason.DISPOSED, assertIs<ProviderCallState.Ended>(call.state.value).reason)
        assertSingleOutcome(states)
    }
}
