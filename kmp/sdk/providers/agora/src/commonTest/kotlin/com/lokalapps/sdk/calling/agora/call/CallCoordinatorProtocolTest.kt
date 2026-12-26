package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.agora.common.*
import com.lokalapps.sdk.calling.agora.signaling.*

import com.lokalapps.sdk.calling.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import com.lokalapps.sdk.core.testkit.RecordingLogger
import com.lokalapps.sdk.core.testkit.runSdkTest
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CallCoordinatorProtocolTest : CallCoordinatorTestBase() {
    @Test fun malformedExpiredAndUnsupportedVersionInvitationsAreIgnored() = runTest {
        val (s,b) = ready()
        b.events.onMessage("1002","garbage")
        b.events.onMessage("1002",message(SignalAction.INVITE,id=""))
        b.events.onMessage("1002",message(SignalAction.INVITE,expires=999))
        b.events.onMessage("1002",message(SignalAction.INVITE,version=2)); runCurrent()
        assertNull(s.state.value.active)
        assertTrue(b.sent.isEmpty())
    }

    @Test fun ignoredMessagesAreLoggedWithReasonSenderAndContent() = runSdkTest { log ->
        val (s, b) = ready()
        b.events.onMessage("1002", "secret-garbage")
        b.events.onMessage("1002", message(SignalAction.INVITE, "secret-id", version = 2))
        b.events.onMessage("1002", message(SignalAction.INVITE, "secret-id", expires = 999))
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1004", "secret-channel"))); val id = assertNotNull(s.state.value.active).callId
        b.events.onMessage("1009", message(SignalAction.END, id, channel = "secret-channel")); runCurrent()
        // None of these should happen, so each is reported as a non-fatal, with what was received.
        val reports = log.entries.filter { it.level == RecordingLogger.Level.NON_FATAL }
        assertEquals(listOf(
            "Ignored call message: unreadable, unsupported version or missing call ID, sender=1002, body=secret-garbage",
            "Ignored call message: unreadable, unsupported version or missing call ID, sender=1002",
            "Ignored invitation: expired or dated too far ahead, sender=1002, callId=secret-id, expiresAt=999",
            "Ignored reply: not from this call's peer, sender=1009, callId=$id, action=END, channel=secret-channel",
        ), reports.map { it.message.substringAfter("] ").substringBefore(", body={") })
        assertEquals(listOf("unreadable_call_message", "unreadable_call_message", "invitation_out_of_time", "reply_from_stranger"),
            reports.map { it.extras["event"] })
        assertEquals("secret-garbage", reports.first().extras["body"])
        assertTrue(reports.all { it.extras["provider"] == "agora" })
    }

    @Test fun anyUserCanRingButOnlyTheCallsPeerCanAnswerOrEndIt() = runTest {
        val (s,b) = ready()
        b.events.onMessage("1009", message(SignalAction.INVITE, "stranger")); runCurrent()
        assertEquals("1009", s.state.value.active?.peerId)
        s.reject("stranger"); runCurrent()
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1004", "first"))); val id = assertNotNull(s.state.value.active).callId
        b.events.onMessage("1009", message(SignalAction.END, id)); b.events.onMessage("1009", message(SignalAction.ACCEPT, id)); runCurrent()
        assertEquals(CallPhase.OUTGOING, s.state.value.active?.phase)
        b.events.onMessage("1004", message(SignalAction.ACCEPT, id)); runCurrent()
        assertEquals(listOf(id), b.joined)
    }

    @Test fun incomingCallsUseRequestedChannelAndFinishedCallsDoNotRingAgain() = runTest {
        val (s,b) = ready()
        b.events.onMessage("1003",message(SignalAction.INVITE,channel="second")); runCurrent()
        assertEquals("second",s.providerState.value.active?.channel)
        s.reject("incoming"); assertEquals(SignalAction.REJECT,b.sent.last().action)
        b.events.onMessage("1003",message(SignalAction.INVITE,channel="second")); runCurrent()
        assertNull(s.state.value.active)
    }

    @Test fun cancelBeforeInviteSuppressesRinging() = runTest {
        val (s,b) = ready(); b.events.onMessage("1002",message(SignalAction.END)); b.events.onMessage("1002",message(SignalAction.INVITE)); runCurrent(); assertNull(s.state.value.active)
    }

    @Test fun remoteEndReasonsAreMappedAndUnknownReasonsStayUnknown() = runTest {
        val (s, b) = ready()
        val mappings = listOf(
            CallEndReason.LOCAL_HANGUP.name to CallEndReason.REMOTE_HANGUP,
            CallEndReason.CANCELLED.name to CallEndReason.CANCELLED,
            CallEndReason.NO_ANSWER.name to CallEndReason.NO_ANSWER,
            CallEndReason.DECLINED.name to CallEndReason.DECLINED,
            CallEndReason.BUSY.name to CallEndReason.BUSY,
            CallEndReason.REFUSED.name to CallEndReason.REFUSED,
            CallEndReason.ENDED_BY_SERVER.name to CallEndReason.ENDED_BY_SERVER,
            // The peer's app shut the SDK down.
            CallEndReason.DISPOSED.name to CallEndReason.REMOTE_HANGUP,
            CallEndReason.UNKNOWN.name to CallEndReason.UNKNOWN,
            CallEndReason.REMOTE_HANGUP.name to CallEndReason.UNKNOWN,
            "unrecognized-vendor-reason" to CallEndReason.UNKNOWN,
            null to CallEndReason.UNKNOWN,
        )
        for ((index, mapping) in mappings.withIndex()) {
            val id = "incoming-$index"
            b.events.onMessage("1002", message(SignalAction.INVITE, id)); runCurrent()
            assertNotNull(s.state.value.active)
            val signal = Signal(id, SignalAction.END, "first", 31_000, endReason = mapping.first)
            b.events.onMessage("1002", Json.encodeToString(signal)); runCurrent()
            assertNull(s.state.value.active)
            assertNull(s.state.value.error)
            assertEquals(mapping.second, s.state.value.lastEndReason)
        }
    }

    @Test fun aCallCoreEndsTellsTheOtherPhoneWhy() = runTest {
        val (s, b) = ready()
        val refused = accepted(s, b)
        assertIs<CommandResult.Accepted>(s.end(refused, CallEndReason.REFUSED)); runCurrent()
        assertEquals(SignalAction.END, b.sent.last().action)
        assertEquals("REFUSED", b.sent.last().endReason)
        assertEquals(CallEndReason.REFUSED, s.state.value.lastEndReason)
        assertFalse(b.engine)

        val failed = accepted(s, b)
        val error = CallingError(CallingErrorCode.TIMEOUT, "The accept check timed out.")
        assertIs<CommandResult.Accepted>(s.end(failed, null, error)); runCurrent()
        assertEquals("UNKNOWN", b.sent.last().endReason)
        assertEquals(error, s.state.value.error)
        assertEquals(CallingErrorCode.INVALID_STATE, assertIs<CommandResult.Rejected>(s.end(failed, CallEndReason.REFUSED)).error.code)
    }

    @Test fun theInvitationCarriesTheCallTypeAndHowToShowTheCaller() = runTest {
        val (s, b) = ready()
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first", caller = Caller("Me", "https://example.com/me.png"))))
        val invite = b.sent.last()
        assertEquals(SignalAction.INVITE, invite.action)
        assertEquals("audio", invite.callType); assertEquals("Me", invite.title); assertEquals("https://example.com/me.png", invite.imageUrl)
        // Only the invitation carries them.
        s.hangup(invite.callId); runCurrent()
        assertEquals(SignalAction.END, b.sent.last().action)
        assertNull(b.sent.last().callType); assertNull(b.sent.last().title); assertNull(b.sent.last().imageUrl)
    }

    @Test fun anInvitationsCallerReachesTheCall() = runTest {
        val (s, b) = ready()
        b.events.onMessage("1002", Json.encodeToString(Signal("theirs", SignalAction.INVITE, "first", 31_000, callType = "audio", title = "Asha", imageUrl = "https://example.com/a.png"))); runCurrent()
        val ringing = assertNotNull(s.state.value.active)
        assertEquals(CallPhase.INCOMING, ringing.phase)
        assertEquals(Caller("Asha", "https://example.com/a.png"), ringing.caller)
        assertEquals(Caller("Asha", "https://example.com/a.png"), ringing.toProviderContext().caller)
    }

    @Test fun anInvitationOfATypeThisSdkDoesNotMakeIsEndedWithoutRinging() = runTest {
        val (s, b) = ready()
        b.events.onMessage("1002", Json.encodeToString(Signal("video-call", SignalAction.INVITE, "first", 31_000, callType = "video"))); runCurrent()
        assertNull(s.state.value.active)
        assertEquals(Signal("video-call", SignalAction.END, "first", 31_000, endReason = CallEndReason.UNREACHABLE.name), b.sent.last())
        assertEquals("1002", b.sentTo.last())
    }

    @Test fun everyMessageOfACallUsesVersion1() = runTest {
        val (s, b) = ready()
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first"))); val id = assertNotNull(s.state.value.active).callId
        assertIs<CommandResult.Accepted>(s.hangup(id)); runCurrent()
        assertEquals(listOf(SignalAction.INVITE, SignalAction.END), b.sent.map { it.action })
        assertTrue(b.sent.all { it.version == 1 })
        // Replies to an invitation use the caller's version.
        b.events.onMessage("1002", message(SignalAction.INVITE, "incoming-v1", version = 1)); runCurrent()
        assertIs<CommandResult.Accepted>(s.accept("incoming-v1")); runCurrent()
        assertEquals(SignalAction.ACCEPT, b.sent.last().action)
        assertEquals(1, b.sent.last().version)
    }

    @Test fun largestAgoraIdentityStillProducesAReadableMessage() = runTest {
        val (s,b) = ready(config.copy(uid = UInt.MAX_VALUE))
        s.startCall(AgoraCallRequest(nextCallId(), "1002", "first"))
        val signal=b.sent.first()
        assertNotNull(CallProtocol().decode(Json.encodeToString(signal)))
    }

    @Test fun anEndFromSomeoneElseBeforeTheInviteDoesNotStopTheCallRinging() = runTest {
        val (s, b) = ready()
        // Anyone logged in can send an END for a call ID. Only the caller's own counts against its invitation.
        b.events.onMessage("1009", message(SignalAction.END)); b.events.onMessage("1002", message(SignalAction.INVITE)); runCurrent()
        assertEquals("1002", s.state.value.active?.peerId)
        // The call then goes on as usual: its own peer can end it.
        b.events.onMessage("1002", message(SignalAction.END)); runCurrent()
        assertNull(s.state.value.active)
    }

    @Test fun anEndFromSomeoneElseDoesNotUndoTheCallersOwnEarlyEnd() = runTest {
        val (s, b) = ready()
        // The caller cancelled before its invitation arrived. Another user's END for the same ID changes nothing.
        b.events.onMessage("1002", message(SignalAction.END)); b.events.onMessage("1009", message(SignalAction.END))
        b.events.onMessage("1002", message(SignalAction.INVITE)); runCurrent()
        assertNull(s.state.value.active)
    }

    /** A session with the SDK's own clock allowance, on a phone whose clock says [wall]. */
    private suspend fun TestScope.readyAt(wall: Long) = ready(AgoraConnectionConfig(1001u, credentials), clock = object : CallClock {
        override fun wallMillis() = wall
        override fun elapsedMillis() = testScheduler.currentTime
    })

    @Test fun aPhoneWhoseClockIsAMinuteSlowStillRings() = runSdkTest { _ ->
        val (s, b) = readyAt(200_000)
        // Dated 30 s ahead by a clock a minute ahead of this phone's.
        b.events.onMessage("1002", message(SignalAction.INVITE, "slow", expires = 290_000)); runCurrent()
        assertEquals(CallPhase.INCOMING, assertNotNull(s.state.value.active).phase)
    }

    @Test fun aPhoneWhoseClockIsAMinuteFastStillRings() = runSdkTest { _ ->
        val (s, b) = readyAt(200_000)
        // Dated 30 s ahead by a clock a minute behind this phone's.
        b.events.onMessage("1002", message(SignalAction.INVITE, "fast", expires = 170_000)); runCurrent()
        assertEquals(CallPhase.INCOMING, assertNotNull(s.state.value.active).phase)
    }

    @Test fun anInvitationFurtherOutOfTimeThanAnyClockWouldBeIsIgnored() = runSdkTest { log ->
        val (s, b) = readyAt(200_000)
        b.events.onMessage("1002", message(SignalAction.INVITE, "old", expires = 139_000)); runCurrent()
        b.events.onMessage("1002", message(SignalAction.INVITE, "far", expires = 321_000)); runCurrent()
        assertNull(s.state.value.active)
        assertEquals(listOf("invitation_out_of_time", "invitation_out_of_time"),
            log.entries.filter { it.level == RecordingLogger.Level.NON_FATAL }.map { it.extras["event"] })
    }
}
