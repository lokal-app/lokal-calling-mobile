@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package com.lokalapps.sdk.calling.internal.ringing

import com.lokalapps.sdk.calling.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import platform.CallKit.CXAnswerCallAction
import platform.CallKit.CXCallEndedReason
import platform.CallKit.CXCallUpdate
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSUUID
import platform.Foundation.timeIntervalSince1970
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

internal class CallKitResetTest {
    @Test fun resetEndsEachCallCallKitShowed() = runTest {
        for (phase in listOf(CallPhase.INCOMING, CallPhase.CONNECTING, CallPhase.IN_CALL)) {
            val native = Presentation()
            val alerts = alerts(native)
            val call = Call("call-$phase")
            alerts.ringing(call)
            runCurrent()
            if (phase != CallPhase.INCOMING) {
                alerts.answer(CXAnswerCallAction(native.ids.single()))
                runCurrent()
                call.phase(phase)
                runCurrent()
            }
            alerts.reset()
            alerts.reset()
            runCurrent()
            assertIs<CallStatus.Ended>(call.state.value.status)
            assertEquals(1, call.hangups)
        }
    }

    @Test fun anActionCallKitGaveUpOnIsReported() = runTest {
        val log = com.lokalapps.sdk.core.testkit.RecordingLogger().also { com.lokalapps.sdk.core.logging.Log.setLogger(it) }
        try {
            val native = Presentation()
            val alerts = alerts(native)
            alerts.ringing(Call("slow"))
            runCurrent()
            alerts.timedOut(CXAnswerCallAction(native.ids.single()))
            val report = log.entries.single { it.level == com.lokalapps.sdk.core.testkit.RecordingLogger.Level.NON_FATAL }
            assertEquals("callkit_action_timed_out", report.extras["event"])
            assertEquals("CXAnswerCallAction", report.extras["action"])
            assertEquals("slow", report.extras["call_id"])
        } finally {
            com.lokalapps.sdk.core.logging.Log.setLogger(null)
        }
    }

    @Test fun resetLeavesACallAlreadyHandedBackToTheAppAlone() = runTest {
        val native = Presentation()
        val alerts = alerts(native)
        val call = Call("app-answer")
        alerts.ringing(call)
        runCurrent()
        call.phase(CallPhase.CONNECTING)
        runCurrent()
        alerts.reset()
        runCurrent()
        assertEquals(0, call.rejects + call.hangups)
        assertIs<CallStatus.Ongoing>(call.state.value.status)
    }

    @Test fun aPendingPushCannotRingAfterResetOrLateReportCompletion() = runTest {
        val native = Presentation(completeReports = false)
        val alerts = alerts(native)
        alerts.ringPushed(CallPush(CallPushAction.RING, "pending", CallingProvider.AGORA,
            expiresAt = (NSDate().timeIntervalSince1970 * 1000).toLong() + 60_000), expired = false)
        alerts.answer(CXAnswerCallAction(native.ids.single()))
        alerts.reset()
        native.reports.single()(null)
        val call = Call("pending")
        alerts.ringing(call)
        runCurrent()
        assertEquals(1, call.rejects)
        assertEquals(0, call.accepts)
        assertEquals(1, native.ids.size, "A reset push must not get a fresh presentation")
    }

    @Test fun aRepeatedResetPushIsReportedAndEndedWithoutAnotherAnswerableCall() = runTest {
        val native = Presentation(completeReports = false)
        val alerts = alerts(native)
        val push = CallPush(CallPushAction.RING, "repeated", CallingProvider.AGORA,
            expiresAt = (NSDate().timeIntervalSince1970 * 1000).toLong() + 60_000)
        alerts.ringPushed(push, expired = false)
        alerts.reset()
        alerts.ringPushed(push, expired = false)
        assertEquals(2, native.ids.size, "Every VoIP push must still be reported to CallKit")
        native.reports[1](null)
        assertEquals(listOf(native.ids[1]), native.ended)
        alerts.answer(CXAnswerCallAction(native.ids[1]))
        native.reports[0](null)
        val call = Call("repeated")
        alerts.ringing(call)
        runCurrent()
        assertEquals(0, call.accepts)
        assertEquals(1, call.rejects)
        assertEquals(2, native.ids.size)
        assertEquals(listOf(native.ids[1]), native.ended, "The old report completion cannot revive its reset presentation")
    }

    @Test fun anAnswerWaitingForTheMicrophoneLosesToReset() = runTest {
        val native = Presentation()
        val alerts = alerts(native)
        val call = Call("permission").apply { acceptGate = CompletableDeferred() }
        alerts.ringing(call)
        val answer = Answer(native.ids.single())
        alerts.answer(answer)
        runCurrent()
        alerts.reset()
        runCurrent()
        assertNotNull(call.acceptGate).complete(Unit)
        runCurrent()
        assertEquals(0, call.accepts)
        assertEquals(1, call.hangups)
        assertIs<CallStatus.Ended>(call.state.value.status)
        assertTrue(answer.replied, "CallKit gets an answer to every action")
    }

