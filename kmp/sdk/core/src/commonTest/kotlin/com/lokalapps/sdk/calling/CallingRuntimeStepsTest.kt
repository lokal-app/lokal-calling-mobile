package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.runtime.RuntimeCall
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

/** The app's [CallStepHandler]: checked alongside an accept, and told when an accepted call never connected. */
@OptIn(ExperimentalCoroutinesApi::class)
class CallingRuntimeStepsTest : CallingRuntimeTestBase() {
    private val steps = mutableListOf<CallStep>()

    /** A ringing call, its handle, and the provider's side of it. */
    private fun TestScope.ringing(s: Setup, callId: String = "booking-1"): Pair<CallHandle, com.lokalapps.sdk.calling.testkit.FakeProviderCall> {
        // Lets core start listening for invitations first.
        runCurrent()
        val invitation = assertNotNull(s.provider.invite(callId)); runCurrent()
        return assertNotNull(s.runtime.currentCall.value) to invitation
    }

    @Test fun theAcceptGoesOnWithoutWaitingAndGoKeepsTheCall() = runTest {
        val s = setup()
        val answer = CompletableDeferred<StepAnswer>()
        s.runtime.setCallStepHandler { steps += it; answer.await() }
        val (call, _) = ringing(s)
        assertIs<CommandResult.Accepted>(call.accept()); runCurrent()
        assertEquals(CallPhase.IN_CALL, call.phase)
        assertEquals(listOf(CallStep(call.context, CallStep.Kind.ACCEPT)), steps)
        answer.complete(StepAnswer.GO); runCurrent()
        assertEquals(CallPhase.IN_CALL, call.phase)
        call.hangup(); runCurrent()
        // It connected, so there's nothing more to report.
        assertEquals(1, steps.size)
    }

    @Test fun stopEndsTheCallAsRefused() = runTest {
        val s = setup()
        s.runtime.setCallStepHandler { steps += it; StepAnswer.STOP }
        val (call, invitation) = ringing(s)
        call.accept(); runCurrent()
        assertEquals(CallEndReason.REFUSED, assertIs<CallStatus.Ended>(call.status).reason)
        assertEquals(CallEndReason.REFUSED, assertIs<ProviderCallState.Ended>(invitation.state.value).reason)
        assertEquals(listOf(CallStep.Kind.ACCEPT), steps.map { it.kind })
    }

