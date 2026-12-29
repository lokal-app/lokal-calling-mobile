package com.lokalapps.sdk.calling.testkit

import com.lokalapps.sdk.calling.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * In-memory provider that follows the contract. Holds at most one call, like Agora.
 * Connect data must contain "user_id" and call data must contain "peer"; anything else is invalid configuration.
 * Calls started while offline fail with PROVIDER_UNAVAILABLE, like Agora.
 * Starts online when [connected], so tests that don't care about connecting can call at once.
 */
class FakeCallingProvider(
    private val scope: CoroutineScope,
    override val provider: CallingProvider = CallingProvider.AGORA,
    connected: Boolean = true,
) : CallingProviderHandler {
    override val metadata = ProviderMetadata("test-module", mapOf("test" to "test-vendor"))
    var ready = true
    var readinessThrows = false
    /** When true (like Agora), an invitation during a call is refused here and never emitted. */
    var answerBusyItself = true
    var setupGate: CompletableDeferred<Unit>? = null
    /** A connect that starts while this is set waits for it before it does anything, as a slow provider would. */
    var connectGate: CompletableDeferred<Unit>? = null
    /** A disconnect that starts while this is set waits for it before it does anything, as a slow provider would. */
    var disconnectGate: CompletableDeferred<Unit>? = null
    /** Thrown by the next startCall, to simulate a provider breaking the contract. */
    var startCallFailure: Exception? = null
    /** Every call accepted into setup, in order. */
    val started = mutableListOf<FakeProviderCall>()
    /** Returned by the next connect; Accepted marks the provider CONNECTED. */
    var connectResult: CommandResult = CommandResult.Accepted
    /** Data from every connect, in order. */
    val connects = mutableListOf<JsonObject>()
    /** The calling settings from the last connect. */
    var settings: CallingSettings? = null
        private set
    /** Whether a push wakes the callee, for each call started, in order. */
    val pushWakesCallees = mutableListOf<Boolean>()
    /** How each started call asked the other phone to show its caller. */
    val callers = mutableListOf<Caller>()
    private var credentials: CredentialSource? = null

    private val connectionState = MutableStateFlow(ProviderConnection(if (connected) ConnectionState.CONNECTED else ConnectionState.DISCONNECTED))
    override val connection: StateFlow<ProviderConnection> = connectionState.asStateFlow()
    /** The user the fake is logged in as, for a call's summary. */
    override var userId: String? = null

    override suspend fun connect(providerData: JsonObject, credentials: CredentialSource, settings: CallingSettings): CommandResult {
        connectGate?.await()
        connects += providerData
        this.settings = settings
        this.credentials = credentials
        // Like Agora: new data can't be applied during a call.
        if (current?.finished == false && providerData != connectedWith) {
            return CommandResult.Rejected(CallingError(CallingErrorCode.PROVIDER_BUSY, "A call is active."))
        }
        if (connectionState.value.state == ConnectionState.CONNECTED && providerData == connectedWith) return CommandResult.Accepted
        val result = if ("user_id" in providerData) connectResult
            else CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_CONFIGURATION, "Missing userId."))
        connectionState.value = when (result) {
            CommandResult.Accepted -> ProviderConnection(ConnectionState.CONNECTED)
            is CommandResult.Rejected -> ProviderConnection(ConnectionState.DISCONNECTED, result.error)
        }
        connectedWith = providerData.takeIf { result == CommandResult.Accepted }
        return result
    }
    /** The data it's connected with, or null. */
    var connectedWith: JsonObject? = null
        private set

    /** Pushes core handed over, oldest first. */
    val pushes = mutableListOf<CallPush>()
    /** When true (like Agora), a ring push rings its call at once, with no invitation needed. */
    var ringsFromPush = false
    /** The calls rung from pushes, by call ID. */
    val rungFromPush = mutableMapOf<String, FakeProviderCall>()
    override fun receivePush(push: CallPush) {
        pushes += push
        if (ringsFromPush && push.action == CallPushAction.RING) invite(push.callId, metadata = push.metadata)?.let { rungFromPush[push.callId] = it }
    }

    /** Loses the connection for good, as when a provider stops reconnecting by itself. */
    fun drop(error: CallingError) { connectionState.value = ProviderConnection(ConnectionState.DISCONNECTED, error) }

    /** Loses the connection for a moment, as when a provider reconnects by itself. */
    fun reconnecting() { connectionState.value = ProviderConnection(ConnectionState.RECONNECTING) }

    /** Gets the connection back after [reconnecting]. */
    fun reconnected() { connectionState.value = ProviderConnection(ConnectionState.CONNECTED) }

    /** Asks the host for credentials, as a real provider would when a token expires. */
    suspend fun requestCredentials(data: JsonObject): JsonObject? = checkNotNull(credentials) { "Connect first." }.request(data)

    private val invitations = MutableSharedFlow<ProviderCall>(extraBufferCapacity = Channel.UNLIMITED)
    override val incomingCalls: SharedFlow<ProviderCall> = invitations.asSharedFlow()
    private val forApp = MutableSharedFlow<JsonObject>(extraBufferCapacity = Channel.UNLIMITED)
    override val backendMessages: SharedFlow<JsonObject> = forApp.asSharedFlow()
    private val notRinging = MutableSharedFlow<String>(extraBufferCapacity = Channel.UNLIMITED)
    override val pushedCallsNotRinging: SharedFlow<String> = notRinging.asSharedFlow()
    /** The vendor says the pushed call [callId] is over, so it won't ring. */
    fun pushedCallIsOver(callId: String) { notRinging.tryEmit(callId) }
    /** The app's backend sends the app [body] through this provider. */
    fun backendSends(body: JsonObject) { forApp.tryEmit(body) }

    var current: FakeProviderCall? = null
        private set
    private var invitationCount = 0

    override fun readiness(): ProviderReadiness {
        if (readinessThrows) error("private-native-error")
        return when {
            connectionState.value.state != ConnectionState.CONNECTED -> ProviderReadiness.NotReady("not_connected", "Connect first.")
            ready -> ProviderReadiness.Ready
            else -> ProviderReadiness.NotReady("not_ready", "Prepare the provider first.")
        }
    }

    /** What core last set: whether new calls start on the speaker. */
    var startOnSpeaker = false
        private set
    override fun setStartOnSpeaker(enabled: Boolean) { startOnSpeaker = enabled }

    override fun startCall(callId: String, providerData: JsonObject, metadata: JsonObject?, pushWakesCallee: Boolean, callType: CallType, caller: Caller): ProviderCall {
        startCallFailure?.let { startCallFailure = null; throw it }
        pushWakesCallees += pushWakesCallee
        callers += caller
        val context = ProviderCallContext(callId, providerData, metadata = metadata, callType = callType, caller = caller)
        if ("peer" !in providerData) {
            return FakeProviderCall(context, failed(CallingErrorCode.INVALID_CONFIGURATION, "Missing peer."))
        }
        // Like Agora: a call never logs in by itself.
        if (connectionState.value.state != ConnectionState.CONNECTED) {
            return FakeProviderCall(context, failed(CallingErrorCode.PROVIDER_UNAVAILABLE, "Connect first."))
        }
        if (current?.finished == false) return FakeProviderCall(context, failed(CallingErrorCode.PROVIDER_BUSY, "A call is active."))
        val call = FakeProviderCall(context, ProviderCallState.Ongoing(CallPhase.PREPARING, audioRoute = if (startOnSpeaker) AudioRoute.SPEAKER else AudioRoute.EARPIECE))
        current = call
        started += call
        val gate = setupGate
        scope.launch {
            gate?.await()
            if (call.phase == CallPhase.PREPARING) call.move(CallPhase.OUTGOING)
        }
        return call
    }

    /** Simulates a remote invitation. While busy, it is refused here unless [answerBusyItself] is off. */
    fun invite(
        callId: String = "remote-business-call-${++invitationCount}",
        metadata: JsonObject? = null,
        /** How the invitation asks to show the caller. */
        caller: Caller = Caller(),
    ): FakeProviderCall? {
        if (answerBusyItself && current?.finished == false) return null
        val call = FakeProviderCall(
            ProviderCallContext(callId, buildJsonObject { put("peer", "remote-peer") }, metadata, caller = caller),
            ProviderCallState.Ongoing(CallPhase.INCOMING, audioRoute = if (startOnSpeaker) AudioRoute.SPEAKER else AudioRoute.EARPIECE),
        )
        current = call
        invitations.tryEmit(call)
        return call
    }

    override suspend fun disconnect(): CommandResult {
        disconnectGate?.await()
        current?.ended(CallEndReason.LOCAL_HANGUP)
        connectionState.value = ProviderConnection()
        connectedWith = null
        return CommandResult.Accepted
    }

    override fun dispose() {
        current?.ended(CallEndReason.DISPOSED)
    }

    private fun failed(code: CallingErrorCode, message: String) = ProviderCallState.Failed(CallingError(code, message))
}

