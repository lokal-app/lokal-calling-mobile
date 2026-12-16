package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.agora.*
import com.lokalapps.sdk.calling.agora.signaling.*

import com.lokalapps.sdk.calling.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CallCoordinatorConnectionTest : CallCoordinatorTestBase() {
    @Test fun disposalDoesNotCancelCallerScopeAndCleansNativeClients() = runTest {
        val host = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val b = FakeBridge(); val s = TestAgoraSession(b,host)
        s.connect(config); s.dispose(); runCurrent()
        assertTrue(host.isActive); assertTrue(b.disconnects > 0)
        assertEquals(ConnectionState.CLOSED,s.state.value.connection)
        assertIs<CommandResult.Rejected>(s.connect(config)); host.cancel()
    }

    @Test fun hostCancellationCleansNativeClients() = runTest {
        val host = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val b = FakeBridge(); val s = TestAgoraSession(b,host)
        s.connect(config); host.cancel(); runCurrent()
        assertTrue(b.disconnects > 0); assertEquals(ConnectionState.CLOSED,s.state.value.connection)
    }

    @Test fun aSignalingBlipKeepsTheCallAndShowsReconnecting() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onLocalJoined(id); b.events.onRemoteJoined(id, "1002"); runCurrent()
        b.events.onSignalingReconnecting(); runCurrent()
        assertEquals(ConnectionState.RECONNECTING, s.state.value.connection)
        assertEquals(CallPhase.IN_CALL, s.state.value.active?.phase)
        // Agora's link comes back by itself.
        b.events.onReady(); runCurrent()
        assertEquals(ConnectionState.CONNECTED, s.state.value.connection)
        assertEquals(CallPhase.IN_CALL, s.state.value.active?.phase)
        assertEquals(0, b.disconnects)
    }

    @Test fun noNewCallStartsWhileSignalingIsReconnecting() = runTest {
        val (s, b) = ready()
        b.events.onSignalingReconnecting(); runCurrent()
        assertIs<CommandResult.Rejected>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first")))
        assertTrue(b.sent.isEmpty())
    }

    @Test fun disconnectInvalidatesOldConnectionCallbacks() = runTest {
        val (s,b) = ready(); val old = b.events
        s.disconnect(); old.onReady(); old.onMessage("1002",message(SignalAction.INVITE)); runCurrent()
        assertFalse(s.state.value.ready); assertNull(s.state.value.active)
    }

    @Test fun whenAgoraGivesUpTheConnectionIsLostAndNotRetried() = runTest {
        val (s,b) = ready(); val old = b.events
        old.onFailure(CallingError(CallingErrorCode.CONNECTION_LOST, "offline")); runCurrent()
        assertEquals(ConnectionState.DISCONNECTED, s.state.value.connection)
        assertEquals(CallingErrorCode.CONNECTION_LOST, s.state.value.connectionError?.code)
        // The app connects again with fresh data; the SDK doesn't retry and ignores the old link.
        advanceTimeBy(60_000); old.onReady(); runCurrent()
        assertEquals(1, b.connects)
        assertFalse(s.state.value.ready)
    }

    @Test fun aFailedCallLeavesTheConnectionWithoutAnError() = runTest {
        val (s, b) = ready(); val id = accepted(s, b)
        b.events.onFailure(CallingError(CallingErrorCode.PROVIDER_FAILURE, "Audio failed"), id); runCurrent()
        assertEquals(CallingErrorCode.PROVIDER_FAILURE, s.state.value.error?.code)
        assertTrue(s.state.value.ready)
        assertNull(s.state.value.connectionError)
        // Disconnecting later doesn't pick up that old call's failure either.
        s.disconnect(); runCurrent()
        assertNull(s.state.value.connectionError)
    }

    @Test fun anExpiredTokenClosesTheConnectionAsACredentialFailure() = runTest {
        val (s, b) = ready()
        b.events.onFailure(com.lokalapps.sdk.calling.agora.AgoraErrors.signalingLinkFailed(17)); runCurrent()
        assertEquals(ConnectionState.DISCONNECTED, s.state.value.connection)
        assertEquals(CallingErrorCode.CREDENTIAL_FAILURE, s.state.value.connectionError?.code)
    }

    @Test fun signingInOnAnotherDeviceClosesTheConnection() = runTest {
        val (s, b) = ready()
        b.events.onFailure(com.lokalapps.sdk.calling.agora.AgoraErrors.signalingLinkFailed(27)); runCurrent()
        assertEquals(ConnectionState.DISCONNECTED, s.state.value.connection)
        assertEquals(CallingErrorCode.SIGNED_IN_ELSEWHERE, s.state.value.connectionError?.code)
    }

    @Test fun messagesAreReadWhileSignalingIsReconnecting() = runTest {
        val (s, b) = ready()
        b.events.onSignalingReconnecting(); runCurrent()
        b.events.onMessage("1002", message(SignalAction.INVITE, "during-blip")); runCurrent()
        assertEquals(CallPhase.INCOMING, s.state.value.active?.phase)
    }
}