    @Test fun aThrowFailsTheCall() = runTest {
        val s = setup()
        s.runtime.setCallStepHandler { error("backend unreachable") }
        val (call, _) = ringing(s)
        call.accept(); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_FAILURE, assertIs<CallStatus.Failed>(call.status).error.code)
    }

    @Test fun noAnswerWithinTheBackendsStepTimeoutFailsTheCall() = runTest {
        val s = setup()
        s.runtime.connectWith(ConnectRequest(
            listOf(ProviderConnect(CallingProvider.AGORA, buildJsonObject { put("user_id", "1001") })), CallingSettings(callStepTimeoutMillis = 2_000),
        )); runCurrent()
        s.runtime.setCallStepHandler { awaitCancellation() }
        val (call, _) = ringing(s)
        call.accept(); runCurrent()
        advanceTimeBy(1_999); runCurrent()
        assertEquals(CallPhase.IN_CALL, call.phase)
        advanceTimeBy(2); runCurrent()
        assertEquals(CallingErrorCode.TIMEOUT, assertIs<CallStatus.Failed>(call.status).error.code)
    }

    @Test fun anAcceptedCallThatNeverConnectedIsReportedAfterGo() = runTest {
        val s = setup()
        val answer = CompletableDeferred<StepAnswer>()
        s.runtime.setCallStepHandler { steps += it; if (it.kind == CallStep.Kind.ACCEPT) answer.await() else StepAnswer.GO }
        val (call, invitation) = ringing(s)
        invitation.acceptsTo = CallPhase.CONNECTING
        call.accept(); runCurrent()
        // The audio fails before the backend answers: the report waits for GO, so the app hears the steps in order.
        val failure = CallingError(CallingErrorCode.TIMEOUT, "Media connection timed out.")
        invitation.failed(failure); runCurrent()
        assertEquals(listOf(CallStep.Kind.ACCEPT), steps.map { it.kind })
        answer.complete(StepAnswer.GO); runCurrent()
        assertEquals(CallStep(call.context, CallStep.Kind.NOT_CONNECTED, error = failure), steps.last())

        val (next, nextInvitation) = ringing(s, "booking-2")
        nextInvitation.acceptsTo = CallPhase.CONNECTING
        next.accept(); runCurrent()
        nextInvitation.ended(CallEndReason.REMOTE_HANGUP); runCurrent()
        assertEquals(CallStep(next.context, CallStep.Kind.NOT_CONNECTED, reason = CallEndReason.REMOTE_HANGUP), steps.last())
    }

    // Sequential: the provider answers only after GO.

    private suspend fun TestScope.sequential(s: Setup, timeoutMillis: Long = 10_000) {
        s.runtime.connectWith(ConnectRequest(
            listOf(ProviderConnect(CallingProvider.AGORA, buildJsonObject { put("user_id", "1001") })),
            CallingSettings(callStepTimeoutMillis = timeoutMillis, callStepMode = CallStepMode.SEQUENTIAL),
        )); runCurrent()
    }

    @Test fun sequentialWaitsForGoBeforeTheProviderAnswers() = runTest {
        val s = setup()
        sequential(s)
        val answer = CompletableDeferred<StepAnswer>()
        s.runtime.setCallStepHandler { steps += it; answer.await() }
        val (call, invitation) = ringing(s)
        // The accept succeeds at once, so CallKit's answer isn't held up.
        assertIs<CommandResult.Accepted>(call.accept()); runCurrent()
        assertEquals(CallPhase.CONNECTING, call.phase)
        assertEquals(CallPhase.INCOMING, assertIs<ProviderCallState.Ongoing>(invitation.state.value).phase)
        assertEquals(listOf(CallStep(call.context, CallStep.Kind.ACCEPT)), steps)
        // A second accept while waiting doesn't reach the provider.
        assertEquals(CallingErrorCode.INVALID_STATE, assertIs<CommandResult.Rejected>(call.accept()).error.code)
        answer.complete(StepAnswer.GO); runCurrent()
        assertEquals(CallPhase.IN_CALL, call.phase)
        call.hangup(); runCurrent()
        assertEquals(1, steps.size)
    }

    @Test fun sequentialStopRefusesTheCallBeforeItConnects() = runTest {
        val s = setup()
        sequential(s)
        s.runtime.setCallStepHandler { steps += it; StepAnswer.STOP }
        val (call, invitation) = ringing(s)
        call.accept(); runCurrent()
        assertEquals(CallEndReason.REFUSED, assertIs<CallStatus.Ended>(call.status).reason)
        assertEquals(CallEndReason.REFUSED, assertIs<ProviderCallState.Ended>(invitation.state.value).reason)
        assertFalse(assertIs<RuntimeCall>(call).connected)
        assertEquals(listOf(CallStep.Kind.ACCEPT), steps.map { it.kind })
    }

    @Test fun sequentialNoAnswerInTimeFailsTheCallBeforeItConnects() = runTest {
        val s = setup()
        sequential(s, timeoutMillis = 2_000)
        s.runtime.setCallStepHandler { awaitCancellation() }
        val (call, invitation) = ringing(s)
        call.accept(); runCurrent()
        advanceTimeBy(1_999); runCurrent()
        assertEquals(CallPhase.CONNECTING, call.phase)
        advanceTimeBy(2); runCurrent()
        assertEquals(CallingErrorCode.TIMEOUT, assertIs<CallStatus.Failed>(call.status).error.code)
        assertIs<ProviderCallState.Failed>(invitation.state.value)
        assertFalse(assertIs<RuntimeCall>(call).connected)
    }

    @Test fun sequentialHangupWhileWaitingDeclinesAndALateGoReportsNotConnected() = runTest {
        val s = setup()
        sequential(s)
        val answer = CompletableDeferred<StepAnswer>()
        s.runtime.setCallStepHandler { steps += it; if (it.kind == CallStep.Kind.ACCEPT) answer.await() else StepAnswer.GO }
        val (call, invitation) = ringing(s)
        call.accept(); runCurrent()
        // The caller wasn't told the call was answered, so it's declined, not hung up.
        call.hangup(); runCurrent()
        assertEquals(RejectReason.DECLINED, invitation.lastRejectReason)
        assertEquals(CallEndReason.DECLINED, assertIs<CallStatus.Ended>(call.status).reason)
        answer.complete(StepAnswer.GO); runCurrent()
        assertEquals(CallStep(call.context, CallStep.Kind.NOT_CONNECTED, reason = CallEndReason.DECLINED), steps.last())
    }

    @Test fun sequentialWithoutAHandlerAnswersAtOnce() = runTest {
        val s = setup()
        sequential(s)
        val (call, _) = ringing(s)
        call.accept(); runCurrent()
        assertEquals(CallPhase.IN_CALL, call.phase)
    }

    @Test fun sequentialAnswersWhenTheHandlerIsRemovedWhileWaiting() = runTest {
        val s = setup()
        sequential(s)
        s.runtime.setCallStepHandler { steps += it; StepAnswer.GO }
        val (call, invitation) = ringing(s)
        // Accept and remove the handler in the same moment: the call is already waiting when the runtime asks it.
        call.accept()
        s.runtime.setCallStepHandler(null); runCurrent()
        assertEquals(CallPhase.IN_CALL, call.phase)
        assertEquals(CallPhase.IN_CALL, assertIs<ProviderCallState.Ongoing>(invitation.state.value).phase)
    }

    @Test fun withoutAHandlerAnAcceptGoesOnAsUsual() = runTest {
        val s = setup()
        s.runtime.setCallStepHandler { steps += it; StepAnswer.STOP }
        s.runtime.setCallStepHandler(null)
        val (call, _) = ringing(s)
        call.accept(); runCurrent()
        assertEquals(CallPhase.IN_CALL, call.phase)
        assertTrue(steps.isEmpty())
    }

    @Test fun anOlderConnectThatEndsLastDoesNotBringItsSettingsBack() = runTest {
        val s = setup()
        s.runtime.setCallStepHandler { steps += it; awaitCancellation() }
        // The first connect asks for sequential steps, and its provider is slow to answer.
        val slow = CompletableDeferred<Unit>(); s.provider.connectGate = slow
        val older = launch { sequential(s) }; runCurrent()
        // A newer connect, with the default parallel steps, ends first.
        s.provider.connectGate = null
        s.connectAgain(); runCurrent()
        slow.complete(Unit); runCurrent(); older.join()
        val (call, invitation) = ringing(s)
        // Parallel: the provider answers at once, without waiting for the app's step.
        assertIs<CommandResult.Accepted>(call.accept()); runCurrent()
        assertEquals(CallPhase.IN_CALL, assertIs<ProviderCallState.Ongoing>(invitation.state.value).phase)
    }

    @Test fun aNewerConnectThatNeverReachesTheProviderDoesNotStopAnOlderOnesSettings() = runTest {
        val s = setup()
        s.runtime.setCallStepHandler { steps += it; awaitCancellation() }
        val slow = CompletableDeferred<Unit>(); s.provider.connectGate = slow
        val older = launch { sequential(s) }; runCurrent()
        // Refused before the provider is asked: a provider may be listed only once.
        val agora = ProviderConnect(CallingProvider.AGORA, buildJsonObject { put("user_id", "1001") })
        s.runtime.connectWith(ConnectRequest(listOf(agora, agora))); runCurrent()
        slow.complete(Unit); runCurrent(); older.join()
        val (call, invitation) = ringing(s)
        // Sequential, from the only connect that reached the provider: it waits for the app's step.
        assertIs<CommandResult.Accepted>(call.accept()); runCurrent()
        assertEquals(CallPhase.INCOMING, assertIs<ProviderCallState.Ongoing>(invitation.state.value).phase)
    }

    @Test fun aProviderThatRefusesToEndACallIsReported() = runTest {
        val log = com.lokalapps.sdk.core.testkit.RecordingLogger().also { com.lokalapps.sdk.core.logging.Log.setLogger(it) }
        try {
            val s = setup()
            sequential(s)
            s.runtime.setCallStepHandler { StepAnswer.STOP }
            val (call, invitation) = ringing(s)
            invitation.endRefusedWith = CallingError(CallingErrorCode.PROVIDER_FAILURE, "Can't end it.", "E42")
            call.accept(); runCurrent()
            // The call goes on at the provider, so the handle isn't ended here: it's reported, for a provider to fix.
            assertIs<CallStatus.Ongoing>(call.status)
            val report = log.entries.single { it.level == com.lokalapps.sdk.core.testkit.RecordingLogger.Level.NON_FATAL && "refused to end" in it.message }
            assertEquals("booking-1", report.extras["call_id"])
            assertEquals("E42", report.extras["provider_code"])
        } finally {
            com.lokalapps.sdk.core.logging.Log.setLogger(null)
        }
    }
}
