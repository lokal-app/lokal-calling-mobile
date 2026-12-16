package com.lokalapps.sdk.calling

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CallingRuntimeMicrophoneTest : CallingRuntimeTestBase() {
    @Test fun withPermissionACallStartsWithoutAsking() = runTest {
        val s = setup()
        s.runtime.call(request()); runCurrent()
        assertEquals(0, s.microphone.prompts)
        assertEquals(1, s.provider.started.size)
    }

    @Test fun withoutPermissionCallingAsksFirstAndStartsIfAllowed() = runTest {
        val s = setup(microphoneAllowed = false)
        val call = s.runtime.call(request()); runCurrent()
        // The prompt is showing: the call is still preparing and the provider hasn't got it.
        assertTrue(s.microphone.promptShowing)
        assertEquals(CallPhase.PREPARING, call.phase)
        assertTrue(s.provider.started.isEmpty())
        s.microphone.answer(allow = true); runCurrent()
        assertEquals(1, s.provider.started.size)
        assertIs<CallStatus.Ongoing>(call.status)
    }

    @Test fun refusingTheMicrophoneFailsTheCallBeforeItStarts() = runTest {
        val s = setup(microphoneAllowed = false)
        val call = s.runtime.call(request()); runCurrent()
        s.microphone.answer(allow = false); runCurrent()
        assertEquals(CallingErrorCode.PERMISSION_REQUIRED, assertIs<CallStatus.Failed>(call.status).error.code)
        assertTrue(s.provider.started.isEmpty())
        assertTrue(s.audio.log.isEmpty())
        assertIs<CallingEvent.CallFailed>(s.events.last())
    }

    @Test fun hangingUpWhileThePromptShowsCancelsTheCall() = runTest {
        val s = setup(microphoneAllowed = false)
        val call = s.runtime.call(request()); runCurrent()
        call.hangup(); runCurrent()
        s.microphone.answer(allow = true); runCurrent()
        assertEquals(CallEndReason.CANCELLED, assertIs<CallStatus.Ended>(call.status).reason)
        assertTrue(s.provider.started.isEmpty())
    }

    @Test fun shutdownEndsACallWaitingForThePrompt() = runTest {
        for (allow in listOf(true, false)) {
            val s = setup(microphoneAllowed = false)
            val call = s.runtime.call(request()); runCurrent()
            assertTrue(s.microphone.promptShowing)
            s.runtime.shutdown(); runCurrent()
            assertEquals(CallEndReason.DISPOSED, assertIs<CallStatus.Ended>(call.status).reason)
            assertEquals(1, s.events.count { it is CallingEvent.CallEnded && it.callId == call.callId })
            // The app uses the SDK again before the user answers the old prompt.
            s.connectAgain(); runCurrent()
            s.microphone.answer(allow); runCurrent()
            assertEquals(CallEndReason.DISPOSED, assertIs<CallStatus.Ended>(call.status).reason, "allow=$allow")
            assertTrue(s.provider.started.isEmpty(), "allow=$allow")
            assertEquals(1, s.events.count { it.callId == call.callId }, "allow=$allow")
        }
    }

    @Test fun aCallAfterShutdownSharesTheOldPromptsAnswer() = runTest {
        val s = setup(microphoneAllowed = false)
        val old = s.runtime.call(request("old")); runCurrent()
        s.runtime.shutdown(); runCurrent()
        s.connectAgain(); runCurrent()
        // The old prompt still shows, so the new call waits for its answer instead of asking again.
        val new = s.runtime.call(request("new")); runCurrent()
        s.microphone.answer(allow = true); runCurrent()
        assertEquals(CallEndReason.DISPOSED, assertIs<CallStatus.Ended>(old.status).reason)
        assertEquals(CallPhase.OUTGOING, new.phase)
        assertEquals(listOf("new"), s.provider.started.map { it.context.callId })
        assertEquals(1, s.microphone.prompts)
    }

    @Test fun answeringWithoutPermissionAsksFirst() = runTest {
        val s = setup(microphoneAllowed = false); runCurrent()
        val invitation = assertNotNull(s.provider.invite()); runCurrent()
        val call = assertNotNull(s.runtime.currentCall.value)
        val result = async { call.accept() }; runCurrent()
        assertTrue(s.microphone.promptShowing)
        assertEquals(CallPhase.INCOMING, invitation.phase)
        s.microphone.answer(allow = true); runCurrent()
        assertIs<CommandResult.Accepted>(result.await())
        assertEquals(CallPhase.IN_CALL, invitation.phase)
    }

    @Test fun refusingTheMicrophoneWhenAnsweringDeclinesTheCall() = runTest {
        val s = setup(microphoneAllowed = false); runCurrent()
        val invitation = assertNotNull(s.provider.invite()); runCurrent()
        val call = assertNotNull(s.runtime.currentCall.value)
        val result = async { call.accept() }; runCurrent()
        s.microphone.answer(allow = false); runCurrent()
        assertEquals(CallingErrorCode.PERMISSION_REQUIRED, assertIs<CommandResult.Rejected>(result.await()).error.code)
        assertEquals(CallingErrorCode.PERMISSION_REQUIRED, assertIs<CallStatus.Failed>(call.status).error.code)
        // The caller sees the call declined.
        assertEquals(RejectReason.DECLINED, invitation.lastRejectReason)
        assertTrue(s.audio.log.isEmpty())
    }

    @Test fun theCallerGivingUpDuringThePromptLeavesTheirOutcome() = runTest {
        val s = setup(microphoneAllowed = false); runCurrent()
        val invitation = assertNotNull(s.provider.invite()); runCurrent()
        val call = assertNotNull(s.runtime.currentCall.value)
        val result = async { call.accept() }; runCurrent()
        invitation.ended(CallEndReason.REMOTE_HANGUP); runCurrent()
        s.microphone.answer(allow = false); runCurrent()
        assertEquals(CallingErrorCode.INVALID_STATE, assertIs<CommandResult.Rejected>(result.await()).error.code)
        assertEquals(CallEndReason.REMOTE_HANGUP, assertIs<CallStatus.Ended>(call.status).reason)
        assertNull(invitation.lastRejectReason)
    }

    @Test fun aBlockedMicrophoneFailsCallsWithoutAPrompt() = runTest {
        val s = setup(microphoneAllowed = false)
        s.microphone.blocked = true
        val call = s.runtime.call(request()); runCurrent()
        assertEquals(CallingErrorCode.PERMISSION_REQUIRED, assertIs<CallStatus.Failed>(call.status).error.code)
        assertEquals(0, s.microphone.prompts)
        assertTrue(s.provider.started.isEmpty())
        // Answering an incoming call fails the same way, and the caller sees it declined.
        val invitation = assertNotNull(s.provider.invite("incoming")); runCurrent()
        val incoming = assertNotNull(s.runtime.currentCall.value)
        val refused = assertIs<CommandResult.Rejected>(incoming.accept())
        assertEquals(CallingErrorCode.PERMISSION_REQUIRED, refused.error.code)
        assertEquals(RejectReason.DECLINED, invitation.lastRejectReason)
    }

    @Test fun aMicrophoneTheAppIsntSetUpForFailsCallsAsMisconfiguredWithoutAPrompt() = runTest {
        val s = setup(microphoneAllowed = false)
        s.microphone.unavailable = true
        val call = s.runtime.call(request()); runCurrent()
        assertEquals(CallingErrorCode.INVALID_CONFIGURATION, assertIs<CallStatus.Failed>(call.status).error.code)
        assertEquals(0, s.microphone.prompts)
        assertTrue(s.provider.started.isEmpty())
        val invitation = assertNotNull(s.provider.invite("incoming")); runCurrent()
        val incoming = assertNotNull(s.runtime.currentCall.value)
        assertEquals(CallingErrorCode.INVALID_CONFIGURATION, assertIs<CommandResult.Rejected>(incoming.accept()).error.code)
        assertEquals(RejectReason.DECLINED, invitation.lastRejectReason)
    }

    @Test fun refusedForGoodAtThePromptFailsTheCallLikeAnyRefusal() = runTest {
        val s = setup(microphoneAllowed = false)
        val call = s.runtime.call(request()); runCurrent()
        s.microphone.answer(allow = false, forGood = true); runCurrent()
        assertEquals(CallingErrorCode.PERMISSION_REQUIRED, assertIs<CallStatus.Failed>(call.status).error.code)
        assertEquals(1, s.microphone.prompts)
    }

    @Test fun aCallThatHasToAskIsReported() = runTest {
        val log = com.lokalapps.sdk.core.testkit.RecordingLogger().also { com.lokalapps.sdk.core.logging.Log.setLogger(it) }
        try {
            val s = setup(microphoneAllowed = false)
            val call = s.runtime.call(request()); runCurrent()
            val report = log.entries.single { it.level == com.lokalapps.sdk.core.testkit.RecordingLogger.Level.NON_FATAL }
            assertEquals("microphone_not_ready", report.extras["event"])
            assertEquals("call", report.extras["command"])
            assertEquals(call.callId, report.extras["call_id"])
            s.microphone.answer(allow = true); runCurrent()
            // Allowed already: nothing to report.
            s.runtime.call(request()); runCurrent()
            assertEquals(1, log.entries.count { it.level == com.lokalapps.sdk.core.testkit.RecordingLogger.Level.NON_FATAL })
            // Unavailable: Core reports what the app's build lacks, and asking earlier wouldn't have helped.
            s.microphone.unavailable = true
            s.runtime.call(request()); runCurrent()
            assertEquals(1, log.entries.count { it.level == com.lokalapps.sdk.core.testkit.RecordingLogger.Level.NON_FATAL })
        } finally {
            com.lokalapps.sdk.core.logging.Log.setLogger(null)
        }
    }
}
