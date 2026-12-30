package com.lokalapps.sdk.calling.internal.telecom

import android.telecom.DisconnectCause
import androidx.core.telecom.CallEndpointCompat
import com.lokalapps.sdk.calling.AudioDevice
import com.lokalapps.sdk.calling.AudioRoute
import com.lokalapps.sdk.calling.Call
import com.lokalapps.sdk.calling.CallAudio
import com.lokalapps.sdk.calling.CallContext
import com.lokalapps.sdk.calling.CallDirection
import com.lokalapps.sdk.calling.CallEndReason
import com.lokalapps.sdk.calling.CallHandle
import com.lokalapps.sdk.calling.CallMicrophone
import com.lokalapps.sdk.calling.CallPhase
import com.lokalapps.sdk.calling.CallState
import com.lokalapps.sdk.calling.CallStatus
import com.lokalapps.sdk.calling.CallingError
import com.lokalapps.sdk.calling.CallingErrorCode
import com.lokalapps.sdk.calling.CallingProvider
import com.lokalapps.sdk.calling.CommandResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
internal class TelecomFollowerTest {
    private class FakeCall(direction: CallDirection, phase: CallPhase) : CallHandle {
        override val context = CallContext("call-1", Call(CallingProvider.AGORA, JsonObject(emptyMap())), direction)
        override val state = MutableStateFlow(CallState(CallStatus.Ongoing(phase)))
        override val microphone = object : CallMicrophone {
            override suspend fun setMuted(muted: Boolean) = CommandResult.Accepted
            override suspend fun toggle() = CommandResult.Accepted
        }
        override val audio = object : CallAudio {
            override suspend fun select(route: AudioRoute) = CommandResult.Accepted
        }
        override suspend fun accept() = CommandResult.Accepted
        override suspend fun reject() = CommandResult.Accepted
        override suspend fun hangup() = CommandResult.Accepted

        fun phase(phase: CallPhase) { state.value = state.value.copy(status = CallStatus.Ongoing(phase)) }
        fun hold(onHold: Boolean) { state.value = state.value.copy(onHold = onHold) }
        fun end(reason: CallEndReason) { state.value = state.value.copy(status = CallStatus.Ended(reason)) }
    }

    private class FakeControl(private val refuse: Boolean = false) : TelecomControl {
        val told = mutableListOf<String>()
        private fun note(step: String): String? { told += step; return "refused".takeIf { refuse } }
        override suspend fun answer() = note("answer")
        override suspend fun setActive() = note("active")
        override suspend fun setInactive() = note("inactive")
        override suspend fun disconnect(cause: Int) = note("disconnect $cause")
    }

    private fun TestScope.follow(call: FakeCall, control: FakeControl): Pair<TelecomFollower, () -> Boolean> {
        val follower = TelecomFollower(call, control)
        val job = launch { follower.run() }
        runCurrent()
        return follower to { job.isCompleted }
    }

    @Test fun anOutgoingCallIsActiveOnceAnsweredAndEndsAsTheOtherPersonsHangUp() = runTest {
        val call = FakeCall(CallDirection.OUTGOING, CallPhase.OUTGOING)
        val control = FakeControl()
        val (_, done) = follow(call, control)
        assertEquals(emptyList(), control.told)
        call.phase(CallPhase.CONNECTING); runCurrent()
        assertEquals(emptyList(), control.told)
        call.phase(CallPhase.IN_CALL); runCurrent()
        call.phase(CallPhase.RECONNECTING); runCurrent()
        call.phase(CallPhase.IN_CALL); runCurrent()
        assertEquals(listOf("active"), control.told)
        call.end(CallEndReason.REMOTE_HANGUP); runCurrent()
        assertEquals(listOf("active", "disconnect ${DisconnectCause.REMOTE}"), control.told)
        assertTrue(done())
    }

