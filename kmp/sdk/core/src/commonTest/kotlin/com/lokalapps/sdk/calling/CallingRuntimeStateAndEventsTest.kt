package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.summaries.MemorySummaryFiles
import com.lokalapps.sdk.calling.internal.runtime.*

import kotlinx.coroutines.async
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CallingRuntimeStateAndEventsTest : CallingRuntimeTestBase() {
    @Test fun theAppSeesThatTheOtherPhoneIsRinging() = runTest {
        val s = setup()
        val handle = s.runtime.call(request("out")); runCurrent()
        assertEquals(PeerStatus.NONE, handle.state.value.peer)
        s.provider.last().peerRings(); runCurrent()
        assertEquals(PeerStatus.RINGING, handle.state.value.peer)
    }

    @Test fun theAppSeesThatTheOtherPhoneIsReconnecting() = runTest {
        val s = setup()
        val handle = s.runtime.call(request("out")); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); s.provider.last().peerReconnects(); runCurrent()
        assertEquals(CallStatus.Ongoing(CallPhase.RECONNECTING), handle.state.value.status)
        assertEquals(PeerStatus.RECONNECTING, handle.state.value.peer)
        s.provider.last().peerReconnects(back = true); runCurrent()
        assertEquals(CallStatus.Ongoing(CallPhase.IN_CALL), handle.state.value.status)
        assertEquals(PeerStatus.NONE, handle.state.value.peer)
    }

    @Test fun theBackendsMessagesReachTheAppWithTheirProvider() = runTest {
        val s = setup()
        val received = mutableListOf<BackendMessage>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { s.runtime.backendMessages.collect { received += it } }
        val body = buildJsonObject { put("type", "GAME_SWITCHED"); put("game_code", "H1Hgyn6XqAS") }
        s.provider.backendSends(body); runCurrent()
        assertEquals(listOf(BackendMessage(s.provider.provider, body)), received)
    }

    @Test fun handleCanBeHungUpBeforeTheProviderReceivesIt() = runTest {
        val s = setup()
        val call = s.runtime.call(request())
        assertIs<CommandResult.Accepted>(call.hangup()); runCurrent()
        assertEquals(CallEndReason.CANCELLED, assertIs<CallStatus.Ended>(call.status).reason)
        assertTrue(s.provider.started.isEmpty())
        assertEquals(1, s.events.count { it is CallingEvent.CallEnded })
    }

    @Test fun outgoingCallEmitsOrderedEventsOnceAndEndsWithTheProviderOutcome() = runTest {
        val s = setup()
        s.provider.setupGate = CompletableDeferred()
        val call = s.runtime.call(request()); runCurrent()
        assertEquals(CallPhase.PREPARING, call.phase)
        assertTrue(s.events.isEmpty())
        assertNotNull(s.provider.setupGate).complete(Unit); runCurrent()
        assertEquals(CallPhase.OUTGOING, call.phase)
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        s.provider.last().move(CallPhase.CONNECTING); runCurrent()
        s.provider.last().connectedAt(1_000); runCurrent()
        assertEquals(1_000, call.state.value.connectedAtMillis)
        s.provider.last().lasted(7)
        s.provider.last().ended(CallEndReason.REMOTE_HANGUP); runCurrent()
        assertEquals(
            listOf(CallingEvent.OutgoingCall::class, CallingEvent.CallConnected::class, CallingEvent.CallEnded::class),
            s.events.map { it::class },
        )
        assertTrue(s.events.all { it.handle === call })
        val ended = assertIs<CallingEvent.CallEnded>(s.events.last())
        assertEquals(CallEndReason.REMOTE_HANGUP, ended.reason)
        assertEquals(7, ended.durationSeconds)
        assertEquals(1_000, call.state.value.connectedAtMillis, "The ended call keeps its connection time")
    }

    @Test fun setupThatSkipsStraightToInCallStillReportsOutgoingThenConnected() = runTest {
        val s = setup()
        s.provider.setupGate = CompletableDeferred()
        s.runtime.call(request()); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        assertEquals(listOf(CallingEvent.OutgoingCall::class, CallingEvent.CallConnected::class), s.events.map { it::class })
    }

    @Test fun providerSetupFailureIsReportedOnceWithoutAnOutgoingEvent() = runTest {
        val s = setup()
        val call = s.runtime.call(request().copy(providerData = buildJsonObject { put("unexpected", true) })); runCurrent()
        val failure = assertIs<CallingEvent.CallFailed>(s.events.single())
        assertEquals(CallingErrorCode.INVALID_CONFIGURATION, failure.error.code)
        assertIs<CallStatus.Failed>(call.status)
    }

    @Test fun stateMirrorsMicrophoneAndAudioRouteAndKeepsTheirLastSettings() = runTest {
        val s = setup()
        val call = s.runtime.call(request()); runCurrent()
        assertFalse(call.state.value.microphoneMuted)
        assertEquals(AudioRoute.EARPIECE, call.state.value.audioRoute)
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        assertIs<CommandResult.Accepted>(call.microphone.setMuted(true))
        assertIs<CommandResult.Accepted>(call.audio.select(AudioRoute.SPEAKER)); runCurrent()
        assertTrue(call.state.value.microphoneMuted)
        assertEquals(AudioRoute.SPEAKER, call.state.value.audioRoute)
        assertIs<CommandResult.Accepted>(call.microphone.toggle()); runCurrent()
        assertFalse(call.state.value.microphoneMuted)
        assertIs<CommandResult.Accepted>(call.hangup()); runCurrent()
        val final = call.state.value
        assertEquals(CallStatus.Ended(CallEndReason.LOCAL_HANGUP), final.status)
        assertEquals(AudioRoute.SPEAKER, final.audioRoute)
    }

    @Test fun theSystemsRoutesReplaceTheProvidersWhileItHasTheCall() = runTest {
        val s = setup()
        val call = assertIs<RuntimeCall>(s.runtime.call(request())); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        val asked = mutableListOf<AudioRoute>()
        var agrees = true
        val devices = listOf(AudioDevice(AudioRoute.EARPIECE), AudioDevice(AudioRoute.SPEAKER), AudioDevice(AudioRoute.BLUETOOTH, "Buds One"))
        call.systemAudioChanged(AudioRoute.BLUETOOTH, devices) { asked += it; agrees }
        assertEquals(AudioRoute.BLUETOOTH, call.state.value.audioRoute)
        assertEquals(devices, call.state.value.audioDevices)
        // A route picked in the app is asked of the system, not the provider, and shows at once.
        assertIs<CommandResult.Accepted>(call.audio.select(AudioRoute.SPEAKER)); runCurrent()
        assertEquals(listOf(AudioRoute.SPEAKER), asked)
        assertEquals(AudioRoute.SPEAKER, call.state.value.audioRoute)
        assertEquals(devices, call.state.value.audioDevices)
        // The provider's own state changing doesn't bring its route back.
        assertIs<CommandResult.Accepted>(call.microphone.setMuted(true)); runCurrent()
        assertEquals(AudioRoute.SPEAKER, call.state.value.audioRoute)
        // A route the system doesn't list, or refuses, is rejected and nothing changes.
        assertIs<CommandResult.Rejected>(call.audio.select(AudioRoute.USB))
        agrees = false
        assertIs<CommandResult.Rejected>(call.audio.select(AudioRoute.EARPIECE)); runCurrent()
        assertEquals(listOf(AudioRoute.SPEAKER, AudioRoute.EARPIECE), asked)
        assertEquals(AudioRoute.SPEAKER, call.state.value.audioRoute)
        // Once the system lets go, the provider's route shows and is asked again.
        call.systemAudioGone()
        assertEquals(AudioRoute.EARPIECE, call.state.value.audioRoute)
        assertIs<CommandResult.Accepted>(call.audio.select(AudioRoute.SPEAKER)); runCurrent()
        assertEquals(AudioRoute.SPEAKER, call.state.value.audioRoute)
        assertEquals(2, asked.size)
        assertIs<CommandResult.Accepted>(call.hangup()); runCurrent()
    }

    @Test fun aSystemReportThatComesWhileARouteIsAskedForStays() = runTest {
        val s = setup()
        val call = assertIs<RuntimeCall>(s.runtime.call(request())); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        val devices = listOf(AudioDevice(AudioRoute.EARPIECE), AudioDevice(AudioRoute.SPEAKER), AudioDevice(AudioRoute.BLUETOOTH, "Buds One"))
        val agreed = CompletableDeferred<Boolean>()
        call.systemAudioChanged(AudioRoute.EARPIECE, devices) { agreed.await() }
        val picked = async { call.audio.select(AudioRoute.SPEAKER) }; runCurrent()
        // Earbuds connect while the system is still asked for the speaker.
        call.systemAudioChanged(AudioRoute.BLUETOOTH, devices) { true }
        agreed.complete(true); runCurrent()
        assertIs<CommandResult.Accepted>(picked.await())
        assertEquals(AudioRoute.BLUETOOTH, call.state.value.audioRoute)
        assertIs<CommandResult.Accepted>(call.hangup()); runCurrent()
    }

    @Test fun appsCanImplementCallHandleForTheirOwnTests() = runTest {
        val state = MutableStateFlow(CallState(CallStatus.Ongoing(CallPhase.IN_CALL)))
        val fake = object : CallHandle {
            override val context = CallContext("call", Call(CallingProvider.AGORA, payload), CallDirection.INCOMING)
            override val state = state
            override val microphone = object : CallMicrophone {
                override suspend fun setMuted(muted: Boolean) = CommandResult.Accepted.also { state.value = state.value.copy(microphoneMuted = muted) }
                override suspend fun toggle() = setMuted(!state.value.microphoneMuted)
            }
            override val audio = object : CallAudio {
                override suspend fun select(route: AudioRoute) =
                    CommandResult.Accepted.also { state.value = state.value.copy(audioRoute = route) }
            }
            override suspend fun accept() = CommandResult.Accepted
            override suspend fun reject() = CommandResult.Accepted
            override suspend fun hangup() = CommandResult.Accepted
        }
        fake.microphone.toggle(); fake.audio.select(AudioRoute.SPEAKER)
        assertTrue(fake.state.value.microphoneMuted)
        assertEquals(AudioRoute.SPEAKER, fake.state.value.audioRoute)
        assertEquals("call", fake.callId)
    }

    @Test fun reconnectingShowsInStateButConnectsOnlyOnce() = runTest {
        val s = setup()
        val call = s.runtime.call(request()); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        s.provider.last().move(CallPhase.RECONNECTING); runCurrent()
        assertEquals(CallPhase.RECONNECTING, call.phase)
        assertIs<CommandResult.Accepted>(call.microphone.setMuted(true))
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        assertEquals(CallPhase.IN_CALL, call.phase)
        assertEquals(1, s.events.count { it is CallingEvent.CallConnected })
    }

    @Test fun finishedOrRefusedHandlesRejectEveryCommand() = runTest {
        val s = setup()
        val call = s.runtime.call(request()); runCurrent()
        val busy = s.runtime.call(request()); runCurrent()
        call.hangup(); runCurrent()
        for (handle in listOf(call, busy)) {
            for (result in listOf(handle.accept(), handle.reject(), handle.hangup(), handle.microphone.setMuted(true), handle.microphone.toggle(), handle.audio.select(AudioRoute.EARPIECE), handle.audio.select(AudioRoute.SPEAKER))) {
                assertEquals(CallingErrorCode.INVALID_STATE, assertIs<CommandResult.Rejected>(result).error.code)
            }
        }
    }

    @Test fun currentCallTracksEachNewActiveCall() = runTest {
        val s = setup()
        val recovered = mutableListOf<CallHandle?>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { s.runtime.currentCall.collect { recovered += it } }
        val first = s.runtime.call(request()); runCurrent()
        first.hangup(); runCurrent()
        val next = s.runtime.call(request()); runCurrent()
        assertEquals(listOf(null, first, next), recovered)
        assertIs<CallStatus.Ended>(first.status)
    }

    @Test fun theAudioRouteFollowsTheProviderAndKeepsItsLastValue() = runTest {
        val s = setup()
        val call = s.runtime.call(request()); runCurrent()
        // Before any report: the route the call starts on.
        assertEquals(AudioRoute.EARPIECE, call.state.value.audioRoute)
        s.provider.last().move(CallPhase.IN_CALL)
        s.provider.last().routes(AudioRoute.EARPIECE); runCurrent()
        assertEquals(AudioRoute.EARPIECE, call.state.value.audioRoute)
        // Earbuds connect and take the sound.
        s.provider.last().routes(AudioRoute.BLUETOOTH); runCurrent()
        assertEquals(AudioRoute.BLUETOOTH, call.state.value.audioRoute)
        assertIs<CommandResult.Accepted>(call.hangup()); runCurrent()
        assertEquals(AudioRoute.BLUETOOTH, call.state.value.audioRoute)
    }

    @Test fun theAppSeesWhereTheSoundCanPlayAndPicksOne() = runTest {
        val s = setup()
        val call = s.runtime.call(request()); runCurrent()
        // Before the provider lists devices, every phone's two are offered.
        val builtIn = listOf(AudioDevice(AudioRoute.EARPIECE), AudioDevice(AudioRoute.SPEAKER))
        assertEquals(builtIn, call.state.value.audioDevices)
        val buds = AudioDevice(AudioRoute.BLUETOOTH, "OnePlus Buds 3")
        s.provider.last().move(CallPhase.IN_CALL)
        s.provider.last().devices(AudioDevice(AudioRoute.EARPIECE), AudioDevice(AudioRoute.SPEAKER), buds); runCurrent()
        assertEquals(listOf(AudioDevice(AudioRoute.EARPIECE), AudioDevice(AudioRoute.SPEAKER), buds), call.state.value.audioDevices)
        assertIs<CommandResult.Accepted>(call.audio.select(AudioRoute.SPEAKER)); runCurrent()
        assertEquals(AudioRoute.SPEAKER, call.state.value.audioRoute)
        assertIs<CommandResult.Accepted>(call.audio.select(AudioRoute.BLUETOOTH)); runCurrent()
        assertEquals(AudioRoute.BLUETOOTH, call.state.value.audioRoute)
        // Nothing wired is connected.
        assertIs<CommandResult.Rejected>(call.audio.select(AudioRoute.WIRED_HEADSET))
        // The earbuds leave and the provider lists nothing: the two built-in ones are offered again.
        s.provider.last().devices(); runCurrent()
        assertEquals(builtIn, call.state.value.audioDevices)
    }

    @Test fun callsStartOnTheEarpieceByDefault() = runTest {
        val s = setup()
        assertFalse(s.provider.startOnSpeaker)
        val call = s.runtime.call(request())
        assertEquals(AudioRoute.EARPIECE, call.state.value.audioRoute)
    }

    @Test fun theEarpieceSettingReachesProvidersAndNewCalls() = runTest {
        val s = setup(register = false)
        s.runtime.startOnSpeaker = false
        // A provider registered later still gets the setting.
        s.runtime.register(s.provider); runCurrent()
        assertFalse(s.provider.startOnSpeaker)
        val call = s.runtime.call(request())
        // Shown before the provider has the call, and kept once it does.
        assertEquals(AudioRoute.EARPIECE, call.state.value.audioRoute)
        runCurrent()
        assertEquals(AudioRoute.EARPIECE, call.state.value.audioRoute)
        call.hangup(); runCurrent()
        s.runtime.startOnSpeaker = true
        assertTrue(s.provider.startOnSpeaker)
    }

    @Test fun slowSubscriberReceivesEveryEventInOrder() = runTest {
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone())
        val gate = CompletableDeferred<Unit>()
        val received = mutableListOf<CallingEvent>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { runtime.events.collect { gate.await(); received += it } }
        // No provider is registered, so each call fails immediately with one event.
        val ids = List(200) { runtime.call(request("call-$it")).callId }
        runCurrent()
        gate.complete(Unit); runCurrent()
        assertEquals(ids, received.map { it.callId })
    }

    // Messages from the backend that come before the app listens are kept for its first listener.

    private fun message(n: Int) = buildJsonObject { put("type", "GAME_SWITCHED"); put("n", n) }
    private fun kotlinx.coroutines.test.TestScope.listen(s: Setup): MutableList<BackendMessage> {
        val received = mutableListOf<BackendMessage>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { s.runtime.backendMessages.collect { received += it } }
        runCurrent()
        return received
    }

    @Test fun aMessageThatCameBeforeTheAppListenedReachesItsFirstListener() = runTest {
        val s = setup()
        // A push woke the app: the provider is connected, and the app's own code isn't listening yet.
        s.provider.backendSends(message(1)); s.provider.backendSends(message(2)); runCurrent()
        val received = listen(s)
        assertEquals(listOf(message(1), message(2)), received.map { it.body })
        // Then live, as before, and in order after the kept ones.
        s.provider.backendSends(message(3)); runCurrent()
        assertEquals(listOf(message(1), message(2), message(3)), received.map { it.body })
    }

    @Test fun aKeptMessageGoesToTheFirstListenerOnly() = runTest {
        val s = setup()
        s.provider.backendSends(message(1)); runCurrent()
        val first = listen(s)
        val second = listen(s)
        assertEquals(listOf(message(1)), first.map { it.body })
        assertTrue(second.isEmpty())
        // A live message still reaches every listener.
        s.provider.backendSends(message(2)); runCurrent()
        assertEquals(listOf(message(1), message(2)), first.map { it.body })
        assertEquals(listOf(message(2)), second.map { it.body })
    }

    @Test fun aKeptMessageIsNotKeptAgainOnceItWasDelivered() = runTest {
        val s = setup()
        s.provider.backendSends(message(1)); runCurrent()
        val listening = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { s.runtime.backendMessages.collect { } }
        runCurrent()
        listening.cancel(); runCurrent()
        // The first listener had it and went away: a later one doesn't get it again.
        assertTrue(listen(s).isEmpty())
    }

    @Test fun onlyTheNewestMessagesAreKeptWhileNobodyListens() = runTest {
        val s = setup()
        (1..25).forEach { s.provider.backendSends(message(it)) }; runCurrent()
        assertEquals((6..25).map { message(it) }, listen(s).map { it.body })
    }

    @Test fun keptMessagesAreDroppedWhenTheirProviderIsDisconnected() = runTest {
        val s = setup()
        s.connectAgain(); runCurrent()
        s.provider.backendSends(message(1)); runCurrent()
        // A logout: the next user must not get the last user's messages.
        s.runtime.disconnect(CallingProvider.AGORA); runCurrent()
        assertTrue(listen(s).isEmpty())
    }

    @Test fun aMessageThatComesWhileItsProviderDisconnectsIsNotKept() = runTest {
        val s = setup()
        s.connectAgain(); runCurrent()
        val gate = CompletableDeferred<Unit>()
        s.provider.disconnectGate = gate
        val disconnecting = launch { s.runtime.disconnect(CallingProvider.AGORA) }; runCurrent()
        // The provider is still leaving, and passes on one more message.
        s.provider.backendSends(message(1)); runCurrent()
        gate.complete(Unit); disconnecting.join(); runCurrent()
        assertTrue(listen(s).isEmpty())
    }

    @Test fun aSlowDisconnectDoesNotDropTheMessagesOfAConnectThatCameAfterIt() = runTest {
        val s = setup()
        s.connectAgain(); runCurrent()
        val gate = CompletableDeferred<Unit>()
        s.provider.disconnectGate = gate
        val disconnecting = launch { s.runtime.disconnect(CallingProvider.AGORA) }; runCurrent()
        // One more message for the old user, while the provider is still leaving.
        s.provider.backendSends(message(1)); runCurrent()
        // The next user's connect has started, and the provider hasn't answered it: a message now is still the old user's.
        val connectGate = CompletableDeferred<Unit>()
        s.provider.connectGate = connectGate
        val connecting = launch { s.connectAgain() }; runCurrent()
        s.provider.backendSends(message(9)); runCurrent()
        s.provider.connectGate = null
        connectGate.complete(Unit); connecting.join(); runCurrent()
        // Connected: the backend writes to the next user.
        s.provider.backendSends(message(2)); runCurrent()
        // The app connects once more, as after its own start, and a second disconnect comes and goes: neither
        // touches what the next user was sent.
        s.connectAgain(); runCurrent()
        gate.complete(Unit); disconnecting.join(); runCurrent()
        assertEquals(listOf(message(2)), listen(s).map { it.body })
    }

    @Test fun twoListenersThatStartTogetherDoNotBothGetAKeptMessage() = runTest {
        val s = setup()
        s.provider.backendSends(message(1)); runCurrent()
        val first = mutableListOf<BackendMessage>()
        val second = mutableListOf<BackendMessage>()
        // Both start before the SDK's own code runs again.
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { s.runtime.backendMessages.collect { first += it } }
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { s.runtime.backendMessages.collect { second += it } }
        runCurrent()
        assertEquals(listOf(message(1)), (first + second).map { it.body })
    }

    @Test fun messagesAreKeptAgainOnceAnOvertakenConnectIsAccepted() = runTest {
        val s = setup()
        s.connectAgain(); runCurrent()
        s.runtime.disconnect(CallingProvider.AGORA); runCurrent()
        // Connect A waits for the provider. Connect B overtakes it, and the provider refuses B.
        val gate = CompletableDeferred<Unit>()
        s.provider.connectGate = gate
        val a = launch { s.connectAgain() }; runCurrent()
        s.provider.connectGate = null
        s.runtime.connectWith(ConnectRequest(listOf(ProviderConnect(CallingProvider.AGORA, buildJsonObject { })))); runCurrent()
        gate.complete(Unit); a.join(); runCurrent()
        assertEquals(ConnectionState.CONNECTED, s.provider.connection.value.state)
        // Connected, and nobody listens yet: the message is kept, as after any connect.
        s.provider.backendSends(message(1)); runCurrent()
        assertEquals(listOf(message(1)), listen(s).map { it.body })
    }

    @Test fun aMessageThatComesAfterShutdownIsNotKept() = runTest {
        val s = setup()
        s.runtime.shutdown(); runCurrent()
        s.provider.backendSends(message(1)); runCurrent()
        assertTrue(listen(s).isEmpty())
    }

    @Test fun keptMessagesAreDroppedOnShutdown() = runTest {
        val s = setup()
        s.provider.backendSends(message(1)); runCurrent()
        s.runtime.shutdown(); runCurrent()
        assertTrue(listen(s).isEmpty())
    }
}
