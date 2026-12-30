package com.lokalapps.sdk.calling.stream.call

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.calling.stream.common.*
import com.lokalapps.sdk.calling.stream.streamMetadata
import com.lokalapps.sdk.calling.CallPush
import com.lokalapps.sdk.calling.CallPushAction
import com.lokalapps.sdk.core.logging.Log
import kotlin.concurrent.Volatile
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.JsonObject

/**
 * Stream's provider. Stream owns ringing: it carries ring, accept and reject between the phones, so this class
 * only follows those events and one call's state. It holds one call at a time, like Agora.
 *
 * Everything here runs on [scope]'s dispatcher. A transport reports its events there too.
 * Registration doesn't create Stream's client; connecting does.
 */
internal class StreamCallingHandler(
    private val transport: () -> StreamTransport,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val clock: CallClock = SystemCallClock(),
) : CallingProviderHandler {
    override val provider = CallingProvider.STREAM
    override val metadata = streamMetadata

    private val connectionStatus = MutableStateFlow(ProviderConnection())
    override val connection: StateFlow<ProviderConnection> = connectionStatus.asStateFlow()
    override val userId: String? get() = config?.userId

    override fun readiness(): ProviderReadiness =
        if (connected) ProviderReadiness.Ready
        else ProviderReadiness.NotReady(NOT_CONNECTED, "Connect Stream before making calls.")

    private val connected get() = connectionStatus.value.state == ConnectionState.CONNECTED

    // Set by core; each new call reads it when it's created.
    @Volatile private var startOnSpeaker = false
    override fun setStartOnSpeaker(enabled: Boolean) { startOnSpeaker = enabled }
    private val startRoute get() = if (startOnSpeaker) AudioRoute.SPEAKER else AudioRoute.EARPIECE

    private val invitations = MutableSharedFlow<ProviderCall>(extraBufferCapacity = Channel.UNLIMITED)
    override val incomingCalls: SharedFlow<ProviderCall> = invitations.asSharedFlow()

    private val forApp = MutableSharedFlow<JsonObject>(extraBufferCapacity = Channel.UNLIMITED)
    override val backendMessages: SharedFlow<JsonObject> = forApp.asSharedFlow()
    private val notRinging = MutableSharedFlow<String>(extraBufferCapacity = Channel.UNLIMITED)
    override val pushedCallsNotRinging: SharedFlow<String> = notRinging.asSharedFlow()

    /** One login. A new connect makes a new one, so events of an old login are ignored. */
    private inner class Session(val stream: StreamTransport) : StreamTransportEvents {
        private val live get() = session === this
        override fun onConnected() {
            if (!live) return
            connectionStatus.value = ProviderConnection(ConnectionState.CONNECTED)
            loginBack()
            ringPushed(this)
        }
        override fun onReconnecting() {
            if (!live || !connected) return
            connectionStatus.value = ProviderConnection(ConnectionState.RECONNECTING)
            loginLost(this, null)
        }
        override fun onDisconnected(error: CallingError?) {
            if (!live) return
            // Stream asked for a new token and the host had none. Stream's own error then rarely says so.
            val shown = if (error != null && hostGaveNoToken && error.code != CallingErrorCode.CREDENTIAL_FAILURE) {
                streamTokenRefused("the host gave no new token. ${error.message}", error.providerCode)
            } else error
            connectionStatus.value = ProviderConnection(ConnectionState.DISCONNECTED, shown)
            loginLost(this, shown)
        }
        override fun onRing(invitation: StreamInvitation) { if (live) ring(this, invitation) }
        override fun onAccepted(callId: String) { if (live) accepted(this, callId) }
        override fun onRejected(callId: String, reason: String?) { if (live) rejected(callId, reason) }
        override fun onAnsweredOnOtherDevice(callId: String, accepted: Boolean) { if (live) answeredOnOtherDevice(callId, accepted) }
        override fun onEnded(callId: String, reason: String?) { if (live) endedByPeer(this, callId, reason) }
        override fun onRemoteJoined(callId: String) {
            val call = ongoingCall(callId)?.takeIf { live } ?: return
            call.remoteJoined = true
            call.peerLeft = false
            call.peerTimer?.cancel()
            settle(call)
            showRecovery(call)
        }
        override fun onMessage(callId: String, senderId: String, message: JsonObject) { if (live) message(this, callId, senderId, message) }
        override fun onCustomData(callId: String, senderId: String, custom: JsonObject) { if (live) customData(this, callId, senderId, custom) }
        override fun onRemoteLeft(callId: String) { if (live) remoteLeft(this, callId) }
        override fun onCallReconnecting(callId: String) { if (live) reconnecting(this, callId) }
        override fun onCallStats(callId: String, stats: StreamStats) {
            // Audio that joined while the call rings has no numbers worth keeping yet. Once the call is answered they all count,
            // the first ones too: some are sent only when they change.
            val call = ongoingCall(callId)?.takeIf { live && it.phase != CallPhase.PREPARING && it.phase != CallPhase.OUTGOING } ?: return
            val now = clock.elapsedMillis()
            call.stats.add(stats, now)
            call.live.value = call.stats.snapshot(now); call.liveStats.value = call.stats.liveProviderStats()
        }
        override fun onSoundFlowing(callId: String) {
            // A call still ringing has no sound yet, whatever audio joined early says.
            val call = ongoingCall(callId)?.takeIf { live && it.phase != CallPhase.PREPARING && it.phase != CallPhase.OUTGOING } ?: return
            call.soundFlowing = true
            settle(call)
        }
        override fun onAudioDevices(callId: String, devices: List<AudioDevice>, selected: AudioRoute?) {
            val call = ongoingCall(callId)?.takeIf { live && it.joined } ?: return
            // Stream moves the sound by itself when a headset connects or leaves, so the route follows what it says.
            // When it doesn't say where the sound plays, the route stays if it is listed. A phone with no earpiece
            // lists only its speaker, and the sound is there.
            call.update { state ->
                val route = selected ?: state.audioRoute.takeIf { kept -> devices.any { it.route == kept } } ?: devices.firstOrNull()?.route ?: state.audioRoute
                state.copy(audioDevices = devices, audioRoute = route)
            }
        }
        override fun onCallReconnected(callId: String) {
            val call = ongoingCall(callId)?.takeIf { live && it.reconnecting } ?: return
            call.reconnecting = false
            call.timer?.cancel()
            showRecovery(call)
        }
        override fun onCallFailed(callId: String, error: CallingError) {
            val call = ongoingCall(callId)?.takeIf { live } ?: return
            finish(call, ProviderCallState.Failed(error))
            stream.leave(call.ref)
        }
        /** Whether the host's last answer to this login's token request had no token. A login that then fails is a credential failure. */
        private var hostGaveNoToken = false
        override suspend fun userToken(): String? = if (live) requestToken().also { hostGaveNoToken = it == null } else null
    }

    private var session: Session? = null
    private var config: StreamConnectPayload? = null
    private var settings = CallingSettings()
    // Replaced on every connect; Stream asks through it when its token expires.
    private var credentialSource: CredentialSource? = null

    private var current: StreamProviderCall? = null
    /** IDs of calls that ended, newest last: a ring for one of them is a duplicate. */
    private val finishedCallIds = ArrayDeque<String>()

    private fun ongoingCall(callId: String) = current?.takeIf { it.context.callId == callId && it.ongoing != null }

    private suspend fun <T> onScope(block: suspend CoroutineScope.() -> T): T = withContext(scope.coroutineContext.minusKey(Job), block)

    private fun rejectedWith(code: CallingErrorCode, message: String) = CommandResult.Rejected(CallingError(code, message))
    private fun invalidState() = rejectedWith(CallingErrorCode.INVALID_STATE, "The call does not accept this command now.")

    // Connection

    override suspend fun connect(providerData: JsonObject, credentials: CredentialSource, settings: CallingSettings): CommandResult = onScope {
        val payload = try { StreamPayloadReader.read(StreamConnectPayload.serializer(), providerData) }
            catch (e: Exception) {
                reportUnexpected("invalid_connect_data", mapOf("provider_data" to providerData.toString()), e) { "Invalid Stream connect payload: $providerData, problem=$e" }
                return@onScope rejectedWith(CallingErrorCode.INVALID_CONFIGURATION, "Invalid Stream connect payload: ${StreamPayloadReader.problem(e)}.")
            }
        // A refused connect changes nothing: the login in use keeps its own token source and settings.
        if (current?.ongoing != null && !(connected && payload == config)) {
            return@onScope rejectedWith(CallingErrorCode.PROVIDER_BUSY, "A Stream call is already active.")
        }
        credentialSource = credentials
        this@StreamCallingHandler.settings = settings
        if (connected && payload == config) return@onScope CommandResult.Accepted
        session?.stream?.disconnect()
        val login = Session(transport())
        session = login
        config = payload
        connectionStatus.value = ProviderConnection(ConnectionState.CONNECTING)
        login.stream.connect(payload, login)
        val settled = withTimeoutOrNull(settings.providerConnectionTimeoutMillis) {
            connectionStatus.first { it.state != ConnectionState.CONNECTING }
        }
        when {
            // A newer connect, a disconnect or dispose took over: that one owns the connection now.
            session !== login -> rejectedWith(CallingErrorCode.DISPOSED, "Stream setup was stopped.")
            settled == null -> {
                login.stream.disconnect()
                session = null
                config = null
                val error = CallingError(CallingErrorCode.TIMEOUT, "Stream connection timed out.")
                connectionStatus.value = ProviderConnection(ConnectionState.DISCONNECTED, error)
                CommandResult.Rejected(error)
            }
            settled.state == ConnectionState.CONNECTED -> CommandResult.Accepted
            else -> CommandResult.Rejected(settled.error ?: CallingError(CallingErrorCode.PROVIDER_FAILURE, "Stream did not connect."))
        }
    }

    private suspend fun requestToken(): String? {
        val userId = config?.userId ?: return null
        val source = credentialSource ?: return null
        val ask = StreamPayloadReader.write(StreamTokenAsk.serializer(), StreamTokenAsk(userId))
        Log.d { "Asking the host for a Stream token: $ask" }
        val answer = withTimeoutOrNull(settings.credentialRequestTimeoutMillis) { source.request(ask) }
        Log.d { "The host answered: $answer" }
        if (answer == null) return null
        val token = try { StreamPayloadReader.read(StreamTokenAnswer.serializer(), answer).userToken?.takeIf { it.isNotBlank() } }
            catch (e: Exception) { null }
        if (token == null) reportUnexpected("token_answer_without_token", mapOf("request" to ask.toString(), "answer" to answer.toString())) {
            "The host's answer has no usable Stream token: request=$ask, answer=$answer"
        }
        return token
    }

    override suspend fun disconnect(): CommandResult = onScope {
        val login = session
        val told = current?.let { endLocally(it, ProviderCallState.Ended(CallEndReason.LOCAL_HANGUP), StreamRejectReason.DECLINE) }
        // Detached first, so no call starts on a connection that is closing, and nothing it says during the wait
        // counts: a reconnect then would show CONNECTED with no login.
        session = null
        config = null
        connectionStatus.value = ProviderConnection()
        // Let the other phone hear of it before the connection closes, but don't wait long. A connect made during
        // the wait has its own login, which this leaves alone.
        // The login is detached, so nothing else can close it: it closes even if the caller is cancelled in the wait.
        try { withTimeoutOrNull(TELL_PEER_TIMEOUT_MILLIS) { told?.join() } } finally { login?.stream?.disconnect() }
        CommandResult.Accepted
    }

    override fun dispose() {
        current?.let { endLocally(it, ProviderCallState.Ended(CallEndReason.DISPOSED), StreamRejectReason.DECLINE) }
        session?.stream?.disconnect()
        session = null
        config = null
        connectionStatus.value = ProviderConnection(ConnectionState.CLOSED)
    }

    // Outgoing calls

    override fun startCall(callId: String, providerData: JsonObject, metadata: JsonObject?, pushWakesCallee: Boolean, callType: CallType, caller: Caller): ProviderCall {
        val context = ProviderCallContext(callId, providerData, metadata = metadata, callType = callType, caller = caller)
        fun failed(code: CallingErrorCode, message: String, type: String = DEFAULT_STREAM_CALL_TYPE, providerCode: String? = null) =
            StreamProviderCall(context, ProviderCallState.Failed(CallingError(code, message, providerCode)), this, StreamCallRef(type, callId), outgoing = true)

        val payload = try { StreamPayloadReader.read(StreamCallPayload.serializer(), providerData) }
            catch (e: Exception) {
                reportUnexpected("invalid_call_data", mapOf("call_id" to callId, "provider_data" to providerData.toString()), e) { "Invalid Stream call payload: $providerData, problem=$e" }
                return failed(CallingErrorCode.INVALID_CONFIGURATION, "Invalid Stream call payload: ${StreamPayloadReader.problem(e)}.")
            }
        // A call never logs in by itself.
        val login = session?.takeIf { connected }
            ?: return failed(CallingErrorCode.PROVIDER_UNAVAILABLE, "Connect Stream before making calls.", payload.streamCallType, NOT_CONNECTED)
        if (current?.ongoing != null) return failed(CallingErrorCode.PROVIDER_BUSY, "A Stream call is already active.", payload.streamCallType)

        val call = StreamProviderCall(
            context, ProviderCallState.Ongoing(CallPhase.PREPARING, audioRoute = startRoute), this,
            StreamCallRef(payload.streamCallType, callId), outgoing = true, peerId = payload.peerId,
            recordsWhileOnHold = login.stream.recordsWhileOnHold,
        )
        current = call
        val custom = StreamPayloadReader.write(StreamCallCustom.serializer(), StreamCallCustom(metadata, callType.code, caller.name, caller.imageUrl))
        call.work = scope.launch {
            call.ringRequested = true
            // The ring time sent is only Stream's backstop: this handler's ring and connect timers end the call first.
            // Stream may start ringing before this request returns, and the handler's ring timer starts only then,
            // so the request's own time is part of it.
            var answered = false
            val backstop = settings.callStepTimeoutMillis + settings.incomingCallRingTimeoutMillis + settings.callMediaConnectionTimeoutMillis
            val error = withTimeoutOrNull(settings.callStepTimeoutMillis) {
                login.stream.ring(call.ref, payload.peerId, custom, backstop)
                    .also { answered = true }
            }
            // The other phone may have answered, or the call ended, before the request came back or ran out of time.
            // Then the call has moved on, and a late result must not fail or withdraw it.
            if (call.phase != CallPhase.PREPARING) return@launch
            if (!answered) {
                // The request may still reach Stream, so the ring is withdrawn too.
                tell(login) { reject(call.ref, StreamRejectReason.CANCEL) }
                return@launch finish(call, ProviderCallState.Failed(CallingError(CallingErrorCode.TIMEOUT, "Stream did not start the call in time.")))
            }
            if (error != null) return@launch finish(call, ProviderCallState.Failed(error))
            call.update { it.copy(phase = CallPhase.OUTGOING) }
            startTimer(call, settings.incomingCallRingTimeoutMillis) {
                endLocally(call, ProviderCallState.Ended(CallEndReason.NO_ANSWER), StreamRejectReason.CANCEL)
            }
            // Joining takes Stream a few seconds, so the caller's audio joins while the other phone rings, where the
            // backend asks for that. Its microphone stays off until that phone answers, and then only the microphone
            // is left to start.
            if (config?.joinWhileRinging == true && login.stream.joinsWhileRinging) call.earlyJoin = scope.launch {
                val route = call.ongoing?.audioRoute ?: return@launch
                val error = login.stream.join(call.ref, microphoneMuted = true, route)
                // The join after the answer tries again.
                if (error != null) Log.i { "Stream's audio did not join while the call rang: callId=${call.context.callId}, error=$error" }
            }
        }
        return call
    }

    private fun accepted(login: Session, callId: String) {
        val call = ongoingCall(callId)?.takeIf { it.outgoing } ?: return
        if (call.phase != CallPhase.PREPARING && call.phase != CallPhase.OUTGOING) return
        connecting(call)
        // A join that began while the call rang ends first: Stream can't run two joins of one call at once.
        val early = call.earlyJoin
        call.work = scope.launch {
            early?.join()
            join(login, call)
        }
    }

    private fun rejected(callId: String, reason: String?) {
        val call = ongoingCall(callId)?.takeIf { it.outgoing } ?: return
        if (call.phase != CallPhase.PREPARING && call.phase != CallPhase.OUTGOING) return
        val outcome = when (reason) {
            StreamRejectReason.BUSY -> CallEndReason.BUSY
            StreamRejectReason.TIMEOUT -> CallEndReason.NO_ANSWER
            else -> CallEndReason.DECLINED
        }
        val early = call.earlyJoin != null
        finish(call, ProviderCallState.Ended(outcome))
        if (early) session?.stream?.leave(call.ref)
    }

    // Pushes

    /** Ring pushes whose calls haven't rung yet, by call ID: Stream isn't connected yet. */
    private val pushedRings = LinkedHashMap<String, PushedRing>()

    /** A ring push kept until Stream is connected, with the time the backend says the ring stops. */
    private inner class PushedRing(val ref: StreamCallRef, val expiresAt: Long?) {
        fun expired() = expiresAt != null && clock.wallMillis() - expiresAt >= RING_CLOCK_ALLOWANCE_MILLIS
    }
    /** Calls a cancel push stopped. A ring for one of them, from a push or from Stream, comes too late to ring. */
    private val cancelledCallIds = ArrayDeque<String>()

    override fun receivePush(push: CallPush) {
        scope.launch {
            val callId = push.callId
            when (push.action) {
                CallPushAction.RING -> {
                    val data = try { StreamPayloadReader.read(StreamPushPayload.serializer(), push.providerData) }
                        catch (e: Exception) {
                            return@launch reportUnexpected("unreadable_push_provider_data", mapOf("call_id" to callId, "push" to push.toJson()), e) {
                                "Ignored call push: unreadable provider data (${e.message}), push=${push.toJson()}"
                            }
                        }
                    if (current?.context?.callId == callId || callId in finishedCallIds || callId in cancelledCallIds) {
                        return@launch Log.i { "Ignored call push: the call already rang or ended here, callId=$callId" }
                    }
                    pushedRings.remove(callId)
                    pushedRings[callId] = PushedRing(StreamCallRef(data.callType, callId), push.expiresAt)
                    if (pushedRings.size > MAX_PUSHED_RINGS) pushedRings.remove(pushedRings.keys.first())
                    // Core connects Stream for the push. The call rings once it is connected.
                    session?.takeIf { connected }?.let { ringPushed(it) }
                }
                CallPushAction.CANCEL -> {
                    pushedRings.remove(callId)
                    cancelledCallIds.addLast(callId)
                    if (cancelledCallIds.size > REMEMBERED_CALLS) cancelledCallIds.removeFirst()
                    val call = ongoingCall(callId)?.takeIf { !it.outgoing && it.phase == CallPhase.INCOMING } ?: return@launch
                    Log.i { "A push stopped the ring: callId=$callId, reason=${push.cancelReason}" }
                    finish(call, ProviderCallState.Ended(push.cancelReason))
                }
            }
        }
    }

    /**
     * Rings the pushed calls that Stream says are still ringing. Stream doesn't repeat a ring to a phone that
     * connects after it, so each call is asked for. Asking also starts the call's events for this phone.
     */
    private fun ringPushed(login: Session) {
        val rings = pushedRings.values.toList()
        pushedRings.clear()
        rings.forEach { pushed ->
            val ref = pushed.ref
            scope.launch {
                // Connecting can take longer than the ring had left. Asked again after Stream answers, which takes time too.
                if (pushed.expired()) {
                    notRinging.tryEmit(ref.id)
                    return@launch Log.i { "The pushed call stopped ringing before Stream connected: callId=${ref.id}, expiresAt=${pushed.expiresAt}" }
                }
                val answer = login.stream.ringing(ref)
                if (session !== login) return@launch
                // Stream's own ring may have come first, and the call may be answered or over by now. Then it is this
                // handler's already: nothing is taken down, and its audio isn't left.
                if (current?.context?.callId == ref.id || ref.id in finishedCallIds) return@launch
                val invitation = when (answer) {
                    is StreamRingAnswer.Ringing -> answer.invitation
                    StreamRingAnswer.Over -> {
                        // Core has shown the push already: on iOS, a call screen. It comes down now.
                        notRinging.tryEmit(ref.id)
                        return@launch Log.i { "The pushed call isn't ringing any more: callId=${ref.id}" }
                    }
                    // Nothing is taken down: the call may still be ringing, and what the push showed ends when it expires.
                    StreamRingAnswer.Unknown -> return@launch Log.w { "Stream couldn't say whether the pushed call still rings, so it doesn't ring here: callId=${ref.id}" }
                }
                if (pushed.expired()) {
                    Log.i { "The pushed call stopped ringing while Stream was asked: callId=${ref.id}, expiresAt=${pushed.expiresAt}" }
                    notRinging.tryEmit(ref.id)
                    // Asking made this phone watch the call. Nothing rings, so it stops.
                    return@launch login.stream.leave(ref)
                }
                Log.i { "Ringing a pushed call: callId=${ref.id}, caller=${invitation.callerId}" }
                ring(login, invitation)
            }
        }
    }

    // Incoming calls

    private fun ring(login: Session, invitation: StreamInvitation) {
        val callId = invitation.call.id
        // Stream can deliver a ring twice, and a ring for a call that already ended here is stale.
        if (current?.context?.callId == callId || callId in finishedCallIds || callId in cancelledCallIds) return
        val ours = current?.takeIf { it.ongoing != null }
        if (ours != null) {
            // Both called each other at once. Both phones compare the same two IDs, so they agree:
            // the smaller call ID goes on. The other phone cancels its own call and rings for it.
            val crossed = ours.outgoing && ours.peerId == invitation.callerId &&
                (ours.phase == CallPhase.PREPARING || ours.phase == CallPhase.OUTGOING)
            if (!crossed || callId >= ours.context.callId) {
                if (crossed) Log.i { "Calls crossed with ${invitation.callerId}; ours goes on: ours=${ours.context.callId}, theirs=$callId" }
                // On a call already: answer busy here, as Agora does, and don't ring.
                tell(login) { reject(invitation.call, StreamRejectReason.BUSY) }
                return
            }
        }
        val custom = try { StreamPayloadReader.read(StreamCallCustom.serializer(), invitation.custom) }
            catch (e: Exception) {
                reportUnexpected("unreadable_call_custom", mapOf("call_id" to callId, "custom" to invitation.custom.toString()), e) { "Refused a Stream ring with unreadable call data: ${invitation.custom}, problem=$e" }
                // Its call type can't be trusted either, so it never rings.
                tell(login) { reject(invitation.call, StreamRejectReason.DECLINE) }
                return
            }
        // A type this SDK doesn't make never rings as audio.
        val callType = CallType.fromCode(custom.callType) ?: run {
            reportUnexpected("unsupported_call_type", mapOf("call_id" to callId, "call_type" to custom.callType)) { "Refused a Stream ring of type ${custom.callType}: callId=$callId" }
            tell(login) { reject(invitation.call, StreamRejectReason.DECLINE) }
            return
        }
        // Only now, with their call known to be good: a ring that is refused must leave our own call alone.
        if (ours != null) {
            Log.i { "Calls crossed with ${invitation.callerId}; theirs goes on: ours=${ours.context.callId}, theirs=$callId" }
            endLocally(ours, ProviderCallState.Ended(CallEndReason.CANCELLED), StreamRejectReason.CANCEL)
        }
        val providerData = StreamPayloadReader.write(StreamIncomingPayload.serializer(), StreamIncomingPayload(invitation.callerId, invitation.call.type))
        val call = StreamProviderCall(
            ProviderCallContext(callId, providerData, custom.metadata, callType, custom.caller),
            ProviderCallState.Ongoing(CallPhase.INCOMING, audioRoute = startRoute), this, invitation.call, outgoing = false,
            peerId = invitation.callerId, recordsWhileOnHold = login.stream.recordsWhileOnHold,
        )
        current = call
        startTimer(call, settings.incomingCallRingTimeoutMillis) {
            endLocally(call, ProviderCallState.Ended(CallEndReason.NO_ANSWER), StreamRejectReason.TIMEOUT)
        }
        invitations.tryEmit(call)
    }

    /**
     * The user answered on another of their devices, so this one stops ringing. Stream already has the answer, so
     * nothing is sent. Only a call still ringing here ends: this device's own answer has left that phase by now.
     */
    private fun answeredOnOtherDevice(callId: String, accepted: Boolean) {
        val call = ongoingCall(callId)?.takeIf { !it.outgoing && it.phase == CallPhase.INCOMING } ?: return
        finish(call, ProviderCallState.Ended(if (accepted) CallEndReason.ANSWERED_ELSEWHERE else CallEndReason.DECLINED))
    }

    internal suspend fun accept(call: StreamProviderCall): CommandResult = onScope {
        if (call.phase != CallPhase.INCOMING) return@onScope invalidState()
        val login = session ?: return@onScope invalidState()
        connecting(call)
        call.work = scope.launch {
            val error = login.stream.accept(call.ref)
            if (error != null) return@launch failAndLeave(login, call, error)
            join(login, call)
        }
        CommandResult.Accepted
    }

    internal suspend fun reject(call: StreamProviderCall, reason: RejectReason): CommandResult = onScope {
        if (call.phase != CallPhase.INCOMING) return@onScope invalidState()
        val busy = reason == RejectReason.BUSY
        endLocally(call, ProviderCallState.Ended(if (busy) CallEndReason.BUSY else CallEndReason.DECLINED), if (busy) StreamRejectReason.BUSY else StreamRejectReason.DECLINE)
        CommandResult.Accepted
    }

    // Both directions

    /** The call was answered: wait for both phones' audio, but not forever. */
    private fun connecting(call: StreamProviderCall) {
        call.update { it.copy(phase = CallPhase.CONNECTING, peer = PeerStatus.NONE) }
        startTimer(call, settings.callMediaConnectionTimeoutMillis) {
            // Both phones' audio joined, and only the word that sound flows is missing: the call is connected.
            if (call.joined && call.remoteJoined) { call.soundFlowing = true; return@startTimer settle(call) }
            val login = session
            finish(call, ProviderCallState.Failed(CallingError(CallingErrorCode.TIMEOUT, "The call's audio did not connect in time.")))
            login?.stream?.leave(call.ref)
        }
    }

    private suspend fun join(login: Session, call: StreamProviderCall) {
        val asked = call.ongoing ?: return
        // Only this join's word counts. A join made while the call rang had its microphone off, and sent none.
        call.soundFlowing = false
        val error = login.stream.join(call.ref, asked.microphoneMuted, asked.audioRoute)
        if (error != null) return failAndLeave(login, call, error)
        val now = call.ongoing ?: return
        call.joined = true
        call.stats.start(clock.elapsedMillis())
        silenceStats(call)
        // What the user chose while the audio was joining.
        // A choice Stream refuses goes back to what the audio joined with, so the state says what is true.
        if (now.microphoneMuted != asked.microphoneMuted) {
            val result = login.stream.setMicrophoneMuted(now.microphoneMuted)
            if (result is CommandResult.Rejected) {
                Log.w { "Stream refused the microphone choice made while joining: callId=${call.context.callId}, result=$result" }
                call.update { it.copy(microphoneMuted = asked.microphoneMuted) }
                // The numbers were told of the refused choice.
                silenceStats(call)
            }
        }
        if (now.audioRoute != asked.audioRoute) {
            val result = login.stream.setAudioRoute(now.audioRoute)
            if (result is CommandResult.Rejected) {
                Log.w { "Stream refused the audio route chosen while joining: callId=${call.context.callId}, result=$result" }
                call.update { it.copy(audioRoute = asked.audioRoute) }
            }
        }
        settle(call)
    }

    /**
     * IN_CALL once both phones' audio has joined and, where the transport says so, the sound flows both ways.
     * Joined audio takes a moment more to carry sound, and the call would show as connected before anyone is heard.
     * The wait for the sound is short: a phone that joins muted sends none.
     */
    private fun settle(call: StreamProviderCall) {
        if (!call.joined || !call.remoteJoined || call.phase != CallPhase.CONNECTING) return
        if (!call.soundFlowing && session?.stream?.saysWhenSoundFlows == true) {
            if (call.soundTimer == null) call.soundTimer = scope.launch {
                delay(SOUND_WAIT_MILLIS)
                Log.i { "No word that the sound flows, so the call connects without it: callId=${call.context.callId}" }
                call.soundFlowing = true
                settle(call)
            }
            return
        }
        call.soundTimer?.cancel()
        call.timer?.cancel()
        call.connectedAtElapsed = clock.elapsedMillis()
        val connectedAt = clock.wallMillis()
        call.update { it.copy(phase = CallPhase.IN_CALL, connectedAtMillis = connectedAt) }
        session?.let { waitForLogin(it, call) }
    }

    // Messages between the phones

    /** Core is ringing this incoming call: tell the caller, so it can show that this phone rings. */
    internal fun ringing(call: StreamProviderCall) {
        scope.launch {
            val login = session ?: return@launch
            if (call.phase == CallPhase.INCOMING) say(login, call, StreamCallMessageType.RINGING)
        }
    }

    private fun say(login: Session, call: StreamProviderCall, type: String) =
        tell(login) {
            val body = StreamPayloadReader.write(StreamCallMessage.serializer(), StreamCallMessage(type))
            Log.d { "Message sent: callId=${call.context.callId}, body=$body" }
            send(call.ref, body)
        }

    /** A message from the call's other user. Anyone else's is ignored: any member of a Stream call can send one. */
    private fun message(login: Session, callId: String, senderId: String, body: JsonObject) {
        Log.d { "Message received: callId=$callId, sender=$senderId, body=$body" }
        val call = ongoingCall(callId) ?: return
        if (senderId != call.peerId) return Log.i { "Ignored a Stream call message from $senderId, who isn't the other user: callId=$callId, body=$body" }
        val message = try { StreamPayloadReader.read(StreamCallMessage.serializer(), body) }
            catch (e: Exception) {
                return reportUnexpected("unreadable_call_message", mapOf("call_id" to callId, "body" to body.toString()), e) { "Unreadable Stream call message: $body, problem=$e" }
            }
        when (message.type) {
            // The request to ring may not have returned yet, so a call still being set up counts too.
            StreamCallMessageType.RINGING -> if (call.outgoing && (call.phase == CallPhase.PREPARING || call.phase == CallPhase.OUTGOING)) {
                call.update { it.copy(peer = PeerStatus.RINGING) }
            }
            StreamCallMessageType.HOLD, StreamCallMessageType.RESUME -> if (call.phase == CallPhase.IN_CALL || call.phase == CallPhase.RECONNECTING) {
                call.peerOnHold = message.type == StreamCallMessageType.HOLD
                showRecovery(call)
            }
            StreamCallMessageType.ENDED_BY_SERVER -> {
                Log.i { "The other phone says the backend ended the call: callId=$callId" }
                val ringing = call.phase == CallPhase.INCOMING || call.phase == CallPhase.PREPARING || call.phase == CallPhase.OUTGOING
                val early = call.earlyJoin != null
                finish(call, ProviderCallState.Ended(CallEndReason.ENDED_BY_SERVER))
                // A ringing call is withdrawn or declined by the other phone itself. Audio that joined while it
                // rang is left here: the other phone's rejection then finds no call to leave it for.
                if (!ringing || early) login.stream.leave(call.ref)
            }
            else -> Log.i { "Ignored a Stream call message of an unknown type: callId=$callId, body=$body" }
        }
    }

    /** Custom data that isn't a phone's message. Only the backend's own user is listened to: any member of a call can send some. */
    private fun customData(login: Session, callId: String, senderId: String, custom: JsonObject) {
        Log.d { "Custom data received: callId=$callId, sender=$senderId, custom=$custom" }
        if (senderId != config?.serverId) return Log.i { "Ignored custom data from $senderId, who isn't the backend: callId=$callId" }
        val message = try { StreamPayloadReader.read(StreamBackendMessage.serializer(), custom) }
            catch (e: Exception) {
                return reportUnexpected("unreadable_server_message", mapOf("call_id" to callId, "body" to custom.toString()), e) { "Ignored the backend's message: unreadable, body=$custom, problem=$e" }
            }
        message.app?.let { forApp.tryEmit(it) }
        val part = message.call ?: return
        if (part.action != STREAM_BACKEND_END) return reportUnexpected("ignored_server_message", mapOf("call_id" to part.callId, "action" to part.action)) {
            "Ignored the backend's call message: only an end counts, callId=${part.callId}, action=${part.action}"
        }
        // The message must name the call it was sent on, and that call must be going on here.
        val call = ongoingCall(callId)?.takeIf { part.callId == callId }
            ?: return Log.i { "Ignored the backend's end: not the current call, callId=${part.callId}, sent on $callId" }
        Log.i { "The backend ended the call: callId=$callId" }
        val phase = call.phase
        val early = call.earlyJoin != null
        finish(call, ProviderCallState.Ended(CallEndReason.ENDED_BY_SERVER))
        // Nothing more is heard from this phone while the other one is told.
        if (call.joined) login.stream.setMicrophoneMuted(true)
        scope.launch {
            // The other phone is told first, in case it missed the backend's message. Told after the call is left,
            // it would see a hang-up. The wait is short: the call ends here either way.
            val body = StreamPayloadReader.write(StreamCallMessage.serializer(), StreamCallMessage(StreamCallMessageType.ENDED_BY_SERVER))
            Log.d { "Message sent: callId=$callId, body=$body" }
            val error = withTimeoutOrNull(TELL_PEER_TIMEOUT_MILLIS) { login.stream.send(call.ref, body) }
            if (error != null) Log.i { "Stream could not tell the other phone: $error" }
            val left = when (phase) {
                // The ring is answered or withdrawn, so no other phone goes on ringing.
                CallPhase.INCOMING -> login.stream.reject(call.ref, StreamRejectReason.DECLINE)
                // The ringing phone gets no custom event, so the withdrawn ring carries the reason.
                CallPhase.PREPARING, CallPhase.OUTGOING -> login.stream.reject(call.ref, StreamRejectReason.ENDED_BY_SERVER)
                    .also { if (early) login.stream.leave(call.ref) }
                else -> { login.stream.leave(call.ref); null }
            }
            if (left != null) Log.i { "Stream could not end the ring: $left" }
        }
    }

    // Dropped connections

    /** This phone's audio dropped: wait for Stream to get it back, as long as the settings allow. */
    private fun reconnecting(login: Session, callId: String) {
        val call = ongoingCall(callId) ?: return
        if (call.reconnecting || (call.phase != CallPhase.IN_CALL && call.phase != CallPhase.RECONNECTING)) return
        call.reconnecting = true
        showRecovery(call)
        startTimer(call, settings.callReconnectTimeoutMillis) {
            failAndLeave(login, call, CallingError(CallingErrorCode.CONNECTION_LOST, "Audio connection lost."))
        }
    }

    /**
     * The other phone's audio left a call nobody ended. Stream reports that only after it has waited for that phone
     * itself, about 40 seconds, so the wait here is short: just long enough for a phone that is joining again.
     */
    private fun remoteLeft(login: Session, callId: String) {
        val call = ongoingCall(callId) ?: return
        call.remoteJoined = false
        if (call.peerLeft || (call.phase != CallPhase.IN_CALL && call.phase != CallPhase.RECONNECTING)) return
        call.peerLeft = true
        showRecovery(call)
        call.peerTimer = scope.launch {
            delay(PEER_REJOIN_MILLIS)
            failAndLeave(login, call, CallingError(CallingErrorCode.CONNECTION_LOST, "The other phone lost its connection."))
        }
    }

    /**
     * Stream's login dropped during a connected call. The call's audio is a connection of its own and may go on, but
     * the other phone's hang-up, its hold and the backend's end all come over the login. So the call waits for the
     * login as it waits for its own audio, and ends if it doesn't come back: it could never be ended from outside.
     */
    private fun loginLost(login: Session, error: CallingError?) {
        val call = current?.takeIf { it.phase == CallPhase.CONNECTING || it.phase == CallPhase.IN_CALL || it.phase == CallPhase.RECONNECTING } ?: return
        if (error != null) call.loginError = error
        call.loginLost = true
        waitForLogin(login, call)
    }

    /** Starts the wait once the call is connected. A login lost while the audio was joining is waited for from then. */
    private fun waitForLogin(login: Session, call: StreamProviderCall) {
        if (!call.loginLost || call.loginTimer != null) return
        if (call.phase != CallPhase.IN_CALL && call.phase != CallPhase.RECONNECTING) return
        showRecovery(call)
        call.loginTimer = scope.launch {
            delay(settings.callReconnectTimeoutMillis)
            val why = call.loginError
            // A refused token says what the app must fix. Any other reason is a lost connection to the app.
            failAndLeave(login, call, why?.takeIf { it.code == CallingErrorCode.CREDENTIAL_FAILURE } ?: CallingError(
                CallingErrorCode.CONNECTION_LOST, "Stream's connection was lost during the call" + (why?.let { ": ${it.message}" } ?: "."), why?.providerCode,
            ))
        }
    }

    private fun loginBack() {
        val call = current?.takeIf { it.loginLost } ?: return
        call.loginLost = false
        call.loginError = null
        call.loginTimer?.cancel()
        call.loginTimer = null
        showRecovery(call)
    }

    /**
     * RECONNECTING while either phone is away, and IN_CALL again once both are back. Also what the other phone
     * is doing: reconnecting wins over on hold while it lasts.
     */
    private fun showRecovery(call: StreamProviderCall) {
        if (call.phase != CallPhase.IN_CALL && call.phase != CallPhase.RECONNECTING) return
        val waiting = call.reconnecting || call.peerLeft || call.loginLost
        val peer = when {
            call.peerLeft && !call.reconnecting -> PeerStatus.RECONNECTING
            call.peerOnHold -> PeerStatus.ON_HOLD
            else -> PeerStatus.NONE
        }
        call.update { it.copy(phase = if (waiting) CallPhase.RECONNECTING else CallPhase.IN_CALL, peer = peer) }
    }

    private fun endedByPeer(login: Session, callId: String, reason: String?) {
        val call = ongoingCall(callId) ?: return
        val ringing = call.phase == CallPhase.INCOMING
        finish(call, ProviderCallState.Ended(when {
            // A ringing phone doesn't get the backend's own message, so the caller's withdrawn ring says it.
            reason == StreamRejectReason.ENDED_BY_SERVER -> CallEndReason.ENDED_BY_SERVER
            ringing -> CallEndReason.CANCELLED
            else -> CallEndReason.REMOTE_HANGUP
        }))
        if (!ringing) login.stream.leave(call.ref)
    }

    internal suspend fun hangup(call: StreamProviderCall): CommandResult = onScope {
        val phase = call.phase ?: return@onScope invalidState()
        val cancelling = phase == CallPhase.PREPARING || phase == CallPhase.OUTGOING
        endLocally(call, ProviderCallState.Ended(if (cancelling) CallEndReason.CANCELLED else CallEndReason.LOCAL_HANGUP), StreamRejectReason.DECLINE)
        CommandResult.Accepted
    }

    /** Ends the call as core decided: [outcome] is Ended with its reason, or Failed with its error. */
    internal suspend fun end(call: StreamProviderCall, outcome: ProviderCallState): CommandResult = onScope {
        if (call.ongoing == null) return@onScope invalidState()
        endLocally(call, outcome, StreamRejectReason.DECLINE)
        CommandResult.Accepted
    }

    internal suspend fun setMicrophoneMuted(call: StreamProviderCall, muted: Boolean): CommandResult = onScope {
        if (call.phase == null || call.phase == CallPhase.PREPARING) return@onScope invalidState()
        // Before the audio joins, the choice is kept and applied when it does. On hold, it applies when the call resumes.
        val held = call.ongoing?.onHold == true
        val result = if (call.joined && !held) session?.stream?.setMicrophoneMuted(muted) ?: invalidState() else CommandResult.Accepted
        if (result == CommandResult.Accepted) call.update { it.copy(microphoneMuted = muted) }
        if (result == CommandResult.Accepted) silenceStats(call)
        result
    }

    /** Core's hold for another call, a phone call or another app's. Only a call in progress can be held. */
    internal suspend fun setOnHold(call: StreamProviderCall, onHold: Boolean): CommandResult = onScope {
        val now = call.ongoing?.takeIf { it.phase == CallPhase.IN_CALL || it.phase == CallPhase.RECONNECTING }
            ?: return@onScope rejectedWith(CallingErrorCode.INVALID_STATE, "Only a call in progress can be held.")
        if (now.onHold == onHold) return@onScope CommandResult.Accepted
        val login = session ?: return@onScope invalidState()
        val result = login.stream.setOnHold(onHold, now.microphoneMuted)
        if (result is CommandResult.Rejected) return@onScope result
        Log.i { "Call ${if (onHold) "on hold" else "off hold"}: callId=${call.context.callId}" }
        call.update { it.copy(onHold = onHold) }
        silenceStats(call)
        // So the other phone can say "On hold" rather than play silence.
        say(login, call, if (onHold) StreamCallMessageType.HOLD else StreamCallMessageType.RESUME)
        CommandResult.Accepted
    }

    internal suspend fun selectAudioRoute(call: StreamProviderCall, route: AudioRoute): CommandResult = onScope {
        if (call.phase == null || call.phase == CallPhase.PREPARING) return@onScope invalidState()
        // Stream's list once it gave one. Until then, and where it gives none, the earpiece and the speaker.
        val listed = call.ongoing?.audioDevices.orEmpty().map { it.route }.ifEmpty { listOf(AudioRoute.EARPIECE, AudioRoute.SPEAKER) }
        if (route !in listed) return@onScope rejectedWith(CallingErrorCode.INVALID_STATE, "$route isn't connected.")
        val result = if (call.joined) session?.stream?.setAudioRoute(route) ?: invalidState() else CommandResult.Accepted
        if (result == CommandResult.Accepted) call.update { it.copy(audioRoute = route) }
        result
    }

    /**
     * Ends [call] here with [outcome] and tells the other phone, in the way its phase needs: a ringing call is
     * withdrawn or refused ([rejectReason] for an incoming one), an answered call is left.
     * Returns the job that tells the other phone, when there is one to wait for.
     */
    private fun endLocally(call: StreamProviderCall, outcome: ProviderCallState, rejectReason: String): Job? {
        val phase = call.phase ?: return null
        val login = session
        val early = call.earlyJoin != null
        finish(call, outcome)
        if (login == null) return null
        return when (phase) {
            // Setup may not have reached Stream yet: withdraw the ring only if it was asked for.
            CallPhase.PREPARING -> if (call.ringRequested) tell(login) { reject(call.ref, StreamRejectReason.CANCEL) } else null
            // The ring is withdrawn first, so the other phone hears "cancelled". Audio that joined meanwhile is left after it.
            CallPhase.OUTGOING -> tell(login) { reject(call.ref, StreamRejectReason.CANCEL).also { if (early) leave(call.ref) } }
            CallPhase.INCOMING -> tell(login) { reject(call.ref, rejectReason) }
            else -> { login.stream.leave(call.ref); null }
        }
    }

    private fun failAndLeave(login: Session, call: StreamProviderCall, error: CallingError) {
        finish(call, ProviderCallState.Failed(error))
        login.stream.leave(call.ref)
    }

    /** Sends the other phone a message about a call that has already ended here. A failure is only logged. */
    private fun tell(login: Session, message: suspend StreamTransport.() -> CallingError?): Job = scope.launch {
        val error = login.stream.message()
        if (error != null) Log.i { "Stream could not tell the other phone: $error" }
    }

    /** Tells the call's numbers whether this phone sends sound now, and whether it plays any. Muted or on hold, it sends none. On hold it plays none. */
    private fun silenceStats(call: StreamProviderCall) {
        val now = call.ongoing ?: return
        val at = clock.elapsedMillis()
        call.stats.silence(now.microphoneMuted || now.onHold, at)
        call.stats.hold(now.onHold, at)
        call.live.value = call.stats.snapshot(at)
    }

    private fun finish(call: StreamProviderCall, outcome: ProviderCallState) {
        val duration = call.durationSeconds(clock)
        val final = when (outcome) {
            is ProviderCallState.Ended -> outcome.copy(durationSeconds = duration)
            is ProviderCallState.Failed -> outcome.copy(durationSeconds = duration)
            is ProviderCallState.Ongoing -> return
        }
        // The numbers first: core reads them as soon as it sees the call finished.
        if (call.ongoing != null) call.finalStats = call.stats.finish(clock.elapsedMillis())
        call.live.value = null; call.liveStats.value = null
        if (!call.finish(final)) return
        finishedCallIds.addLast(call.context.callId)
        if (finishedCallIds.size > REMEMBERED_CALLS) finishedCallIds.removeFirst()
    }

    private fun startTimer(call: StreamProviderCall, delayMillis: Long, fire: () -> Unit) {
        call.timer?.cancel()
        call.timer = scope.launch { delay(delayMillis); fire() }
    }

    companion object {
        internal const val NOT_CONNECTED = "not_connected"
        private const val REMEMBERED_CALLS = 20
        /** How long a call whose audio has joined on both phones waits for its sound to flow. */
        internal const val SOUND_WAIT_MILLIS = 3_000L
        private const val MAX_PUSHED_RINGS = 10
        private const val TELL_PEER_TIMEOUT_MILLIS = 2_000L
        /** How long a call waits for the other phone to join again after Stream says it left. */
        internal const val PEER_REJOIN_MILLIS = 5_000L
        private var registered: StreamCallingHandler? = null
        fun register(transport: () -> StreamTransport) {
            if (registered != null) return
            val handler = StreamCallingHandler(transport)
            registered = handler
            LokalCallingSdk.register(handler)
        }
    }
}
