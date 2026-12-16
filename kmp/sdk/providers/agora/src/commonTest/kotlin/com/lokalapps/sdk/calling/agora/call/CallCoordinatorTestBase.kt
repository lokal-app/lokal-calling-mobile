package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.agora.common.*
import com.lokalapps.sdk.calling.agora.signaling.*
import com.lokalapps.sdk.calling.agora.media.*

import com.lokalapps.sdk.calling.*
import kotlin.test.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Shared fixture for the CallCoordinator suites, which drive it through [TestAgoraSession] and a fake transport.
 * Members are internal, not protected: the types they expose (config, session, transport) are internal.
 */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class CallCoordinatorTestBase {
    internal val credentials = AgoraCredentials("a".repeat(32), "rtm")
    /** Like a real app: the host hands out each call's audio token when asked. */
    internal val hostWithAudioToken = CredentialSource { buildJsonObject { put("rtc_token", "rtc") } }
    internal val config get() = AgoraConnectionConfig(1001u, credentials, options = AgoraSessionOptions(clockSkewMillis = 0))
    internal class FakeBridge : AgoraTransport {
        lateinit var events: AgoraTransportEvents
        val sent = mutableListOf<Signal>()
        val sentTo = mutableListOf<String>()
        val joined = mutableListOf<String>()
        val joinedTokens = mutableListOf<String>()
        val joinedUids = mutableListOf<UInt>()
        var joinedPeerOfflineMillis = 10_000L
        val renewedTokens = mutableListOf<String>()
        var connects = 0
        var disconnects = 0
        var renewals = 0
        var renewalError: CallingError? = null
        /** When set, Agora answers a renewal only once this completes. */
        var renewalWait: CompletableDeferred<Unit>? = null
        var currentMuted = false
        var currentSpeaker = true
        var microphoneCode = 0
        var routeCode = 0
        /** Every route the coordinator set, in order. */
        val routes = mutableListOf<AudioRoute>()
        var controlException: Exception? = null
        /** Like the native engine, it exists only between joinAudio and leaveAudio. */
        var engine = false
        private fun noEngine() = CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "No audio engine."))
        override fun connect(config: AgoraConnectionConfig, events: AgoraTransportEvents) { connects++; this.events = events }
        override fun publish(recipient: String, body: String, messageId: String) { sent += Json.decodeFromString<Signal>(body); sentTo += recipient }
        override fun joinAudio(callId: String, channel: String, uid: UInt, credentials: AgoraCredentials, onSpeaker: Boolean, disconnectDetectionTimeoutMillis: Long) {
            joinedPeerOfflineMillis = disconnectDetectionTimeoutMillis
            engine = true; currentSpeaker = onSpeaker; joined += callId; joinedTokens += credentials.rtcToken; joinedUids += uid
        }
        var leaveThrows = false
        override fun leaveAudio() { engine = false; if (leaveThrows) error("native leave failed") }
        /** The call whose audio devices are watched, from ringing until it ends. */
        var watchingDevices: String? = null
        override fun watchAudioDevices(callId: String) { watchingDevices = callId }
        override fun stopWatchingAudioDevices() { watchingDevices = null }
        override fun setMicrophoneMuted(muted: Boolean): CommandResult {
            controlException?.let { throw it }
            if (!engine) return noEngine()
            return audioControlResult(microphoneCode, "Set microphone").also {
                if (it is CommandResult.Accepted) currentMuted = muted
            }
        }
        /** Whether the engine holds the call: nothing sent or played. */
        var currentHeld = false
        override fun setOnHold(onHold: Boolean, microphoneMuted: Boolean): CommandResult {
            if (!engine) return noEngine()
            currentHeld = onHold
            return CommandResult.Accepted
        }
        /** Each time the microphone was turned on or off, in order. */
        val microphoneSwitches = mutableListOf<Boolean>()
        var microphoneOnRefused = false
        override fun setMicrophoneOn(on: Boolean): CommandResult {
            if (!engine) return noEngine()
            if (on && microphoneOnRefused) return audioControlResult(-1, "Turn the microphone on")
            microphoneSwitches += on
            return CommandResult.Accepted
        }
        override fun setAudioRoute(route: AudioRoute): CommandResult =
            if (!engine) noEngine() else audioControlResult(routeCode, "Set audio route").also {
                if (it is CommandResult.Accepted) { currentSpeaker = route == AudioRoute.SPEAKER; routes += route }
            }
        override suspend fun renewCredentials(credentials: AgoraCredentials, scope: AgoraCredentialScope): CallingError? {
            renewals++; renewedTokens += if (scope == AgoraCredentialScope.MEDIA) credentials.rtcToken else credentials.rtmToken
            renewalWait?.await()
            return renewalError
        }
        override fun disconnect() { disconnects++ }
    }
    internal suspend fun TestScope.ready(value: AgoraConnectionConfig = config, clock: CallClock? = null, credentials: CredentialSource = hostWithAudioToken, startOnSpeaker: Boolean = true): Pair<TestAgoraSession, FakeBridge> {
        val b = FakeBridge()
        val selectedClock = clock ?: object : CallClock {
            override fun wallMillis() = 1000 + testScheduler.currentTime
            override fun elapsedMillis() = testScheduler.currentTime
        }
        val s = TestAgoraSession(b, backgroundScope, clock = selectedClock, credentials = credentials, startOnSpeaker = { startOnSpeaker })
        assertIs<CommandResult.Accepted>(s.connect(value)); b.events.onReady(); runCurrent()
        assertTrue(s.state.value.ready)
        return s to b
    }
    internal fun message(action: SignalAction, id: String = "incoming", expires: Long = 31_000, channel: String = "first", version: Int = 1) = Json.encodeToString(Signal(id, action, channel, expires, version))
    // Every attempt needs its own call ID; a finished one is remembered and would never ring again.
    private var attempts = 0
    internal fun nextCallId() = "call-${++attempts}"
    internal suspend fun TestScope.accepted(s: TestAgoraSession, b: FakeBridge): String {
        val joinsBefore = b.joined.size
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first"))); val id = assertNotNull(s.state.value.active).callId
        assertEquals(joinsBefore, b.joined.size)
        b.events.onMessage("1002", message(SignalAction.ACCEPT, id)); runCurrent()
        assertEquals(joinsBefore + 1, b.joined.size)
        assertEquals(id, b.joined.last())
        return id
    }
    internal fun pushed(id: String, expires: Long = 31_000) =
        Signal(id, SignalAction.INVITE, "first", expires, metadata = buildJsonObject { put("caller_name", "User B") })
}