/**
 * Two fake providers at once, one as Agora and one as Stream, for tests of what core does across providers.
 * Each holds at most one call of its own. Neither knows about the other: core alone keeps one call at a time.
 */
class TwoFakeProviders(scope: CoroutineScope, connected: Boolean = true) {
    val agora = FakeCallingProvider(scope, CallingProvider.AGORA, connected)
    val stream = FakeCallingProvider(scope, CallingProvider.STREAM, connected)
    val all = listOf(agora, stream)
    operator fun get(provider: CallingProvider): FakeCallingProvider = all.first { it.provider == provider }
}

class FakeProviderCall internal constructor(
    override val context: ProviderCallContext,
    initial: ProviderCallState,
) : ProviderCall {
    private val mutable = MutableStateFlow(initial)
    override val state: StateFlow<ProviderCallState> = mutable.asStateFlow()
    /** Set to stand in for a provider that can only mute its microphone on hold. */
    override var recordsWhileOnHold = false
    /** Set before the call ends, to stand in for a provider that measures its calls. */
    override var quality: CallQuality? = null
    override val liveQuality = MutableStateFlow<CallQuality?>(null)
    override val liveProviderStats = MutableStateFlow<JsonObject?>(null)
    override var providerStats: JsonObject? = null
        get() { statsFault?.let { throw it }; return field }
    /** Set to stand in for a provider whose own numbers can't be read when the call ends. */
    var statsFault: Exception? = null
    val finished get() = mutable.value !is ProviderCallState.Ongoing
    val phase get() = (mutable.value as? ProviderCallState.Ongoing)?.phase
    var lastRejectReason: RejectReason? = null
        private set

    fun move(phase: CallPhase) = ongoing { it.copy(phase = phase) }
    /** The call reached IN_CALL at [millis], in epoch milliseconds. */
    fun connectedAt(millis: Long) = ongoing { it.copy(phase = CallPhase.IN_CALL, connectedAtMillis = millis) }
    /** The call has lasted [seconds]: ending it now reports that duration. */
    fun lasted(seconds: Int) { lastedSeconds = seconds }
    private var lastedSeconds = 0
    /** The other phone says it is ringing (an outgoing call). */
    fun peerRings() = ongoing { it.copy(peer = PeerStatus.RINGING) }
    /** The sound moved to [route], as when earbuds connect. */
    fun routes(route: AudioRoute) = ongoing { it.copy(audioRoute = route) }
    /** Where the sound can play now, as when earbuds connect. */
    fun devices(vararg devices: AudioDevice) = ongoing { it.copy(audioDevices = devices.toList()) }
    /** The other phone put the call on hold ([held] false: it resumed). */
    fun peerHolds(held: Boolean = true) = ongoing { it.copy(peer = if (held) PeerStatus.ON_HOLD else PeerStatus.NONE) }
    /** The other phone lost its connection, and the call waits for it ([back]: it returned). */
    fun peerReconnects(back: Boolean = false) =
        ongoing { it.copy(phase = if (back) CallPhase.IN_CALL else CallPhase.RECONNECTING, peer = if (back) PeerStatus.NONE else PeerStatus.RECONNECTING) }
    /** How many times core said it is ringing this call. */
    var ringingCalls = 0
        private set
    override fun ringing() { ringingCalls++ }
    /** The call ended for [reason], as when the provider ends it itself. */
    fun ended(reason: CallEndReason) = finish(ProviderCallState.Ended(reason, lastedSeconds))
    /** The call failed with [error], as when the provider fails it itself. */
    fun failed(error: CallingError) = finish(ProviderCallState.Failed(error, lastedSeconds))

    /** Where accepting takes the call: IN_CALL, or CONNECTING for a call whose audio hasn't joined yet. */
    var acceptsTo = CallPhase.IN_CALL
    /** Runs once the call is answered, before [accept] returns: for a caller that is cancelled while it still waits. */
    var afterAccept: (suspend () -> Unit)? = null
    override suspend fun accept() = command(CallPhase.INCOMING) { move(acceptsTo) }.also { afterAccept?.invoke() }

    override suspend fun reject(reason: RejectReason) = command(CallPhase.INCOMING) {
        lastRejectReason = reason
        ended(if (reason == RejectReason.BUSY) CallEndReason.BUSY else CallEndReason.DECLINED)
    }

    override suspend fun hangup() = command {
        ended(if (phase == CallPhase.PREPARING || phase == CallPhase.OUTGOING) CallEndReason.CANCELLED else CallEndReason.LOCAL_HANGUP)
    }

    /** When set, [end] and [fail] are refused with it and the call goes on, as a provider breaking the contract would. */
    var endRefusedWith: CallingError? = null

    override suspend fun end(reason: CallEndReason) = endRefusedWith?.let { CommandResult.Rejected(it) } ?: command { ended(reason) }

    override suspend fun fail(error: CallingError) = endRefusedWith?.let { CommandResult.Rejected(it) } ?: command { failed(error) }

    override suspend fun setMicrophoneMuted(muted: Boolean) = command(*AUDIO_COMMAND_PHASES) {
        ongoing { it.copy(microphoneMuted = muted) }
    }


    /** Takes a listed route, or the earpiece or speaker while nothing is listed. */
    override suspend fun selectAudioRoute(route: AudioRoute): CommandResult {
        val now = mutable.value as? ProviderCallState.Ongoing
        val listed = now?.audioDevices.orEmpty().map { it.route }.ifEmpty { listOf(AudioRoute.EARPIECE, AudioRoute.SPEAKER) }
        if (route !in listed) return CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "$route isn't connected."))
        return command(*AUDIO_COMMAND_PHASES) { ongoing { it.copy(audioRoute = route) } }
    }

    /** Holds from IN_CALL or RECONNECTING, as core asks while the user is on a phone call. */
    override suspend fun setOnHold(onHold: Boolean) = command(CallPhase.IN_CALL, CallPhase.RECONNECTING) {
        ongoing { it.copy(onHold = onHold) }
    }

    override fun toString() = "FakeProviderCall(callId=${context.callId})"

    private inline fun command(vararg phases: CallPhase, action: () -> Unit): CommandResult {
        val current = phase
        if (current == null || (phases.isNotEmpty() && current !in phases)) {
            return CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "Call does not accept this command now."))
        }
        action()
        return CommandResult.Accepted
    }

    private inline fun ongoing(change: (ProviderCallState.Ongoing) -> ProviderCallState.Ongoing) {
        val value = mutable.value as? ProviderCallState.Ongoing ?: return
        mutable.value = change(value)
    }

    private fun finish(outcome: ProviderCallState) {
        if (!finished) mutable.value = outcome
    }
}

