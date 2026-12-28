package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.agora.*
import com.lokalapps.sdk.calling.agora.signaling.*
import com.lokalapps.sdk.calling.agora.common.*

import com.lokalapps.sdk.calling.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CallCoordinatorPushTest : CallCoordinatorTestBase() {
    @Test fun whenAPushWakesTheCalleeTheCallKeepsRingingUntilTheyAnswer() = runTest {
        val (s, b) = ready()
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first"))); val id = assertNotNull(s.state.value.active).callId
        val sent = b.sent.size
        b.events.onPublished("$id:invite", AgoraErrors.signalingFailed("Signaling publication failed.", "-11033")); runCurrent()
        assertEquals(CallPhase.OUTGOING, s.state.value.active?.phase)
        assertEquals(sent, b.sent.size)
        // Their app woke, connected and answered.
        b.events.onMessage("1002", message(SignalAction.ACCEPT, id)); runCurrent()
        assertEquals(id, b.joined.last())
    }

    @Test fun theCallerAnswersEndToRingingOrAcceptForACallItDoesNotHave() = runTest {
        val (s, b) = ready()
        // Never known here, say its app restarted: the caller isn't calling, so CANCELLED.
        b.events.onMessage("1003", message(SignalAction.RINGING, "ghost")); runCurrent()
        assertEquals(Signal("ghost", SignalAction.END, "first", 31_000, endReason = CallEndReason.CANCELLED.name), b.sent.last())
        assertEquals("1003", b.sentTo.last())
        // Ended here: the reason the other phone was first told.
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first"))); val id = assertNotNull(s.state.value.active).callId
        advanceTimeBy(30_001); runCurrent()
        assertEquals(CallEndReason.NO_ANSWER.name, b.sent.last().endReason)
        val before = b.sent.size
        b.events.onMessage("1002", message(SignalAction.ACCEPT, id)); runCurrent()
        assertEquals(before + 1, b.sent.size)
        assertEquals(SignalAction.END, b.sent.last().action)
        assertEquals(CallEndReason.NO_ANSWER.name, b.sent.last().endReason)
        assertNull(s.state.value.active)
    }

    @Test fun aPushedCallTheCallerNoLongerHasStopsRingingAtOnce() = runTest {
        val (s, b) = ready()
        // Woken by the ring push; the cancel push was lost.
        s.ringFromPush("1002", pushed("ghost")); runCurrent()
        s.ringing("ghost"); runCurrent()
        assertEquals(SignalAction.RINGING, b.sent.last().action)
        b.events.onMessage("1002", Json.encodeToString(Signal("ghost", SignalAction.END, "first", 31_000, endReason = CallEndReason.CANCELLED.name))); runCurrent()
        assertNull(s.state.value.active)
        assertEquals(CallEndReason.CANCELLED, s.state.value.lastEndReason)
    }

    @Test fun aCancelPushEndsTheRingWithItsReason() = runTest {
        val (s, _) = ready()
        s.ringFromPush("1002", pushed("taken")); runCurrent()
        assertEquals(CallPhase.INCOMING, s.state.value.active?.phase)
        // The backend rang several people, and another one answered.
        s.cancelFromPush("taken", CallEndReason.ANSWERED_ELSEWHERE); runCurrent()
        assertNull(s.state.value.active)
        assertEquals(CallEndReason.ANSWERED_ELSEWHERE, s.state.value.lastEndReason)
    }

    private val callerOffline = AgoraErrors.signalingFailed("Signaling publication failed.", "-11033")

    @Test fun aRingingCallStopsWhenTheCallerStaysUnreachable() = runTest {
        val (s, b) = ready()
        // Woken by a ring push, but the caller's app is gone too: nobody answers END.
        s.ringFromPush("1002", pushed("gone")); runCurrent()
        s.ringing("gone"); runCurrent()
        b.events.onPublished("gone:ringing", callerOffline); runCurrent()
        // Told again a little later, in case the caller was only reconnecting.
        assertEquals(CallPhase.INCOMING, s.state.value.active?.phase)
        val before = b.sent.size
        advanceTimeBy(3_001); runCurrent()
        assertEquals(listOf(SignalAction.RINGING), b.sent.drop(before).map { it.action })
        b.events.onPublished("gone:ringing", callerOffline); runCurrent()
        assertNull(s.state.value.active)
        assertEquals(CallEndReason.UNREACHABLE, s.state.value.lastEndReason)
        // Nobody to tell.
        assertEquals(before + 1, b.sent.size)
    }

    @Test fun aCallerBackInTimeKeepsTheCallRinging() = runTest {
        val (s, b) = ready()
        s.ringFromPush("1002", pushed("back")); runCurrent()
        s.ringing("back"); runCurrent()
        b.events.onPublished("back:ringing", callerOffline); runCurrent()
        advanceTimeBy(3_001); runCurrent()
        b.events.onPublished("back:ringing", null); runCurrent()
        assertEquals(CallPhase.INCOMING, s.state.value.active?.phase)
        // Other failures, such as this phone's own trouble, never stop the ring.
        b.events.onPublished("back:ringing", AgoraErrors.signalingFailed("Not logged in.", "-10001")); runCurrent()
        assertEquals(CallPhase.INCOMING, s.state.value.active?.phase)
    }

    @Test fun whenAPushWakesTheCalleeANoAnswerStillEndsTheCall() = runTest {
        val (s, b) = ready()
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first"))); val id = assertNotNull(s.state.value.active).callId
        b.events.onPublished("$id:invite", AgoraErrors.signalingFailed("Signaling publication failed.", "-11026")); runCurrent()
        assertNotNull(s.state.value.active)
        advanceTimeBy(30_001); runCurrent()
        assertEquals(CallEndReason.NO_ANSWER, s.state.value.lastEndReason)
    }

    @Test fun whenAPushWakesTheCalleeOtherInvitationFailuresStillFail() = runTest {
        val (s, b) = ready()
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first"))); val id = assertNotNull(s.state.value.active).callId
        b.events.onPublished("$id:invite", CallingError(CallingErrorCode.PROVIDER_FAILURE, "Message too large.", "-11010")); runCurrent()
        assertNull(s.state.value.active)
        assertEquals("-11010", s.state.value.error?.providerCode)
    }

    @Test fun aRingPushRingsLikeTheInvitation() = runTest {
        val (s, b) = ready()
        s.ringFromPush("1002", pushed("pushed")); runCurrent()
        val call = assertNotNull(s.state.value.active)
        assertEquals(CallPhase.INCOMING, call.phase)
        assertEquals("1002", call.peerId)
        assertEquals("User B", call.metadata?.get("caller_name")?.toString()?.trim('"'))
        // Answering tells the caller through Agora and joins the audio.
        assertIs<CommandResult.Accepted>(s.accept("pushed")); runCurrent()
        assertEquals(SignalAction.ACCEPT, b.sent.last().action)
        assertEquals("pushed", b.joined.last())
    }

    private var hostAsked = 0
    private val countingHost = CredentialSource { hostAsked++; buildJsonObject { put("rtc_token", "from-host") } }

    @Test fun aRingPushsAudioTokenIsUsedOnAnswerWithoutAskingTheHost() = runTest {
        val (s, b) = ready(credentials = countingHost)
        s.ringFromPush("1002", pushed("pushed"), "from-push"); runCurrent()
        assertIs<CommandResult.Accepted>(s.accept("pushed")); runCurrent()
        assertEquals("from-push", b.joinedTokens.last())
        assertEquals(0, hostAsked)
    }

    @Test fun aRingPushsAudioTokenReachesTheCallItsInvitationRangFirst() = runTest {
        val (s, b) = ready(credentials = countingHost)
        b.events.onMessage("1002", message(SignalAction.INVITE, "both")); runCurrent()
        assertEquals(CallPhase.INCOMING, s.state.value.active?.phase)
        s.ringFromPush("1002", pushed("both"), "from-push"); runCurrent()
        assertIs<CommandResult.Accepted>(s.accept("both")); runCurrent()
        assertEquals("from-push", b.joinedTokens.last())
        assertEquals(0, hostAsked)
    }

    @Test fun aRingPushsAudioTokenWaitsWithThePushForTheConnection() = runTest {
        val b = FakeBridge()
        val s = TestAgoraSession(b, backgroundScope, clock = object : CallClock {
            override fun wallMillis() = 1000 + testScheduler.currentTime
            override fun elapsedMillis() = testScheduler.currentTime
        }, credentials = countingHost, startOnSpeaker = { true })
        s.ringFromPush("1002", pushed("early"), "from-push"); runCurrent()
        assertIs<CommandResult.Accepted>(s.connect(config)); b.events.onReady(); runCurrent()
        assertIs<CommandResult.Accepted>(s.accept("early")); runCurrent()
        assertEquals("from-push", b.joinedTokens.last())
        assertEquals(0, hostAsked)
    }

    @Test fun aRingPushsAudioTokenAfterTheAnswerIsIgnored() = runTest {
        val (s, b) = ready(credentials = countingHost)
        b.events.onMessage("1002", message(SignalAction.INVITE, "answered")); runCurrent()
        assertIs<CommandResult.Accepted>(s.accept("answered")); runCurrent()
        assertEquals(listOf("from-host"), b.joinedTokens)
        s.ringFromPush("1002", pushed("answered"), "late-push"); runCurrent()
        assertEquals(listOf("from-host"), b.joinedTokens)
        assertEquals(CallPhase.CONNECTING, s.state.value.active?.phase)
    }

    @Test fun aRingPushBeforeConnectingRingsOnceConnected() = runTest {
        val b = FakeBridge()
        val s = TestAgoraSession(b, backgroundScope, clock = object : CallClock {
            override fun wallMillis() = 1000 + testScheduler.currentTime
            override fun elapsedMillis() = testScheduler.currentTime
        }, credentials = hostWithAudioToken, startOnSpeaker = { true })
        s.ringFromPush("1002", pushed("early")); runCurrent()
        assertNull(s.state.value.active)
        assertIs<CommandResult.Accepted>(s.connect(config)); b.events.onReady(); runCurrent()
        assertEquals("early", s.state.value.active?.callId)
    }

    @Test fun aPushALittlePastItsTimeStillRingsOnceConnectedAsOnAConnectedPhone() = runTest {
        val bridge = FakeBridge()
        // This phone's clock is 30 s fast: by it, the ring ended 30 s ago.
        val session = TestAgoraSession(bridge, backgroundScope, clock = object : CallClock {
            override fun wallMillis() = 61_000 + testScheduler.currentTime
            override fun elapsedMillis() = testScheduler.currentTime
        })
        session.ringFromPush("1002", pushed("fast-clock", expires = 31_000)); runCurrent()
        // With the default clock allowance, which the other tests set to zero.
        assertIs<CommandResult.Accepted>(session.connect(AgoraConnectionConfig(1001u, credentials))); bridge.events.onReady(); runCurrent()
        assertEquals("fast-clock", session.state.value.active?.callId)
    }

    @Test fun aPushPastTheClockAllowanceDoesNotWaitForTheConnection() = runTest {
        val bridge = FakeBridge()
        val session = TestAgoraSession(bridge, backgroundScope, clock = object : CallClock {
            override fun wallMillis() = 100_000 + testScheduler.currentTime
            override fun elapsedMillis() = testScheduler.currentTime
        })
        session.ringFromPush("1002", pushed("long-gone", expires = 31_000)); runCurrent()
        assertIs<CommandResult.Accepted>(session.connect(config)); bridge.events.onReady(); runCurrent()
        assertNull(session.state.value.active)
    }

    @Test fun aSixtySecondPushBeforeConnectingIsCappedByTheCalleesThirtySecondDefault() = runTest {
        val bridge = FakeBridge()
        val session = TestAgoraSession(bridge, backgroundScope, clock = object : CallClock {
            override fun wallMillis() = 1000 + testScheduler.currentTime
            override fun elapsedMillis() = testScheduler.currentTime
        })
        session.ringFromPush("1002", pushed("sixty-second-push", expires = 61_000)); runCurrent()
        assertIs<CommandResult.Accepted>(session.connect(config)); bridge.events.onReady(); runCurrent()
        assertEquals(CallPhase.INCOMING, session.state.value.active?.phase)
        advanceTimeBy(29_999); runCurrent()
        assertNotNull(session.state.value.active)
        advanceTimeBy(1); runCurrent()
        assertNull(session.state.value.active)
        assertEquals(CallEndReason.NO_ANSWER, session.state.value.lastEndReason)
        assertEquals(CallEndReason.NO_ANSWER.name, bridge.sent.last().endReason)
    }

    @Test fun aPushAndItsInvitationRingOnce() = runTest {
        val (s, b) = ready()
        s.ringFromPush("1002", pushed("both")); runCurrent()
        b.events.onMessage("1002", message(SignalAction.INVITE, "both")); runCurrent()
        assertEquals("both", s.state.value.active?.callId)
        assertTrue(b.sent.isEmpty())
        // The other order too.
        s.reject("both"); runCurrent()
        b.events.onMessage("1002", message(SignalAction.INVITE, "invitation-first")); runCurrent()
        val sent = b.sent.size
        s.ringFromPush("1002", pushed("invitation-first")); runCurrent()
        assertEquals("invitation-first", s.state.value.active?.callId)
        assertEquals(sent, b.sent.size)
    }

    @Test fun aRingPushForAFinishedOrExpiredCallDoesNotRing() = runTest {
        val (s, b) = ready()
        b.events.onMessage("1002", message(SignalAction.INVITE, "done")); runCurrent()
        s.reject("done"); runCurrent()
        s.ringFromPush("1002", pushed("done")); runCurrent()
        assertNull(s.state.value.active)
        s.ringFromPush("1002", pushed("expired", expires = 500)); runCurrent()
        assertNull(s.state.value.active)
    }

    @Test fun aCancelPushStopsTheRingingAndALateInvitationDoesNotRing() = runTest {
        val (s, b) = ready()
        s.ringFromPush("1002", pushed("cancelled")); runCurrent()
        s.cancelFromPush("cancelled"); runCurrent()
        assertNull(s.state.value.active)
        assertEquals(CallEndReason.CANCELLED, s.state.value.lastEndReason)
        // The caller already knows: nothing is sent.
        assertTrue(b.sent.isEmpty())
        b.events.onMessage("1002", message(SignalAction.INVITE, "cancelled")); runCurrent()
        assertNull(s.state.value.active)
    }

    @Test fun aCancelPushLeavesAnAnsweredCallAlone() = runTest {
        val (s, b) = ready()
        s.ringFromPush("1002", pushed("answered")); runCurrent()
        s.accept("answered"); runCurrent()
        s.cancelFromPush("answered"); runCurrent()
        assertEquals("answered", s.state.value.active?.callId)
        assertEquals(SignalAction.ACCEPT, b.sent.last().action)
    }

    @Test fun aCancelPushOrADisconnectDropsAPushStillWaitingToRing() = runTest {
        val b = FakeBridge()
        val s = TestAgoraSession(b, backgroundScope, clock = object : CallClock {
            override fun wallMillis() = 1000 + testScheduler.currentTime
            override fun elapsedMillis() = testScheduler.currentTime
        }, credentials = hostWithAudioToken, startOnSpeaker = { true })
        s.ringFromPush("1002", pushed("cancelled")); s.cancelFromPush("cancelled")
        s.ringFromPush("1002", pushed("logged-out")); s.dropPushes(); runCurrent()
        assertIs<CommandResult.Accepted>(s.connect(config)); b.events.onReady(); runCurrent()
        assertNull(s.state.value.active)
    }
    private fun TestScope.waitingSession(): TestAgoraSession = TestAgoraSession(FakeBridge(), backgroundScope, clock = object : CallClock {
        override fun wallMillis() = 1000 + testScheduler.currentTime
        override fun elapsedMillis() = testScheduler.currentTime
    })

    @Test fun pendingPushesExpireWithoutEverConnecting() = runTest {
        val s = waitingSession()
        s.ringFromPush("1002", pushed("short", expires = 2000)); runCurrent()
        assertEquals(1, s.pendingPushCount)
        advanceTimeBy(1000); runCurrent()
        assertEquals(0, s.pendingPushCount)
        // Past its time by more than the clock allowance: it doesn't wait at all.
        s.ringFromPush("1002", pushed("long-expired", expires = 2000 - RING_CLOCK_ALLOWANCE_MILLIS)); runCurrent()
        assertEquals(0, s.pendingPushCount)
        // Half a second past: this phone's clock may be fast, so it waits for what is left of the allowance.
        s.ringFromPush("1002", pushed("just-expired", expires = 1500)); runCurrent()
        assertEquals(1, s.pendingPushCount)
        advanceTimeBy(RING_CLOCK_ALLOWANCE_MILLIS - 500); runCurrent()
        assertEquals(0, s.pendingPushCount)
    }

    @Test fun pendingPushesStillExpireAfterTheConnectionCloses() = runTest {
        val s = waitingSession()
        s.ringFromPush("1002", pushed("short", expires = 2000)); runCurrent()
        assertIs<CommandResult.Accepted>(s.connect(config))
        // Closing cancels every timer: the pushes keep waiting, and must still expire.
        s.disconnect(); runCurrent()
        assertEquals(1, s.pendingPushCount)
        advanceTimeBy(1000); runCurrent()
        assertEquals(0, s.pendingPushCount)
    }

    @Test fun pendingPushesHaveAFixedCapacityAndUpdatesDoNotGrowIt() = runTest {
        val s = waitingSession()
        repeat(20) { s.ringFromPush("1002", pushed("push-$it")) }; runCurrent()
        assertEquals(20, s.pendingPushCount)
        s.ringFromPush("1002", pushed("push-0", expires = 61_000)); runCurrent()
        assertEquals(20, s.pendingPushCount)
        repeat(1000) { s.ringFromPush("1002", pushed("overflow-$it")) }; runCurrent()
        assertEquals(20, s.pendingPushCount)
        advanceTimeBy(60_000); runCurrent()
        assertEquals(0, s.pendingPushCount)
    }

    @Test fun updatingAPendingPushSurvivesItsOldExpiry() = runTest {
        val s = waitingSession()
        s.ringFromPush("1002", pushed("updated", expires = 2000)); runCurrent()
        advanceTimeBy(500)
        s.ringFromPush("1002", pushed("updated", expires = 4000)); runCurrent()
        advanceTimeBy(500); runCurrent()
        assertEquals(1, s.pendingPushCount)
        advanceTimeBy(2000); runCurrent()
        assertEquals(0, s.pendingPushCount)
    }

    @Test fun clearingAndDisposalReleasePendingPushes() = runTest {
        val s = waitingSession()
        s.ringFromPush("1002", pushed("cancelled")); s.cancelFromPush("cancelled"); runCurrent()
        assertEquals(0, s.pendingPushCount)
        s.ringFromPush("1002", pushed("dropped")); s.dropPushes(); runCurrent()
        assertEquals(0, s.pendingPushCount)
        s.ringFromPush("1002", pushed("disposed")); runCurrent()
        s.dispose(); runCurrent()
        assertEquals(0, s.pendingPushCount)
    }

    @Test fun overflowingPendingPushesEvictsTheOldestBeforeReady() = runTest {
        val bridge = FakeBridge()
        val s = TestAgoraSession(bridge, backgroundScope, clock = object : CallClock {
            override fun wallMillis() = 1000 + testScheduler.currentTime
            override fun elapsedMillis() = testScheduler.currentTime
        })
        val log = com.lokalapps.sdk.core.testkit.RecordingLogger().also { com.lokalapps.sdk.core.logging.Log.setLogger(it) }
        try {
            repeat(21) { s.ringFromPush("1002", pushed("push-$it")) }; runCurrent()
            val report = log.entries.single { it.level == com.lokalapps.sdk.core.testkit.RecordingLogger.Level.NON_FATAL }
            assertEquals("pending_pushes_dropped", report.extras["event"])
            assertEquals("push-0", report.extras["call_id"])
        } finally {
            com.lokalapps.sdk.core.logging.Log.setLogger(null)
        }
        s.connect(config); bridge.events.onReady(); runCurrent()
        assertEquals("push-1", s.state.value.active?.callId)
        assertEquals(0, s.pendingPushCount)
    }

    @Test fun pendingPushLifetimeRemainsBoundedAfterAWallClockRollback() = runTest {
        var wall = 1000L
        val s = TestAgoraSession(FakeBridge(), backgroundScope, clock = object : CallClock {
            override fun wallMillis() = wall
            override fun elapsedMillis() = testScheduler.currentTime
        })
        s.ringFromPush("1002", pushed("rollback", expires = 2000)); runCurrent()
        wall = -60_000
        advanceTimeBy(1000); runCurrent()
        assertEquals(0, s.pendingPushCount)
    }

    @Test fun readyDropsPendingPushesExpiredByAWallClockJump() = runTest {
        var wall = 1000L
        val bridge = FakeBridge()
        val s = TestAgoraSession(bridge, backgroundScope, clock = object : CallClock {
            override fun wallMillis() = wall
            override fun elapsedMillis() = testScheduler.currentTime
        })
        s.ringFromPush("1002", pushed("forward")); runCurrent()
        wall = 100_000
        s.connect(config); bridge.events.onReady(); runCurrent()
        assertEquals(0, s.pendingPushCount)
        assertNull(s.state.value.active)
    }

}