    @Test fun anIncomingCallIsAnsweredOnceItConnects() = runTest {
        val call = FakeCall(CallDirection.INCOMING, CallPhase.INCOMING)
        val control = FakeControl()
        val (_, done) = follow(call, control)
        call.phase(CallPhase.CONNECTING); runCurrent()
        assertEquals(emptyList(), control.told)
        call.phase(CallPhase.IN_CALL); runCurrent()
        assertEquals(listOf("answer"), control.told)
        call.end(CallEndReason.LOCAL_HANGUP); runCurrent()
        assertEquals(listOf("answer", "disconnect ${DisconnectCause.LOCAL}"), control.told)
        assertTrue(done())
    }

    @Test fun aCallThatEndedBeforeTelecomTookItIsDisconnectedAtOnce() = runTest {
        val call = FakeCall(CallDirection.OUTGOING, CallPhase.OUTGOING)
        call.end(CallEndReason.CANCELLED)
        val control = FakeControl()
        val (_, done) = follow(call, control)
        assertEquals(listOf("disconnect ${DisconnectCause.LOCAL}"), control.told)
        assertTrue(done())
    }

    @Test fun telecomIsToldOfAHoldAndAResumeMadeHere() = runTest {
        val call = FakeCall(CallDirection.OUTGOING, CallPhase.IN_CALL)
        val control = FakeControl()
        follow(call, control)
        call.hold(true); runCurrent()
        call.hold(false); runCurrent()
        assertEquals(listOf("active", "inactive", "active"), control.told)
        call.end(CallEndReason.REMOTE_HANGUP); runCurrent()
    }

    @Test fun telecomIsNotToldOfItsOwnHoldButIsToldOfTheResumeMadeHere() = runTest {
        val call = FakeCall(CallDirection.INCOMING, CallPhase.IN_CALL)
        val control = FakeControl()
        val (follower, _) = follow(call, control)
        follower.heldBySystem(true)
        call.hold(true); runCurrent()
        assertEquals(listOf("answer"), control.told)
        // Telecom sends no resume when the mobile call ends: the SDK's own watcher resumes the call.
        call.hold(false); runCurrent()
        assertEquals(listOf("answer", "active"), control.told)
        call.end(CallEndReason.REMOTE_HANGUP); runCurrent()
    }

    @Test fun aHoldWhileTheCallStillRingsIsNotTold() = runTest {
        val call = FakeCall(CallDirection.OUTGOING, CallPhase.OUTGOING)
        val control = FakeControl()
        follow(call, control)
        call.hold(true); runCurrent()
        assertEquals(emptyList(), control.told)
        call.end(CallEndReason.NO_ANSWER); runCurrent()
        assertEquals(listOf("disconnect ${DisconnectCause.REMOTE}"), control.told)
    }

    @Test fun aRefusalFromTelecomDoesNotStopTheFollowing() = runTest {
        val call = FakeCall(CallDirection.OUTGOING, CallPhase.IN_CALL)
        val control = FakeControl(refuse = true)
        val (_, done) = follow(call, control)
        call.hold(true); runCurrent()
        call.end(CallEndReason.REMOTE_HANGUP); runCurrent()
        assertEquals(listOf("active", "inactive", "disconnect ${DisconnectCause.REMOTE}"), control.told)
        assertTrue(done())
    }

    @Test fun telecomsRoutesBecomeTheCallsDevices() {
        val endpoints = listOf(
            TelecomEndpoint(CallEndpointCompat.TYPE_EARPIECE, "Earpiece"), TelecomEndpoint(CallEndpointCompat.TYPE_SPEAKER, "Speaker"),
            TelecomEndpoint(CallEndpointCompat.TYPE_BLUETOOTH, "Buds One"), TelecomEndpoint(CallEndpointCompat.TYPE_BLUETOOTH, "Car Kit"),
            TelecomEndpoint(CallEndpointCompat.TYPE_WIRED_HEADSET, " "), TelecomEndpoint(CallEndpointCompat.TYPE_STREAMING, "Tablet"),
        )
        assertEquals(
            listOf(
                AudioDevice(AudioRoute.EARPIECE), AudioDevice(AudioRoute.SPEAKER), AudioDevice(AudioRoute.BLUETOOTH, "Buds One"),
                AudioDevice(AudioRoute.WIRED_HEADSET), AudioDevice(AudioRoute.OTHER, "Tablet"),
            ),
            telecomDevices(endpoints),
        )
    }