/** Drives [FakeCallingProvider] through the shared contract. */
class FakeProviderDriver(override val handler: FakeCallingProvider) : ProviderTestDriver {
    override val connectData = buildJsonObject { put("user_id", "1001") }
    override val invalidConnectData = buildJsonObject { put("unexpected", true) }
    override val validCallId = "backend-call"
    override val validProviderData = buildJsonObject { put("peer", "remote-user") }
    override val invalidProviderData = buildJsonObject { put("unexpected", true) }
    override fun holdSetup() { handler.setupGate = CompletableDeferred() }
    override fun releaseSetup() { handler.setupGate?.complete(Unit); handler.setupGate = null }
    override fun remoteAnswers(call: ProviderCall) { (call as FakeProviderCall).move(CallPhase.IN_CALL) }
    override fun remoteInvites(metadata: JsonObject?) { handler.invite(metadata = metadata) }
    override fun remoteHangsUp(call: ProviderCall) {
        val fake = call as FakeProviderCall
        // A caller who gives up before we answer cancels; otherwise they hung up.
        fake.ended(if (fake.phase == CallPhase.INCOMING) CallEndReason.CANCELLED else CallEndReason.REMOTE_HANGUP)
    }
}

/** Mute and speaker work from ringing on; only PREPARING refuses them. */
private val AUDIO_COMMAND_PHASES = arrayOf(CallPhase.OUTGOING, CallPhase.INCOMING, CallPhase.CONNECTING, CallPhase.IN_CALL, CallPhase.RECONNECTING)
