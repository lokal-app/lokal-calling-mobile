package com.lokalapps.sdk.calling

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CallingRuntimeLifecycleTest : CallingRuntimeTestBase() {
    @Test fun shutdownAndDisconnectEndCallsThroughTheProvider() = runTest {
        for (command in listOf("shutdown", "disconnect")) {
            val s = setup()
            val call = s.runtime.call(request()); runCurrent()
            val reason = when (command) {
                "shutdown" -> { s.runtime.shutdown(); CallEndReason.DISPOSED }
                else -> { assertIs<CommandResult.Accepted>(s.runtime.disconnect(CallingProvider.AGORA)); CallEndReason.LOCAL_HANGUP }
            }
            runCurrent()
            assertEquals(reason, assertIs<CallStatus.Ended>(call.status).reason)
            assertEquals(1, s.events.count { it is CallingEvent.CallEnded })
            if (command == "disconnect") {
                // A disconnected provider takes no calls until the app connects it again.
                val offline = s.runtime.call(request()); runCurrent()
                assertEquals("not_connected", assertIs<CallStatus.Failed>(offline.status).error.providerCode)
                s.connectAgain()
            }
            val next = s.runtime.call(request()); runCurrent()
            assertIs<CallStatus.Ongoing>(next.status)
        }
    }

    @Test fun aCallAnsweredAfterItsCallerWasCancelledStillKeepsAudioAlive() = runTest {
        val s = setup(); runCurrent()
        val invitation = assertNotNull(s.provider.invite("incoming")); runCurrent()
        // The provider answers by itself, as Agora's worker does, while the app's accept() still waits for it.
        val providerDone = CompletableDeferred<Unit>()
        invitation.afterAccept = { providerDone.await() }
        val call = assertNotNull(s.runtime.currentCall.value)
        val accepting = launch { call.accept() }; runCurrent()
        accepting.cancel(); runCurrent()
        providerDone.complete(Unit); runCurrent()
        assertEquals(CallPhase.IN_CALL, invitation.phase)
        assertEquals(listOf("start"), s.audio.log)
    }

    @Test fun anOutgoingCallKeepsAudioAliveUntilItEnds() = runTest {
        val s = setup()
        val call = s.runtime.call(request()); runCurrent()
        assertEquals(listOf("start"), s.audio.log)
        call.hangup(); runCurrent()
        assertEquals(listOf("start", "stop"), s.audio.log)
    }

    @Test fun closingTheAppHangsUpOnlyWhenTheAppChoseIt() = runTest {
        for (endCall in listOf(false, true)) {
            val s = setup(); runCurrent()
            s.provider.invite(); runCurrent()
            val call = assertIs<CallingEvent.IncomingCall>(s.events.single()).handle
            call.accept(); runCurrent()
            assertEquals(CallPhase.IN_CALL, call.phase)
            s.runtime.appClosed(endCall); runCurrent()
            if (endCall) {
                assertEquals(CallEndReason.LOCAL_HANGUP, assertIs<CallStatus.Ended>(call.status).reason)
                assertEquals(listOf("start", "stop"), s.audio.log)
            } else {
                assertIs<CallStatus.Ongoing>(call.status)
                assertEquals(listOf("start"), s.audio.log)
            }
        }
    }

    @Test fun closingTheAppLeavesARingingCallRinging() = runTest {
        val s = setup(); runCurrent()
        s.provider.invite(); runCurrent()
        val call = assertIs<CallingEvent.IncomingCall>(s.events.single()).handle
        s.runtime.appClosed(endCall = true); runCurrent()
        assertEquals(CallPhase.INCOMING, call.phase)
    }

    @Test fun aRingingCallDoesNotKeepAudioAliveUntilItIsAnswered() = runTest {
        val s = setup(); runCurrent()
        s.provider.invite(); runCurrent()
        val call = assertIs<CallingEvent.IncomingCall>(s.events.single()).handle
        assertTrue(s.audio.log.isEmpty())
        call.accept(); runCurrent()
        assertEquals(listOf("start"), s.audio.log)
        call.hangup(); runCurrent()
        assertEquals(listOf("start", "stop"), s.audio.log)
    }

    @Test fun aDeclinedCallNeverKeepsAudioAlive() = runTest {
        val s = setup(); runCurrent()
        s.provider.invite(); runCurrent()
        s.events.single().handle.reject(); runCurrent()
        assertTrue(s.audio.log.isEmpty())
    }

    @Test fun aRefusedSecondCallDoesNotStopTheFirstOne() = runTest {
        val s = setup()
        val first = s.runtime.call(request("first")); runCurrent()
        val second = s.runtime.call(request("second")); runCurrent()
        assertIs<CallStatus.Failed>(second.status)
        assertEquals(listOf("start"), s.audio.log)
        first.hangup(); runCurrent()
        assertEquals(listOf("start", "stop"), s.audio.log)
    }

    @Test fun aCallThatFailsAtOnceStillStopsWhatItStarted() = runTest {
        val s = setup()
        val call = s.runtime.call(CallRequest("bad", CallingProvider.AGORA, buildJsonObject { })); runCurrent()
        assertIs<CallStatus.Failed>(call.status)
        assertEquals(s.audio.log.count { it == "start" }, s.audio.log.count { it == "stop" })
    }

    @Test fun anOlderConnectDoesNotUndoADisconnectPlannedForAfterTheCall() = runTest {
        val s = setup()
        s.connectAgain(); runCurrent()
        val call = s.runtime.call(request()); runCurrent()
        // Connect A, with other data, reaches the provider and waits there.
        val gate = CompletableDeferred<Unit>()
        s.provider.connectGate = gate
        val a = launch { s.runtime.connectWith(ConnectRequest(listOf(ProviderConnect(CallingProvider.AGORA, buildJsonObject { put("user_id", "2002") })))) }; runCurrent()
        s.provider.connectGate = null
        // A newer connect no longer lists the provider: it is to disconnect once the call ends.
        s.runtime.connectWith(ConnectRequest(emptyList())); runCurrent()
        // A comes back as busy, because of the call.
        gate.complete(Unit); a.join(); runCurrent()
        call.hangup(); runCurrent()
        assertEquals(ConnectionState.DISCONNECTED, s.provider.connection.value.state)
    }

    @Test fun aCallThatNeverReachesAProviderNeverKeepsAudioAlive() = runTest {
        val s = setup(register = false)
        s.runtime.call(request()); runCurrent()
        assertTrue(s.audio.log.isEmpty())
    }
}
