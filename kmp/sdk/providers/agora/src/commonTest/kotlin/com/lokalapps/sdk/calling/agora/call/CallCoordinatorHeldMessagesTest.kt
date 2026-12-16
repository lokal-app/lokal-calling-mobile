package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.agora.AgoraErrors
import com.lokalapps.sdk.calling.agora.signaling.*

import com.lokalapps.sdk.calling.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

/** Agora refuses a message while its link is down (NOT_CONNECTED), so the SDK holds it until the link is back. */
@OptIn(ExperimentalCoroutinesApi::class)
class CallCoordinatorHeldMessagesTest : CallCoordinatorTestBase() {
    private val notConnected = AgoraErrors.signalingFailed("Signaling publication failed.", "-10025")

    @Test fun anAnswerWhileTheLinkIsDownIsSentOnceItsBack() = runTest {
        val (s, b) = ready()
        b.events.onMessage("1002", message(SignalAction.INVITE)); runCurrent()
        // Answer brings the app to the front, and the link drops with NETWORK_CHANGE.
        b.events.onSignalingReconnecting(); runCurrent()
        val before = b.sent.size
        assertIs<CommandResult.Accepted>(s.accept("incoming")); runCurrent()
        assertEquals(before, b.sent.size)
        assertNull(s.state.value.error)
        assertNotNull(s.state.value.active)
        b.events.onReady(); runCurrent()
        assertEquals(SignalAction.ACCEPT, b.sent.drop(before).first().action)
        assertEquals("1002", b.sentTo[before])
        assertNotNull(s.state.value.active)
    }

    @Test fun anAnswerRefusedBecauseTheLinkJustDroppedIsSentAgain() = runTest {
        val (s, b) = ready()
        b.events.onMessage("1002", message(SignalAction.INVITE)); runCurrent()
        assertIs<CommandResult.Accepted>(s.accept("incoming")); runCurrent()
        assertEquals(SignalAction.ACCEPT, b.sent.last().action)
        val before = b.sent.size
        // Agora's refusal can come before its link event.
        b.events.onPublished("incoming:accept", notConnected); runCurrent()
        assertNull(s.state.value.error)
        assertNotNull(s.state.value.active)
        b.events.onSignalingReconnecting(); b.events.onReady(); runCurrent()
        assertEquals(SignalAction.ACCEPT, b.sent.drop(before).first().action)
        assertNotNull(s.state.value.active)
    }

    @Test fun heldMessagesGoOutInOrder() = runTest {
        val (s, b) = ready()
        b.events.onMessage("1002", message(SignalAction.INVITE)); runCurrent()
        b.events.onSignalingReconnecting(); runCurrent()
        val before = b.sent.size
        assertIs<CommandResult.Accepted>(s.accept("incoming")); runCurrent()
        assertIs<CommandResult.Accepted>(s.hangup("incoming")); runCurrent()
        assertEquals(before, b.sent.size)
        b.events.onReady(); runCurrent()
        assertEquals(listOf(SignalAction.ACCEPT, SignalAction.END), b.sent.drop(before).map { it.action })
    }

    @Test fun heldMessagesAreDroppedWhenTheConnectionCloses() = runTest {
        val (s, b) = ready()
        b.events.onMessage("1002", message(SignalAction.INVITE)); runCurrent()
        b.events.onSignalingReconnecting(); runCurrent()
        val before = b.sent.size
        assertIs<CommandResult.Accepted>(s.accept("incoming")); runCurrent()
        assertIs<CommandResult.Accepted>(s.disconnect()); runCurrent()
        // The old link's events no longer count, and nothing held goes out.
        b.events.onReady(); runCurrent()
        assertEquals(before, b.sent.size)
    }

    @Test fun otherSendFailuresStillEndTheCall() = runTest {
        val (s, b) = ready()
        b.events.onMessage("1002", message(SignalAction.INVITE)); runCurrent()
        assertIs<CommandResult.Accepted>(s.accept("incoming")); runCurrent()
        b.events.onPublished("incoming:accept", AgoraErrors.signalingFailed("Signaling publication failed.", "-11001")); runCurrent()
        assertNull(s.state.value.active)
        assertEquals("-11001", s.state.value.error?.providerCode)
    }

    @Test fun anAnswerRefusedAfterTheLinkIsBackIsSentAgainAtOnce() = runTest {
        val (s, b) = ready()
        b.events.onMessage("1002", message(SignalAction.INVITE)); runCurrent()
        assertIs<CommandResult.Accepted>(s.accept("incoming")); runCurrent()
        // The link dropped and came back while the answer was on its way. Agora's refusal comes last.
        b.events.onSignalingReconnecting(); b.events.onReady(); runCurrent()
        val before = b.sent.size
        b.events.onPublished("incoming:accept", notConnected); runCurrent()
        assertEquals(SignalAction.ACCEPT, b.sent.drop(before).firstOrNull()?.action)
        assertNotNull(s.state.value.active)
        // Refused again: the link is down after all, so it waits for it, as before.
        val again = b.sent.size
        b.events.onPublished("incoming:accept", notConnected); runCurrent()
        assertEquals(again, b.sent.size)
        b.events.onSignalingReconnecting(); b.events.onReady(); runCurrent()
        assertEquals(SignalAction.ACCEPT, b.sent.drop(again).firstOrNull()?.action)
    }

    @Test fun aRefusedHoldIsNotSentAgainOnceTheCallWasResumed() = runTest {
        val (s, b) = ready()
        b.events.onMessage("1002", message(SignalAction.INVITE)); runCurrent()
        assertIs<CommandResult.Accepted>(s.accept("incoming")); runCurrent()
        b.events.onLocalJoined("incoming"); b.events.onRemoteJoined("incoming", "1002"); b.events.onAudioConnected("incoming"); runCurrent()
        assertIs<CommandResult.Accepted>(s.setOnHold("incoming", true)); runCurrent()
        assertIs<CommandResult.Accepted>(s.setOnHold("incoming", false)); runCurrent()
        assertEquals(SignalAction.RESUME, b.sent.last().action)
        val before = b.sent.size
        // Agora's refusal of the HOLD comes after the RESUME went out.
        b.events.onPublished("incoming:hold", notConnected); runCurrent()
        // Sent again, the other phone would show a hold this phone has left.
        assertEquals(emptyList(), b.sent.drop(before).map { it.action })
        // Nor when the link comes back, when the phone only asks whether the call goes on.
        b.events.onSignalingReconnecting(); b.events.onReady(); runCurrent()
        assertFalse(SignalAction.HOLD in b.sent.drop(before).map { it.action })
    }
}