    @Test fun theSpeakerIsAskedForAtTheStartOnlyWhenChosenAndNoHeadsetHasTheSound() {
        assertEquals(AudioRoute.SPEAKER, routeToAskAtStart(chosen = AudioRoute.SPEAKER, telecom = AudioRoute.EARPIECE))
        assertNull(routeToAskAtStart(chosen = AudioRoute.SPEAKER, telecom = AudioRoute.BLUETOOTH))
        assertNull(routeToAskAtStart(chosen = AudioRoute.SPEAKER, telecom = AudioRoute.SPEAKER))
        assertNull(routeToAskAtStart(chosen = AudioRoute.EARPIECE, telecom = AudioRoute.BLUETOOTH))
        assertNull(routeToAskAtStart(chosen = AudioRoute.EARPIECE, telecom = AudioRoute.EARPIECE))
    }

    @Test fun telecomsMuteReachesTheCallAndAnUnmuteInTheAppOpensTheMicrophone() {
        val mute = TelecomMute()
        // Telecom's first report is its state, not a change: an unmuted one doesn't unmute a call muted in the app.
        assertFalse(mute.system(false))
        assertFalse(mute.app(true))
        assertFalse(mute.app(false))
        // A headset mutes and unmutes.
        assertTrue(mute.system(true))
        assertFalse(mute.app(true))
        assertTrue(mute.system(false))
        assertFalse(mute.app(false))
        // A headset mutes, then the app unmutes: the phone's microphone is opened. A try that failed is made again.
        assertTrue(mute.system(true))
        assertTrue(mute.app(false))
        assertFalse(mute.app(true))
        assertTrue(mute.app(false))
        mute.opened()
        assertFalse(mute.app(false))
        // Telecom then reports the open microphone, which changes nothing.
        assertFalse(mute.system(false))
        // A call Telecom takes while its microphone is already muted starts muted.
        assertTrue(TelecomMute().system(true))
    }

    @Test fun eachEndHasACauseTelecomTakes() {
        fun cause(reason: CallEndReason, incoming: Boolean, connected: Boolean = false) =
            telecomEndCause(CallStatus.Ended(reason), incoming, connected)
        // A ringing call the user turns down.
        assertEquals(DisconnectCause.REJECTED, cause(CallEndReason.DECLINED, incoming = true))
        assertEquals(DisconnectCause.REJECTED, cause(CallEndReason.LOCAL_HANGUP, incoming = true))
        assertEquals(DisconnectCause.LOCAL, cause(CallEndReason.LOCAL_HANGUP, incoming = true, connected = true))
        // A ring nobody answered, or that the caller withdrew.
        assertEquals(DisconnectCause.MISSED, cause(CallEndReason.NO_ANSWER, incoming = true))
        assertEquals(DisconnectCause.MISSED, cause(CallEndReason.CANCELLED, incoming = true))
        // The caller's side.
        assertEquals(DisconnectCause.LOCAL, cause(CallEndReason.CANCELLED, incoming = false))
        assertEquals(DisconnectCause.REMOTE, cause(CallEndReason.NO_ANSWER, incoming = false))
        assertEquals(DisconnectCause.REMOTE, cause(CallEndReason.DECLINED, incoming = false))
        assertEquals(DisconnectCause.LOCAL, cause(CallEndReason.LOCAL_HANGUP, incoming = false))
        // Every other end, and a failure, is the other side's.
        val allowed = setOf(DisconnectCause.LOCAL, DisconnectCause.REMOTE, DisconnectCause.MISSED, DisconnectCause.REJECTED)
        for (reason in CallEndReason.entries) for (incoming in listOf(true, false)) assertTrue(cause(reason, incoming) in allowed)
        val failed = CallStatus.Failed(CallingError(CallingErrorCode.PROVIDER_FAILURE, "Provider call failed."))
        assertEquals(DisconnectCause.REMOTE, telecomEndCause(failed, incoming = false, connected = true))
    }
}