/** Thread-safe command facade. Results acknowledge commands; state/events report asynchronous outcomes. */
internal class TestAgoraSession(
    bridge: AgoraTransport,
    scope: CoroutineScope? = null,
    clock: CallClock = SystemCallClock(),
    credentials: CredentialSource = CredentialSource { null },
    startOnSpeaker: () -> Boolean = { true },
) {
    private val coordinator = CallCoordinator(bridge, scope, clock, credentials, startOnSpeaker)
    val pendingPushCount get() = coordinator.pendingPushCount
    val state = coordinator.state
    val providerState = coordinator.state
    val updates = coordinator.updates
    val backendMessages = coordinator.backendMessages
    val callState = coordinator.handlerState
    val durationSeconds get() = coordinator.durationSeconds
    suspend fun connect(config: AgoraConnectionConfig): CommandResult = coordinator.execute { coordinator.connect(config) }
    suspend fun useOptions(options: AgoraSessionOptions): CommandResult = coordinator.execute { coordinator.useOptions(options) }
    suspend fun startCall(request: AgoraCallRequest): CommandResult = coordinator.execute { coordinator.startCall(request) }
    suspend fun accept(callId: String): CommandResult = coordinator.execute { coordinator.accept(callId) }
    suspend fun reject(callId: String): CommandResult = coordinator.execute { coordinator.reject(callId) }
    suspend fun hangup(callId: String): CommandResult = coordinator.execute { coordinator.hangup(callId) }
    suspend fun end(callId: String, reason: CallEndReason?, error: CallingError? = null): CommandResult = coordinator.execute { coordinator.end(callId, reason, error) }
    suspend fun setMicrophoneMuted(callId: String, muted: Boolean): CommandResult = coordinator.execute { coordinator.setMicrophoneMuted(callId, muted) }
    suspend fun setOnHold(callId: String, onHold: Boolean): CommandResult = coordinator.execute { coordinator.setOnHold(callId, onHold) }
    suspend fun selectAudioRoute(callId: String, route: AudioRoute): CommandResult = coordinator.execute { coordinator.selectAudioRoute(callId, route) }
    suspend fun disconnect(): CommandResult = coordinator.execute { coordinator.disconnect() }
    fun ringFromPush(callerId: String, signal: Signal, rtcToken: String? = null) = coordinator.ringFromPush(callerId, signal, rtcToken)
    fun cancelFromPush(callId: String, reason: CallEndReason = CallEndReason.CANCELLED) = coordinator.cancelFromPush(callId, reason)
    fun dropPushes() = coordinator.dropPushes()
    fun ringing(callId: String) = coordinator.ringing(callId)
    fun dispose() = coordinator.dispose()
}