    @Test fun anAnswerIsRepliedToWhenItsCallEndsMeanwhile() = runTest {
        val native = Presentation()
        val alerts = alerts(native)
        val call = Call("ended-while-answering").apply { acceptGate = CompletableDeferred() }
        alerts.ringing(call)
        runCurrent()
        val answer = Answer(native.ids.single())
        alerts.answer(answer)
        runCurrent()
        call.state.value = call.state.value.copy(status = CallStatus.Ended(CallEndReason.CANCELLED))
        runCurrent()
        assertNotNull(call.acceptGate).complete(Unit)
        runCurrent()
        assertTrue(answer.replied, "CallKit gets an answer to every action")
    }

    @Test fun aDroppedPushIsForgottenAfterItCouldNoLongerRing() = runTest {
        val native = Presentation()
        val alerts = alerts(native)
        alerts.ringPushed(CallPush(CallPushAction.RING, "dropped", CallingProvider.AGORA,
            expiresAt = (NSDate().timeIntervalSince1970 * 1000).toLong() + 60_000), expired = false)
        alerts.reset()
        advanceTimeBy(60_001)
        runCurrent()
        val call = Call("dropped")
        alerts.ringing(call)
        runCurrent()
        assertEquals(0, call.rejects, "A forgotten call rings as usual")
        assertEquals(2, native.ids.size)
    }

    private fun TestScope.alerts(native: Presentation) = IosCallAlerts(
        scope = backgroundScope, suppliedPresentation = native, onSimulator = false,
        inForeground = { false }, options = { CallingOptions() },
    )

    /**
     * Records the reply. An action made outside a CallKit transaction doesn't set its own `complete`, and CallKit's
     * own reply copies the action, which a Kotlin subclass can't survive, so this one only records it.
     */
    private class Answer(uuid: NSUUID) : CXAnswerCallAction(uuid) {
        var replied = false
        override fun fulfill() { replied = true }
        override fun fail() { replied = true }
    }

    private class Presentation(private val completeReports: Boolean = true) : CallKitPresentation {
        val ids = mutableListOf<NSUUID>()
        val reports = mutableListOf<(NSError?) -> Unit>()
        val ended = mutableListOf<NSUUID>()
        override fun configure(look: CallKitLook) {}
        override fun incoming(uuid: NSUUID, update: CXCallUpdate, completion: (NSError?) -> Unit) {
            ids += uuid
            reports += completion
            if (completeReports) completion(null)
        }
        override fun ended(uuid: NSUUID, reason: CXCallEndedReason) { ended += uuid }
        override fun update(uuid: NSUUID, update: CXCallUpdate) {}
        override fun start(uuid: NSUUID, handle: platform.CallKit.CXHandle, completion: (NSError?) -> Unit) {}
        override fun connecting(uuid: NSUUID) {}
        override fun connected(uuid: NSUUID) {}
        override fun mute(uuid: NSUUID, muted: Boolean, completion: (NSError?) -> Unit) {}
        override fun hold(uuid: NSUUID, onHold: Boolean, completion: (NSError?) -> Unit) {}
    }

    private class Call(id: String) : CallHandle {
        override val context = CallContext(id, com.lokalapps.sdk.calling.Call(CallingProvider.AGORA, JsonObject(emptyMap())), CallDirection.INCOMING)
        override val state = MutableStateFlow(CallState(CallStatus.Ongoing(CallPhase.INCOMING)))
        override val microphone = object : CallMicrophone {
            override suspend fun setMuted(muted: Boolean) = CommandResult.Accepted
            override suspend fun toggle() = CommandResult.Accepted
        }
        override val audio = object : CallAudio {
            override suspend fun select(route: AudioRoute) = CommandResult.Accepted
        }
        var acceptGate: CompletableDeferred<Unit>? = null
        var accepts = 0
        var rejects = 0
        var hangups = 0
        fun phase(phase: CallPhase) { state.value = state.value.copy(status = CallStatus.Ongoing(phase)) }
        override suspend fun accept(): CommandResult {
            acceptGate?.await()
            // Like the SDK's call: a call that ended meanwhile can't be answered.
            if (state.value.status !is CallStatus.Ongoing) return CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "The call ended."))
            accepts++
            phase(CallPhase.CONNECTING)
            return CommandResult.Accepted
        }
        override suspend fun reject(): CommandResult {
            rejects++
            state.value = state.value.copy(status = CallStatus.Ended(CallEndReason.DECLINED))
            return CommandResult.Accepted
        }
        override suspend fun hangup(): CommandResult {
            hangups++
            state.value = state.value.copy(status = CallStatus.Ended(CallEndReason.LOCAL_HANGUP))
            return CommandResult.Accepted
        }
    }
}
