package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.agora.common.*
import com.lokalapps.sdk.calling.agora.signaling.*
import com.lokalapps.sdk.calling.agora.media.*
import com.lokalapps.sdk.calling.agora.*

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.core.logging.Log

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.JsonObject

/** Serializes public commands, native callbacks and timers; owns only its child job. */
internal class CallCoordinator(
    private val transport: AgoraTransport,
    parentScope: CoroutineScope?,
    private val clock: CallClock,
    private val credentials: CredentialSource = CredentialSource { null },
    /** Whether a new call starts on the speaker. Read when each call is created. */
    private val startOnSpeaker: () -> Boolean = { false },
) {
    private val ownJob = SupervisorJob(parentScope?.coroutineContext?.get(Job))
    private val context = parentScope?.coroutineContext ?: Dispatchers.Main
    private val scope = CoroutineScope(context.minusKey(Job) + ownJob)
    private data class Work(val result: CompletableDeferred<CommandResult>?, val action: suspend () -> CommandResult)
    private val queue = Channel<Work>(Channel.UNLIMITED)
    private val closing = MutableStateFlow(false)
    private val disposed = CompletableDeferred<Unit>()
    private val stateMutable = MutableStateFlow(AgoraCallState())
    val state = stateMutable.asStateFlow()
    private val handlerMutable = MutableStateFlow<SessionCallState>(SessionCallState.Idle)
    val handlerState = handlerMutable.asStateFlow()
    private val connectionMutable = MutableStateFlow(ProviderConnection())
    val connection = connectionMutable.asStateFlow()
    private val updatesMutable = MutableSharedFlow<SessionCallState>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val updates = updatesMutable.asSharedFlow()
    private val backendMessagesMutable = MutableSharedFlow<JsonObject>(extraBufferCapacity = Channel.UNLIMITED)
    /** The app parts of the backend's messages, each once. */
    val backendMessages = backendMessagesMutable.asSharedFlow()
    private val protocol = CallProtocol()
    private val finished = FinishedCalls(clock)
    private val timers: CallTimers = CallTimers(scope) { kind, id, version -> post { if (timers.isCurrent(kind, version)) timer(kind, id) } }
    private var config: AgoraConnectionConfig? = null
    /** Ring pushes waiting for the connection. */
    private val pushes = PendingPushes(clock, timers) { config?.options?.clockSkewMillis ?: RING_CLOCK_ALLOWANCE_MILLIS }
    internal val pendingPushCount: Int get() = pushes.count
    /**
     * Which connection this is, counted up each time one begins or closes. Work that waits, such as a token
     * request, notes it at the start as its epoch, and does nothing if it has changed by the time the answer comes.
     */
    private var generation = 0
    private var invitationDeadline = 0L
    /** The incoming call whose RINGING was already sent again after the caller couldn't be reached. */
    private var ringingRetried: String? = null
    private val timing = CallTiming(clock)
    private val reconnect = ReconnectWindow(timing, timers)
    /** The current call's numbers, for its summary. */
    private val audioStats = AudioStatsCollector()
    /** The active call's numbers so far, renewed with each of Agora's channel reports. Null with no call. */
    val liveQuality = MutableStateFlow<CallQuality?>(null)
    /** The active call's own Agora numbers so far, renewed with [liveQuality]. Null with no call. */
    val liveProviderStats = MutableStateFlow<JsonObject?>(null)
    /** False until this phone joins the call's audio; settings chosen before then are applied on joining. */
    private var audioJoined = false
    private val routing = AudioRouting(transport)
    private var joinedDisconnectDetectionMillis = 10_000L
    private val tokens = AgoraTokenRequests(scope, credentials)
    /** How many renewals each scope has started. Agora keeps the last token it was given, so only the last one's credentials are kept. */
    private val renewalsStarted = mutableMapOf<AgoraCredentialScope, Int>()

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                for (work in queue) {
                    try { val outcome = work.action(); work.result?.complete(outcome) }
                    catch (e: CancellationException) { work.result?.complete(rejected(CallingErrorCode.DISPOSED, "Session closed.")); throw e }
                    catch (e: Exception) {
                        // A bug, not an Agora failure: report it with its stack trace before logging out.
                        reportUnexpected("operation_threw", cause = e) { "Agora operation threw; closing the connection" }
                        val error = CallingError(CallingErrorCode.PROVIDER_FAILURE, "Provider operation failed.")
                        closeConnection(error = error)
                        work.result?.complete(CommandResult.Rejected(error))
                    }
                    if (closing.value) break
                }
            } finally {
                withContext(NonCancellable) {
                    finish(CallEndReason.DISPOSED, true)
                    dropHeld("the session closed")
                    timers.cancelAll()
                    pushes.clear()
                    tokens.cancelAll()
                    generation++
                    safely("disconnect") { transport.disconnect() }
                    config = null
                    update(state.value.copy(connection = ConnectionState.CLOSED, active = null, lastEndReason = CallEndReason.DISPOSED))
                    queue.close()
                    while (true) {
                        val pending = queue.tryReceive().getOrNull() ?: break
                        pending.result?.complete(rejected(CallingErrorCode.DISPOSED, "Session closed."))
                    }
                }
                ownJob.cancel()
                disposed.complete(Unit)
            }
        }
    }
    suspend fun execute(action: suspend () -> CommandResult): CommandResult {
        if (closing.value || !ownJob.isActive) return rejected(CallingErrorCode.DISPOSED, "Session closed.")
        val result = CompletableDeferred<CommandResult>()
        if (queue.trySend(Work(result, action)).isFailure) return rejected(CallingErrorCode.DISPOSED, "Session closed.")
        return result.await()
    }
    private fun post(action: suspend () -> Unit) {
        if (!closing.value) queue.trySend(Work(null) { action(); CommandResult.Accepted })
    }
    fun dispose() {
        if (!closing.compareAndSet(false, true)) return
        queue.trySend(Work(null) { closeConnection(CallEndReason.DISPOSED); CommandResult.Accepted })
    }
    suspend fun awaitDisposed() = disposed.await()

    private fun update(next: AgoraCallState, finalDurationSeconds: Int? = null, stats: CallStats? = null) {
        val stateBefore = state.value
        val handlerStateBefore = handlerMutable.value
        stateMutable.value = next
        connectionMutable.value = ProviderConnection(next.connection, next.connectionError)
        val active = next.active
        val snapshot = when {
            active != null -> {
                val retained = handlerStateBefore.context?.takeIf { it.callId == active.callId } ?: active.toProviderContext()
                active.toProviderState(retained)
            }
            stateBefore.active != null -> {
                val retained = handlerStateBefore.context?.takeIf { it.callId == stateBefore.active.callId } ?: stateBefore.active.toProviderContext()
                next.error?.let { SessionCallState.Failed(retained, it, finalDurationSeconds ?: timing.durationSeconds(), stats) }
                    ?: SessionCallState.Ended(retained, next.lastEndReason ?: CallEndReason.UNKNOWN, finalDurationSeconds ?: timing.durationSeconds(), stats)
            }
            // Listener updates and cleanup retain the last call outcome.
            else -> handlerStateBefore
        }
        handlerMutable.value = snapshot
        val transition = snapshot != handlerStateBefore && (snapshot !is SessionCallState.Ongoing ||
            handlerStateBefore !is SessionCallState.Ongoing || snapshot.context.callId != handlerStateBefore.context.callId ||
            snapshot.phase != handlerStateBefore.phase)
        if (transition) updatesMutable.tryEmit(snapshot)
    }
    private fun rejected(code: CallingErrorCode, message: String) = CommandResult.Rejected(CallingError(code, message))
    /** Runs one cleanup step. A failure is logged and never changes how the call or connection ended. */
    private fun safely(step: String, action: () -> Unit) {
        try { action() } catch (e: Exception) { reportUnexpected("cleanup_failed", mapOf("step" to step), e) { "Agora cleanup failed: $step" } }
    }
    /** Lists the call's audio devices from ringing on. Without the list, the call shows the earpiece and the speaker. */
    private fun watchAudioDevices(callId: String) {
        try { transport.watchAudioDevices(callId) } catch (e: Exception) {
            reportUnexpected("audio_devices_watch_failed", mapOf("call_id" to callId), e) { "Could not watch the audio devices: callId=$callId" }
        }
    }
    fun connect(newConfig: AgoraConnectionConfig): CommandResult {
        if (state.value.connecting || state.value.ready) return rejected(CallingErrorCode.INVALID_STATE, "Already connected or connecting.")
        config = newConfig
        Log.i { "Logging in to Agora: $newConfig" }
        beginConnection()
        return CommandResult.Accepted
    }
    private fun beginConnection() {
        val connectionConfig = config ?: return
        dropHeld("a new connection starts")
        generation++
        val epoch = generation
        update(AgoraCallState(connection = ConnectionState.CONNECTING))
        timers.start(TimerKind.CONNECTION, connectionConfig.options.connectionTimeoutMillis)
        fun dispatch(action: suspend () -> Unit) = post { if (epoch == generation) action() }
        transport.connect(connectionConfig, object : AgoraTransportEvents {
            override fun onReady() = dispatch {
                if (!state.value.connecting) return@dispatch
                Log.i { if (state.value.connection == ConnectionState.RECONNECTING) "Signaling link is back" else "Signaling connected" }
                timers.cancel(TimerKind.CONNECTION)
                update(state.value.copy(connection = ConnectionState.CONNECTED, error = null, connectionError = null))
                sendHeld()
                askWhetherTheCallGoesOn()
                ringPushed()
            }
            override fun onSignalingReconnecting() = dispatch {
                // Audio has its own connection, so a call in progress is left alone.
                if (!state.value.ready) return@dispatch
                Log.i { "Signaling link dropped; Agora is reconnecting" }
                update(state.value.copy(connection = ConnectionState.RECONNECTING))
            }
            override fun onMessage(publisherId: String, body: String) = dispatch { receive(publisherId, body) }
            override fun onPublished(messageId: String, error: CallingError?) = dispatch {
                val message = unconfirmed.remove(messageId)
                // The link dropped just before Agora got it, as when Answer brings the app to the front: send it again
                // once the link is back, instead of failing the call.
                if (error != null && AgoraErrors.notConnected(error) && message != null && closingAfterCall == null) {
                    if (!stillCurrent(message)) {
                        Log.i { "Message refused while the signaling link was down, and the call's hold changed since; not sent again: $messageId" }
                        return@dispatch
                    }
                    // Agora's refusal can also come after its link is back, and then nothing would send what's held.
                    // So a message refused while the link shows as up is sent again, once: if the link is down
                    // after all, Agora refuses that too, and it waits for the link.
                    if (state.value.connection == ConnectionState.CONNECTED && !message.sentAgain) {
                        Log.i { "Message refused although the signaling link is up; sending it again: $messageId" }
                        message.sentAgain = true
                        publish(message)
                        return@dispatch
                    }
                    Log.i { "Message refused while the signaling link is down; holding it until it's back: $messageId" }
                    held += message
                    return@dispatch
                }
                if (error == null) Log.d { "Message sent: $messageId" } else Log.w { "Message not sent: $messageId, error=$error" }
                val call = state.value.active ?: return@dispatch
                if (error != null && call.phase == CallPhase.INCOMING && PublishMessageId.matches(messageId, call.callId, SignalAction.RINGING))
                    return@dispatch ringingNotSent(call, error)
                val invite = PublishMessageId.matches(messageId, call.callId, SignalAction.INVITE)
                if (error == null || (!invite && !PublishMessageId.matches(messageId, call.callId, SignalAction.ACCEPT))) return@dispatch
                // An offline peer is an outcome, not a failure. They can't be told either. A timeout while this
                // side is connected means the same: Agora still lists them, but their app doesn't answer
                // (just killed, or frozen). While this side is reconnecting, a timeout is this side's problem.
                val unreachable = AgoraErrors.receiverOffline(error) ||
                    (AgoraErrors.publishTimedOut(error) && state.value.connection == ConnectionState.CONNECTED)
                when {
                    // The backend's push wakes their app, which answers through Agora once connected.
                    unreachable && invite && call.pushWakesCallee ->
                        Log.i { "The other phone can't be reached yet; ringing while a push wakes it: callId=${call.callId}" }
                    unreachable -> finish(CallEndReason.UNREACHABLE, notify = false)
                    // The invitation never arrived, so the other phone has no call to end.
                    invite -> finish(null, notify = false, error = error)
                    else -> fail(error)
                }
            }
            override fun onLocalJoined(callId: String) = dispatch {
                Log.i { "Joined the audio: callId=$callId" }
                media(callId, local = true)
            }
            override fun onRemoteJoined(callId: String, userId: String) = dispatch {
                Log.i { "User joined the audio: callId=$callId, userId=$userId" }
                val call = state.value.active?.takeIf { it.callId == callId && it.peerId == userId } ?: return@dispatch
                if (call.peerReconnecting) {
                    Log.i { "The other phone is back: callId=$callId" }
                    update(state.value.reconnecting(callId, peerReconnecting = false))
                    reconnect.done(state.value.active)
                }
                media(callId, remote = true)
            }
            override fun onAudioReconnecting(callId: String) = dispatch {
                val call = state.value.active?.takeIf { it.callId == callId } ?: return@dispatch
                if (call.reconnecting) return@dispatch
                Log.i { "Audio connection dropped; Agora is reconnecting: callId=$callId" }
                update(state.value.reconnecting(callId, reconnecting = true))
                if (state.value.active?.reconnecting == true) reconnect.start(callId, reconnectWindowMillis)
            }
            override fun onAudioConnected(callId: String) = dispatch {
                Log.i { "Audio connected: callId=$callId" }
                val wasReconnecting = state.value.active?.takeIf { it.callId == callId }?.reconnecting == true
                update(state.value.reconnecting(callId, reconnecting = false))
                reconnect.done(state.value.active)
                if (wasReconnecting) askWhetherTheCallGoesOn()
            }
            override fun onRemoteLeft(callId: String, userId: String, dropped: Boolean) = dispatch {
                Log.i { "User left the audio: callId=$callId, userId=$userId, dropped=$dropped" }
                val call = state.value.active?.takeIf { it.callId == callId && it.peerId == userId } ?: return@dispatch
                when {
                    // Agora stopped hearing from them, so no END message can follow. In a call, wait for them to
                    // come back: Agora rejoins them by itself if their network returns.
                    dropped && call.phase in AgoraCallState.IN_PROGRESS -> {
                        Log.i { "The other phone dropped out; waiting for it: callId=$callId" }
                        update(state.value.reconnecting(callId, peerReconnecting = true))
                        // Count the detection interval used by this call, even if settings changed after joining.
                        reconnect.start(callId, reconnectWindowMillis, alreadyWaited = joinedDisconnectDetectionMillis)
                    }
                    dropped -> fail(CallingError(CallingErrorCode.CONNECTION_LOST, "The other phone lost its connection."))
                    else -> peerLeft(callId)
                }
            }
            override fun onMicrophoneFailed(callId: String, reason: Int) = dispatch {
                if (state.value.active?.callId != callId) return@dispatch
                holds.microphoneFailed(callId, reason)?.let { fail(it) }
            }
            override fun onAudioRouteChanged(callId: String, route: AudioRoute) = dispatch {
                val call = state.value.active?.takeIf { it.callId == callId && it.audioRoute != route } ?: return@dispatch
                update(state.value.copy(active = call.copy(audioRoute = route)))
                if (audioJoined) routing.keepSpeakerSetting(call, route)
            }
            override fun onAudioStats(callId: String, stats: AudioStats) = dispatch {
                val call = state.value.active?.takeIf { it.callId == callId } ?: return@dispatch
                // The kind of network: 2 is Wi-Fi, 4 is 3G, 5 is 4G and 6 is 5G. On iOS the phone's answer replaces Agora's on a mobile network.
                if (stats is AudioStats.NetworkType) Log.i { "Network kind: code=${stats.type}, Agora said ${stats.agora}, callId=$callId" }
                audioStats.add(stats, silenced = call.microphoneMuted || call.onHold, held = call.onHold)
                // About every two seconds. Who is speaking comes five times a second, too often to show.
                if (stats is AudioStats.Channel) { liveQuality.value = audioStats.snapshot(); liveProviderStats.value = audioStats.liveProviderStats() }
            }
            override fun onAudioDevicesChanged(callId: String, devices: List<AudioDevice>) = dispatch {
                val call = state.value.active?.takeIf { it.callId == callId && it.audioDevices != devices } ?: return@dispatch
                Log.i { "Audio devices: ${devices.joinToString { device -> device.name?.let { "${device.route} ($it)" } ?: device.route.name }}, callId=$callId" }
                var next = call.copy(audioDevices = devices)
                // The device the user picked while the call rang is gone: back to where the call would start.
                if (!audioJoined && routing.chosenLeft(next.selectable, callId)) next = next.copy(audioRoute = null)
                update(state.value.copy(active = next))
                if (audioJoined) routing.followDevices(call, next)
            }
            override fun onMicrophoneBack(callId: String) = dispatch {
                if (state.value.active?.callId == callId) holds.microphoneBack(callId)
            }
            override fun onFailure(error: CallingError, callId: String?) = dispatch {
                Log.w { "Agora reported a failure: callId=$callId, error=$error" }
                if (callId != null && callId != state.value.active?.callId) return@dispatch
                when {
                    callId != null -> fail(error)
                    state.value.active?.phase in AgoraCallState.IN_PROGRESS -> closeAfterCall(error)
                    else -> closeConnection(error = error)
                }
            }
            override fun onCredentialsExpiring(scope: AgoraCredentialScope, callId: String?) = dispatch {
                Log.i { "Token expiring: scope=${scope.name.lowercase()}, callId=$callId" }
                if (callId == null || callId == state.value.active?.callId) requestCredentials(scope)
            }
        })
    }
    /**
     * Must not suspend. The handler checks that the call is still wanted just before this runs; a suspension
     * here would let a hang-up slip in after INVITE went out but before the handler saw the call.
     */
    suspend fun startCall(request: AgoraCallRequest): CommandResult {
        val connectionConfig = config ?: return rejected(CallingErrorCode.INVALID_STATE, "Connect before calling.")
        if (!state.value.ready || state.value.active != null) return rejected(CallingErrorCode.INVALID_STATE, "A connected idle session is required.")
        val call = AgoraActiveCall(
            request.callId, request.peerId, request.channel,
            clock.wallMillis() + connectionConfig.options.invitationTimeoutMillis, CallPhase.OUTGOING,
            speakerphoneEnabled = startOnSpeaker(), metadata = request.metadata, version = CallProtocol.VERSION,
            pushWakesCallee = request.pushWakesCallee, callType = request.callType, caller = request.caller,
        )
        invitationDeadline = clock.elapsedMillis() + connectionConfig.options.invitationTimeoutMillis
        update(state.value.start(call))
        watchAudioDevices(call.callId)
        callCredentials = request.rtcToken?.takeIf { it.isNotBlank() }?.let { connectionConfig.credentials.copy(rtcToken = it) }
        send(call, SignalAction.INVITE)
        timers.start(TimerKind.INVITATION, connectionConfig.options.invitationTimeoutMillis, request.callId)
        return CommandResult.Accepted
    }
    private var callCredentials: AgoraCredentials? = null
    suspend fun accept(callId: String): CommandResult {
        val call = state.value.active?.takeIf { it.callId == callId && it.phase == CallPhase.INCOMING }
            ?: return rejected(CallingErrorCode.INVALID_STATE, "Incoming call does not match.")
        if (clock.elapsedMillis() >= invitationDeadline) {
            finish(CallEndReason.NO_ANSWER, true)
            return rejected(CallingErrorCode.INVALID_STATE, "Invitation expired.")
        }
        send(call, SignalAction.ACCEPT)
        join()
        return CommandResult.Accepted
    }
    fun reject(callId: String, reason: RejectReason = RejectReason.DECLINED): CommandResult {
        if (state.value.active?.let { it.callId == callId && it.phase == CallPhase.INCOMING } != true) return rejected(CallingErrorCode.INVALID_STATE, "Incoming call does not match.")
        when (reason) {
            RejectReason.DECLINED -> finish(CallEndReason.DECLINED, true, action = SignalAction.REJECT)
            RejectReason.BUSY -> finish(CallEndReason.BUSY, true, action = SignalAction.BUSY)
        }
        return CommandResult.Accepted
    }
    fun hangup(callId: String): CommandResult {
        val call = state.value.active?.takeIf { it.callId == callId } ?: return rejected(CallingErrorCode.INVALID_STATE, "Call does not match.")
        finish(if (call.phase == CallPhase.OUTGOING) CallEndReason.CANCELLED else CallEndReason.LOCAL_HANGUP, true)
        return CommandResult.Accepted
    }
    /** Ends the call for [reason], or fails it with [error], as core decided, and tells the other phone. */
    fun end(callId: String, reason: CallEndReason?, error: CallingError?): CommandResult {
        state.value.active?.takeIf { it.callId == callId } ?: return rejected(CallingErrorCode.INVALID_STATE, "Call does not match.")
        Log.i { "Ending the call as core asked: callId=$callId, reason=$reason, error=$error" }
        finish(reason, true, error)
        return CommandResult.Accepted
    }
    fun setMicrophoneMuted(callId: String, muted: Boolean): CommandResult {
        val call = controllable(callId) ?: return rejected(CallingErrorCode.INVALID_STATE, "Media call does not match.")
        // Before audio is joined there is nothing to change yet; the setting is applied on joining.
        // While held nothing is sent; the choice applies when the call resumes.
        if (call.microphoneMuted != muted && audioJoined && !call.onHold) {
            val result = transport.setMicrophoneMuted(muted)
            if (result is CommandResult.Rejected) return result
        }
        update(state.value.copy(active = call.copy(microphoneMuted = muted)))
        return CommandResult.Accepted
    }
    fun selectAudioRoute(callId: String, route: AudioRoute): CommandResult {
        val call = controllable(callId) ?: return rejected(CallingErrorCode.INVALID_STATE, "Media call does not match.")
        if (route !in call.selectable) return rejected(CallingErrorCode.INVALID_STATE, "$route isn't connected.")
        return route(call, route)
    }
    /**
     * Plays the sound on [route], the user's choice, and remembers whether that's the speaker. It shows at once;
     * Agora's next report corrects it if the sound ends up elsewhere.
     */
    private fun route(call: AgoraActiveCall, route: AudioRoute): CommandResult {
        val result = routing.choose(route, audioJoined)
        if (result is CommandResult.Rejected) return result
        update(state.value.copy(active = call.copy(speakerphoneEnabled = route == AudioRoute.SPEAKER, audioRoute = route)))
        return CommandResult.Accepted
    }
    /** The active call, if it's [id] and takes mute and speaker commands: while ringing, connecting or in the call. */
    private fun controllable(callId: String) = state.value.active?.takeIf { it.callId == callId && it.phase in CONTROLLABLE_PHASES }
    private suspend fun receive(publisher: String, body: String) {
        if (config == null) return
        // Read messages whenever logged in: Agora may deliver one just before we see its link come back.
        if (state.value.connection != ConnectionState.CONNECTED && state.value.connection != ConnectionState.RECONNECTING) return
        Log.d { "Message received: sender=$publisher, body=$body" }
        if (publisher == config?.options?.serverId) return fromServer(body)
        val signal = protocol.decode(body)
            ?: return reportUnexpected("unreadable_call_message", mapOf("sender" to publisher, "body" to body)) {
                "Ignored call message: unreadable, unsupported version or missing call ID, sender=$publisher, body=$body"
            }
        // Before the finished check: a CHECK about a finished call is exactly what needs an answer.
        if (signal.action == SignalAction.CHECK) return check(publisher, signal)
        // The other phone rings or answered a call that isn't going on here, for example woken by a ring push after
        // the cancel push was lost. Tell it, so it stops now instead of when the ring time ends.
        if (signal.action in CALLEE_REPLIES && state.value.active?.callId != signal.callId) return notGoingOn(publisher, signal)
        if (finished.contains(signal.callId, publisher)) return
        val current = state.value.active
        when (signal.action) {
            SignalAction.INVITE -> invite(publisher, signal)
            SignalAction.RINGING -> if (current?.callId == signal.callId && current.phase == CallPhase.OUTGOING && !current.peerRinging) {
                if (current.peerId != publisher || current.channel != signal.channel) return notFromPeer(publisher, signal)
                Log.i { "The other phone is ringing: callId=${signal.callId}" }
                update(state.value.copy(active = current.copy(peerRinging = true)))
            }
            SignalAction.HOLD, SignalAction.RESUME -> if (current?.callId == signal.callId && current.phase in AgoraCallState.IN_PROGRESS) {
                if (current.peerId != publisher || current.channel != signal.channel) return notFromPeer(publisher, signal)
                val held = signal.action == SignalAction.HOLD
                Log.i { "The other phone ${if (held) "put the call on hold" else "took the call off hold"}: callId=${signal.callId}" }
                update(state.value.copy(active = current.copy(peerOnHold = held)))
            }
            SignalAction.ACCEPT -> if (current?.callId == signal.callId && current.phase == CallPhase.OUTGOING) {
                if (current.peerId != publisher || current.channel != signal.channel) return notFromPeer(publisher, signal)
                if (clock.elapsedMillis() >= invitationDeadline) finish(CallEndReason.NO_ANSWER, true) else join()
            }
            SignalAction.REJECT, SignalAction.BUSY, SignalAction.END -> {
                if (current?.callId == signal.callId && (current.peerId != publisher || current.channel != signal.channel)) return notFromPeer(publisher, signal)
                // For a call not seen yet, there's no peer to check the sender against: it counts only against
                // that sender's own invitation.
                finished.remember(signal.callId, from = publisher.takeIf { current?.callId != signal.callId })
                if (current?.callId == signal.callId) finish(when (signal.action) {
                    SignalAction.REJECT -> CallEndReason.DECLINED
                    SignalAction.BUSY -> CallEndReason.BUSY
                    else -> signal.remoteEndReason()
                }, false)
            }
            SignalAction.CHECK -> Unit
        }
    }

    /** A message from the backend's own Signaling user. Its app part goes to the app; of its call part, only an end of the current call counts. */
    private fun fromServer(body: String) {
        val message = protocol.decodeServer(body)
            ?: return reportUnexpected("unreadable_server_message", mapOf("body" to body)) { "Ignored the backend's message: unreadable, body=$body" }
        message.app?.let { backendMessagesMutable.tryEmit(it) }
        val call = message.call ?: return
        val signal = protocol.decode(call.toString())
            ?: return reportUnexpected("unreadable_server_message", mapOf("body" to body)) {
                "Ignored the backend's call message: unreadable, unsupported version or missing call ID, body=$body"
            }
        if (signal.action != SignalAction.END) return reportUnexpected("ignored_server_message", mapOf("call_id" to signal.callId, "action" to signal.action.name.lowercase())) {
            "Ignored the backend's call message: only an end counts, callId=${signal.callId}, action=${signal.action}"
        }
        val current = state.value.active
        // Both phones get the backend's end, and each tells the other: the second end finds the call already over.
        if (current?.callId != signal.callId || current.channel != signal.channel)
            return Log.i { "Ignored the backend's end: not the current call, callId=${signal.callId}, channel=${signal.channel}" }
        Log.i { "The backend ended the call: callId=${signal.callId}" }
        finish(CallEndReason.ENDED_BY_SERVER, true)
    }

    /**
     * The other phone sent RINGING or ACCEPT for a call that isn't going on here: it answers END with the reason the
     * other phone was first told, or CANCELLED when this phone doesn't know the call (say, its app restarted).
     */
    private fun notGoingOn(publisher: String, signal: Signal) {
        val reason = finished.told(signal.callId) ?: CallEndReason.CANCELLED
        Log.i { "The other phone sent ${signal.action} for a call that isn't going on here; answering END: sender=$publisher, callId=${signal.callId}, reason=$reason" }
        send(publisher, signal.copy(action = SignalAction.END, metadata = null, endReason = reason.name))
    }

    /**
     * The other phone is back after losing its connection, and asks whether the call goes on. If the call isn't
     * going on here, it answers END with the reason the other phone was first told, or UNKNOWN once that's forgotten.
     */
    private fun check(publisher: String, signal: Signal) {
        val current = state.value.active
        if (current?.callId == signal.callId) {
            if (current.peerId != publisher || current.channel != signal.channel) return notFromPeer(publisher, signal)
            return Log.i { "The other phone is back; the call goes on: callId=${signal.callId}" }
        }
        val told = finished.told(signal.callId)
        Log.i { "The other phone asked about a call that isn't going on here; answering END: sender=$publisher, callId=${signal.callId}, reason=$told" }
        send(publisher, signal.copy(action = SignalAction.END, metadata = null, endReason = told?.name))
    }

    /**
     * This phone is back after losing its connection during a call. The other phone may have ended the call
     * meanwhile, and its END couldn't get through, so ask it. Sent once both Signaling and the audio are back.
     */
    private fun askWhetherTheCallGoesOn() {
        val call = state.value.active?.takeIf { it.phase in AgoraCallState.IN_PROGRESS } ?: return
        if (call.reconnecting || state.value.connection != ConnectionState.CONNECTED) return
        Log.i { "Back after a drop; asking the other phone whether the call goes on: callId=${call.callId}" }
        send(call, SignalAction.CHECK)
    }
    /**
     * An invitation, from Agora or from a ring push: rings unless it's stale, a duplicate, or the line is busy.
     * [rtcToken] is a ring push's audio token for the call: answering then joins with it, without asking the host.
     */
    private suspend fun invite(publisher: String, signal: Signal, rtcToken: String? = null) {
        val connectionConfig = config ?: return
        if (finished.contains(signal.callId, publisher)) return
        val current = state.value.active
        val remaining = signal.expiresAt - clock.wallMillis()
        if (remaining < -connectionConfig.options.clockSkewMillis || remaining > 60_000 + connectionConfig.options.clockSkewMillis) {
            return reportUnexpected("invitation_out_of_time", mapOf("sender" to publisher, "call_id" to signal.callId,
                "expires_at" to signal.expiresAt.toString(), "now" to clock.wallMillis().toString())) {
                "Ignored invitation: expired or dated too far ahead, sender=$publisher, callId=${signal.callId}, expiresAt=${signal.expiresAt}"
            }
        }
        if (current?.callId == signal.callId) { keepPushToken(signal.callId, rtcToken); return }
        // A type this SDK doesn't make, such as video from a newer app, must not ring as audio. END stops the caller.
        val callType = CallType.fromCode(signal.callType ?: CallType.AUDIO.code) ?: run {
            reportUnexpected("unsupported_call_type", mapOf("sender" to publisher, "call_id" to signal.callId, "call_type" to signal.callType.orEmpty())) {
                "Refused invitation: call_type ${signal.callType} isn't a type this SDK makes, sender=$publisher, callId=${signal.callId}"
            }
            finished.remember(signal.callId)
            return send(publisher, signal.copy(action = SignalAction.END, metadata = null, endReason = CallEndReason.UNREACHABLE.name,
                callType = null, title = null, imageUrl = null))
        }
        val incoming = AgoraActiveCall(
            signal.callId, publisher, signal.channel, signal.expiresAt, CallPhase.INCOMING,
            speakerphoneEnabled = startOnSpeaker(), metadata = signal.metadata, version = signal.version,
            callType = callType, caller = Caller(signal.title, signal.imageUrl),
        )
        if (current != null) {
            // Both called each other at once. Both phones compare the same two IDs, so they agree:
            // the smaller call ID goes on. The other phone cancels its own call and rings for it.
            val crossed = current.phase == CallPhase.OUTGOING && current.peerId == publisher
            if (crossed && signal.callId < current.callId) {
                Log.i { "Calls crossed with $publisher; theirs goes on: ours=${current.callId}, theirs=${signal.callId}" }
                finish(CallEndReason.CANCELLED, true)
            } else {
                if (crossed) Log.i { "Calls crossed with $publisher; ours goes on: ours=${current.callId}, theirs=${signal.callId}" }
                Log.i { "Declined invitation as busy, sender=$publisher, callId=${signal.callId}" }
                send(incoming, SignalAction.BUSY); finished.remember(signal.callId); return
            }
        }
        val ringMillis = remaining.coerceIn(1, connectionConfig.options.invitationTimeoutMillis)
        invitationDeadline = clock.elapsedMillis() + ringMillis
        callCredentials = rtcToken?.let { connectionConfig.credentials.copy(rtcToken = it) }
        update(state.value.start(incoming))
        watchAudioDevices(incoming.callId)
        timers.start(TimerKind.INVITATION, ringMillis, signal.callId)
    }

    /**
     * A ring push: rings like the invitation it stands for, now if connected, else once connected. [rtcToken], the
     * push's audio token, goes with the call it rings, or with that call if its invitation rang first.
     */
    fun ringFromPush(callerId: String, signal: Signal, rtcToken: String? = null) = post {
        val connected = state.value.connection == ConnectionState.CONNECTED || state.value.connection == ConnectionState.RECONNECTING
        val active = state.value.active
        // A push can arrive late, after its invitation rang or the call ended.
        when {
            finished.contains(signal.callId, callerId) -> Log.i { "Ignored ring push: the call already ended, callId=${signal.callId}" }
            active?.callId == signal.callId -> if (!keepPushToken(signal.callId, rtcToken)) Log.i { "Ignored ring push: the call already arrived, callId=${signal.callId}" }
            connected -> { Log.i { "Call push: callId=${signal.callId}, caller=$callerId, ringing" }; invite(callerId, signal, rtcToken) }
            else -> {
                Log.i { "Call push: callId=${signal.callId}, caller=$callerId, ringing once connected" }
                pushes.add(callerId, signal, rtcToken)
            }
        }
    }

    /**
     * A ring push's audio token for call [callId], whose invitation rang first: answering joins with it. Only while
     * the call rings and has no token of its own. Returns whether it was kept.
     */
    private fun keepPushToken(callId: String, rtcToken: String?): Boolean {
        val connectionConfig = config ?: return false
        val call = state.value.active?.takeIf { it.callId == callId && it.phase == CallPhase.INCOMING } ?: return false
        if (rtcToken == null || callCredentials != null) return false
        callCredentials = connectionConfig.credentials.copy(rtcToken = rtcToken)
        Log.i { "Ring push for a call already ringing: answering joins with its audio token, callId=${call.callId}" }
        return true
    }

    /**
     * A cancel push: the caller gave up before an answer, or someone else answered ([reason]). An answered call is
     * left to its own messages.
     */
    fun cancelFromPush(callId: String, reason: CallEndReason = CallEndReason.CANCELLED) = post {
        pushes.remove(callId)
        val current = state.value.active
        if (current?.callId == callId && current.phase != CallPhase.INCOMING)
            return@post Log.i { "Ignored cancel push: the call was already answered, callId=$callId" }
        // A late invitation for it must not ring.
        finished.remember(callId)
        if (current?.callId == callId) {
            Log.i { "Caller cancelled (push): callId=$callId, reason=$reason" }
            finish(reason, false)
        }
    }

    /** Core is ringing this incoming call: tell the caller. */
    fun ringing(callId: String) = post {
        val call = state.value.active?.takeIf { it.callId == callId && it.phase == CallPhase.INCOMING } ?: return@post
        send(call, SignalAction.RINGING)
    }

    /**
     * RINGING didn't reach the caller. If their app can't be reached, an answer couldn't reach it either, so the call
     * can't connect: say the caller's app crashed after a push woke this phone. After one more try, a few seconds
     * later in case they were only reconnecting, the call stops ringing instead of ringing until it expires.
     */
    private fun ringingNotSent(call: AgoraActiveCall, error: CallingError) {
        val unreachable = AgoraErrors.receiverOffline(error) ||
            (AgoraErrors.publishTimedOut(error) && state.value.connection == ConnectionState.CONNECTED)
        if (!unreachable) return
        if (ringingRetried != call.callId) {
            ringingRetried = call.callId
            Log.i { "The caller can't be reached; telling them again in $RINGING_RETRY_MILLIS ms: callId=${call.callId}, error=$error" }
            return timers.start(TimerKind.RINGING_RETRY, RINGING_RETRY_MILLIS, call.callId)
        }
        Log.i { "The caller still can't be reached; the call stops ringing: callId=${call.callId}, error=$error" }
        finish(CallEndReason.UNREACHABLE, notify = false)
    }

    /** The app disconnected: pushes still waiting for the connection don't ring. */
    fun dropPushes() = post { pushes.clear() }

    private suspend fun ringPushed() {
        pushes.take().forEach { invite(it.callerId, it.signal, it.rtcToken) }
    }

    private fun notFromPeer(publisher: String, signal: Signal) =
        reportUnexpected("reply_from_stranger", mapOf("sender" to publisher, "call_id" to signal.callId, "action" to signal.action.name.lowercase(),
            "channel_name" to signal.channel)) {
            "Ignored reply: not from this call's peer, sender=$publisher, callId=${signal.callId}, action=${signal.action}, channel=${signal.channel}"
        }
    private suspend fun join() {
        val connectionConfig = config ?: return
        val call = state.value.active ?: return
        val explicitCredentials = callCredentials
        timers.cancel(TimerKind.INVITATION)
        update(state.value.joining())
        timers.start(TimerKind.MEDIA, connectionConfig.options.mediaTimeoutMillis, call.callId)
        val epoch = generation
        Log.i { "Joining the audio: callId=${call.callId}, channel=${call.channel}" }
        tokens.startMedia {
            // The call's own token, else a fresh one from the host. Audio tokens belong to one channel, so there's no other fallback.
            // Asking the host anyway, the same request renews the Signaling token, so the call starts with both fresh.
            val mediaRequest = AgoraTokenRequest.Media(call.channel, call.callId)
            val freshTokens = try {
                explicitCredentials?.rtcToken?.let { mapOf(mediaRequest to it) } ?: tokens.fetch(connectionConfig, listOf(AgoraTokenRequest.Signaling, mediaRequest))
            } catch (_: TimeoutCancellationException) {
                post { if (epoch == generation && state.value.active?.callId == call.callId) fail(CallingError(CallingErrorCode.TIMEOUT, "Media credential request timed out.")) }
                return@startMedia
            }
            post {
                val active = state.value.active
                if (epoch != generation) return@post
                val token = freshTokens[mediaRequest]
                if (active?.callId == call.callId) {
                    if (token == null) fail(CallingError(CallingErrorCode.CREDENTIAL_FAILURE, "No media token is available for this call."))
                    else {
                        // The latest choice, which may have changed while the token was fetched.
                        routing.joiningOn(active.speakerphoneEnabled)
                        joinedDisconnectDetectionMillis = connectionConfig.options.disconnectDetectionTimeoutMillis
                        transport.joinAudio(call.callId, call.channel, connectionConfig.uid, connectionConfig.credentials.copy(rtcToken = token), routing.joinedOnSpeaker, joinedDisconnectDetectionMillis)
                    }
                }
                freshTokens[AgoraTokenRequest.Signaling]?.let { renewToken(AgoraCredentialScope.SIGNALING, it) }
            }
        }
    }

    private fun media(callId: String, local: Boolean = false, remote: Boolean = false) {
        if (state.value.active?.callId != callId) return
        if (remote && timing.peerHasLeft) {
            // The peer's audio came back during the wait: the call goes on, and its duration counts again.
            Log.i { "Peer rejoined the audio; the call goes on: callId=$callId" }
            timers.cancel(TimerKind.PEER_LEFT)
            timing.peerRejoined()
        }
        var next = state.value.media(callId, local, remote)
        // The first IN_CALL carries the connection time, so the app's clock starts with it.
        val connectedNow = !timing.connected && next.active?.phase == CallPhase.IN_CALL
        if (connectedNow) {
            timing.markConnected()
            next = next.copy(active = next.active?.copy(connectedAtMillis = clock.wallMillis()))
        }
        update(next)
        if (local && !audioJoined) {
            audioJoined = true
            applyChosenSettings()
        }
        if (connectedNow) timers.cancel(TimerKind.MEDIA)
    }

    /**
     * Applies mute and speaker choices made while audio was still starting. Each call has a fresh
     * engine that starts unmuted, on the route chosen at join, so only values that differ need sending.
     * A choice the engine refuses is put back, so the state shows what the engine really does.
     */
    private fun applyChosenSettings() {
        val call = state.value.active ?: return
        var actual = call
        if (call.microphoneMuted && transport.setMicrophoneMuted(true) is CommandResult.Rejected) actual = actual.copy(microphoneMuted = false)
        if (!routing.applyChoice(call)) actual = actual.copy(speakerphoneEnabled = routing.joinedOnSpeaker, audioRoute = null)
        if (actual != call) {
            reportUnexpected("join_settings_refused", mapOf("call_id" to call.callId, "muted" to call.microphoneMuted.toString(),
                "speaker" to call.speakerphoneEnabled.toString())) { "Could not apply a mute or speaker choice made while audio was starting" }
            update(state.value.copy(active = actual))
        }
    }

    /**
     * The peer left the audio channel. A normal hang-up also sends an END message by signaling,
     * which may arrive a moment later. Wait briefly for it, so the call keeps its real reason;
     * if it never comes, the call ends as UNKNOWN. Duration stops counting from now.
     */
    private fun peerLeft(callId: String) {
        if (timing.peerHasLeft) return
        Log.i { "Peer left the audio; ending the call in ${PEER_LEFT_GRACE_MILLIS}ms unless they rejoin: callId=$callId" }
        timing.markPeerLeft()
        timers.start(TimerKind.PEER_LEFT, PEER_LEFT_GRACE_MILLIS, callId)
    }

    private val holds = CallHolds(transport, timers, active = { state.value.active }, audioJoined = { audioJoined }) { call, held ->
        update(state.value.copy(active = call.copy(onHold = held)))
        // So the other phone can say "On hold" rather than play silence.
        send(call, if (held) SignalAction.HOLD else SignalAction.RESUME)
    }

    /** Core's hold for another call, a phone call or another app's. Only a call in progress can be held. */
    fun setOnHold(callId: String, onHold: Boolean): CommandResult {
        val call = state.value.active?.takeIf { it.callId == callId && it.phase in AgoraCallState.IN_PROGRESS }
            ?: return rejected(CallingErrorCode.INVALID_STATE, "Only a call in progress can be held.")
        return holds.setOnHold(call, onHold)
    }

    private val reconnectWindowMillis: Long? get() = config?.options?.reconnectTimeoutMillis

    val durationSeconds: Int get() = timing.durationSeconds()
    /** The current call's numbers, taken out: for a shutdown, which ends the call before this coordinator can. */
    fun takeStats(): CallStats? = audioStats.finish().also { liveQuality.value = null; liveProviderStats.value = null }

    private fun send(call: AgoraActiveCall, action: SignalAction, reason: CallEndReason? = null) = send(call.peerId, Signal(
        call.callId, action, call.channel, call.expiresAt, version = call.version,
        // Only the invitation introduces the call, so only it carries the caller's data.
        metadata = call.metadata.takeIf { action == SignalAction.INVITE },
        endReason = reason?.name,
        callType = call.callType.code.takeIf { action == SignalAction.INVITE },
        title = call.caller.name.takeIf { action == SignalAction.INVITE },
        imageUrl = call.caller.imageUrl.takeIf { action == SignalAction.INVITE },
    ))
    /**
     * Messages sent while the signaling link was down, in order. Agora refuses a message then (NOT_CONNECTED) rather
     * than queueing it, so they wait here and go out once the link is back. Dropped when the connection closes.
     */
    private val held = mutableListOf<HeldMessage>()
    /** Messages Agora hasn't reported on yet, by message ID: one refused because the link just dropped is held. */
    private val unconfirmed = mutableMapOf<String, HeldMessage>()
    private class HeldMessage(val recipient: String, val signal: Signal) {
        val id: String get() = PublishMessageId.of(signal.callId, signal.action)
        /** Agora refused it while the link showed as up, and it was sent again at once. Only once. */
        var sentAgain = false
    }

    /** Whether a HOLD or RESUME still says what the call's hold is now. Every other message is always current. */
    private fun stillCurrent(message: HeldMessage): Boolean {
        val action = message.signal.action
        if (action != SignalAction.HOLD && action != SignalAction.RESUME) return true
        val call = state.value.active
        return call?.callId == message.signal.callId && call.onHold == (action == SignalAction.HOLD)
    }

    private fun send(recipient: String, signal: Signal) {
        if (config == null) return
        val message = HeldMessage(recipient, signal)
        if (state.value.connection == ConnectionState.RECONNECTING) {
            Log.i { "Holding a message until the signaling link is back: ${message.id}" }
            held += message
            return
        }
        publish(message)
    }
    private fun publish(message: HeldMessage) {
        val body = protocol.encode(message.signal)
        Log.d { "Sending message: to=${message.recipient}, body=$body" }
        unconfirmed[message.id] = message
        transport.publish(message.recipient, body, message.id)
    }
    /** The link is back: the held messages go out, in order. */
    private fun sendHeld() {
        if (held.isEmpty()) return
        // A HOLD or RESUME the call has moved on from would tell the other phone the wrong thing.
        val messages = held.filter(::stillCurrent)
        held.clear()
        if (messages.isEmpty()) return
        Log.i { "Sending the messages held while the signaling link was down: ${messages.joinToString { it.id }}" }
        messages.forEach(::publish)
    }
    private fun dropHeld(why: String) {
        unconfirmed.clear()
        if (held.isEmpty()) return
        Log.w { "Dropping the messages held while the signaling link was down, as $why: ${held.joinToString { it.id }}" }
        held.clear()
    }
    private fun fail(error: CallingError) = finish(null, true, error)

    /** What the other phone is told when this side fails: BUSY when something here is occupied, else UNKNOWN. */
    private fun CallingError.peerReason() = if (code == CallingErrorCode.PROVIDER_BUSY) CallEndReason.BUSY else CallEndReason.UNKNOWN

    private fun finish(reason: CallEndReason?, notify: Boolean, error: CallingError? = null, action: SignalAction = SignalAction.END) {
        val call = state.value.active ?: return
        // Capture the finish time before signaling and native cleanup can delay it.
        val finalDurationSeconds = timing.durationSeconds()
        Log.d { "Agora call finishing: callId=${call.callId}, reason=$reason, error=$error, tellPeer=$notify" }
        val told = (error?.peerReason() ?: reason).takeIf { notify }
        if (notify) safely("send ${action.name.lowercase()}") { send(call, action, told) }
        // Only an END is repeated when the other phone asks with CHECK.
        finished.remember(call.callId, told.takeIf { action == SignalAction.END })
        timers.cancelCall()
        holds.reset()
        tokens.cancelMedia()
        safely("stop watching audio devices") { transport.stopWatchingAudioDevices() }
        safely("leave audio") { transport.leaveAudio() }
        val stats = audioStats.finish()
        liveQuality.value = null; liveProviderStats.value = null
        callCredentials = null
        timing.reset()
        audioJoined = false
        routing.reset()
        update(state.value.finish(reason, error), finalDurationSeconds, stats)
        // Signaling failed while the call went on: the connection closes now, with that error.
        closingAfterCall?.let { closeConnection(error = it) }
    }

    /** Signaling's error while a call goes on without it; the connection closes when the call ends. */
    private var closingAfterCall: CallingError? = null

    /**
     * Signaling failed for good during a call. The audio has its own connection, so the call goes on; the
     * connection shows RECONNECTING meanwhile, and closes with [error] when the call ends. Until then the other
     * phone can't get our messages: it notices our hangup when we leave the audio.
     */
    private fun closeAfterCall(error: CallingError) {
        Log.w { "Signaling failed during a call; the call goes on, and the connection closes when it ends: error=$error" }
        closingAfterCall = error
        update(state.value.copy(connection = ConnectionState.RECONNECTING))
    }
    fun disconnect(reason: CallEndReason = CallEndReason.LOCAL_HANGUP): CommandResult {
        closeConnection(reason)
        return CommandResult.Accepted
    }
    private fun closeConnection(reason: CallEndReason? = null, error: CallingError? = null) {
        closingAfterCall = null
        if (error != null) Log.w { "Agora disconnected: error=$error" } else Log.i { "Agora disconnected: reason=$reason" }
        finish(reason, true, error)
        dropHeld("the connection closed")
        generation++
        timers.cancelAll()
        // Pushes outlive a failed connection, and still expire.
        pushes.scheduleExpiry()
        tokens.cancelAll()
        safely("disconnect") { transport.disconnect() }
        config = null
        // The call's outcome was set by finish(); this records only why the connection closed.
        update(state.value.copy(connection = ConnectionState.DISCONNECTED, active = null, connectionError = error))
    }
    private fun timer(kind: TimerKind, callId: String?) {
        Log.i { "Timer fired: ${kind.name.lowercase()}, callId=$callId" }
        when (kind) {
            TimerKind.CONNECTION -> closeConnection(error = CallingError(CallingErrorCode.TIMEOUT, "Signaling connection timed out."))
            TimerKind.INVITATION -> if (state.value.active?.callId == callId) finish(CallEndReason.NO_ANSWER, true)
            TimerKind.MEDIA -> if (state.value.active?.callId == callId) fail(CallingError(CallingErrorCode.TIMEOUT, "Media connection timed out."))
            TimerKind.PEER_LEFT -> if (state.value.active?.callId == callId) finish(CallEndReason.UNKNOWN, false)
            TimerKind.PENDING_PUSHES -> pushes.scheduleExpiry()
            TimerKind.MICROPHONE_BACK -> state.value.active?.takeIf { it.callId == callId }?.let { holds.microphoneWaitOver(it.callId) }
            TimerKind.MICROPHONE_SETTLING -> holds.settled()
            TimerKind.MICROPHONE_HELD -> state.value.active?.takeIf { it.callId == callId }?.let { holds.microphoneHeldLong(it.callId) }
            TimerKind.RINGING_RETRY -> state.value.active?.takeIf { it.callId == callId && it.phase == CallPhase.INCOMING }?.let { send(it, SignalAction.RINGING) }
            TimerKind.RECONNECT -> reconnect.ranOut(state.value.active, callId)?.let { fail(it) }
        }
    }
    /**
     * A token is about to expire: fetch a new one from the host and hand it to Agora. During a call's audio, one
     * request renews both tokens, since the other one expires too, sooner or later.
     * A failure is only logged. The connection still works until the token really expires; then Agora
     * drops it and the connection fails with CREDENTIAL_FAILURE, which tells the app to connect again.
     */
    private fun requestCredentials(expiring: AgoraCredentialScope) {
        val connectionConfig = config ?: return
        val call = state.value.active
        // An audio token belongs to one call's channel; with no call there's nothing to renew.
        if (expiring == AgoraCredentialScope.MEDIA && call == null) { Log.w { "Audio token expiring with no call; not renewing it." }; return }
        val mediaRequest = call?.takeIf { expiring == AgoraCredentialScope.MEDIA || audioJoined }?.let { AgoraTokenRequest.Media(it.channel, it.callId) }
        val requests = listOfNotNull(AgoraTokenRequest.Signaling, mediaRequest)
        val scopeNames = requests.joinToString(",") { it.credentialScope.name.lowercase() }
        val epoch = generation
        tokens.startRenewal(requests.map { it.credentialScope }.toSet()) {
            val freshTokens = try { tokens.fetch(connectionConfig, requests) }
            catch (_: TimeoutCancellationException) {
                Log.w { "Token refresh timed out: scope=$scopeNames" }
                return@startRenewal
            }
            post {
                if (epoch != generation) return@post
                for (request in requests) {
                    if (request is AgoraTokenRequest.Media && request.callId != state.value.active?.callId) continue
                    val token = freshTokens[request]
                    if (token == null) Log.w { "Token refresh failed, the host gave no token: scope=${request.credentialScope.name.lowercase()}" }
                    else renewToken(request.credentialScope, token)
                }
            }
        }
    }

    /** Hands Agora a new [token] for [target], with the rest of the current credentials. */
    private fun renewToken(target: AgoraCredentialScope, token: String) {
        val current = config ?: return
        startRenewal(if (target == AgoraCredentialScope.MEDIA) current.credentials.copy(rtcToken = token) else current.credentials.copy(rtmToken = token), target)
    }
    /** New settings from a connect for the same user. New operations use these values; native disconnect detection changes on the next call. */
    fun useOptions(options: AgoraSessionOptions): CommandResult {
        val connectionConfig = config ?: return rejected(CallingErrorCode.INVALID_STATE, "Connect before changing settings.")
        Log.i { "New settings: $options" }
        config = connectionConfig.copy(options = options)
        return CommandResult.Accepted
    }
    /** Hands Agora new [credentials] for [target], and returns Agora's answer. Calls go on while Agora answers. */
    suspend fun renew(credentials: AgoraCredentials, target: AgoraCredentialScope): CommandResult {
        var renewal: Deferred<CommandResult>? = null
        val started = execute { renewal = startRenewal(credentials, target); CommandResult.Accepted }
        return renewal?.await() ?: started
    }
    /**
     * Starts a renewal from the queue, so Agora gets new tokens in order. Agora's answer can be slow on a bad
     * network, so it's awaited outside the queue, and only the result comes back to it.
     */
    private fun startRenewal(credentials: AgoraCredentials, target: AgoraCredentialScope): Deferred<CommandResult> {
        val connectionConfig = config ?: return CompletableDeferred(rejected(CallingErrorCode.INVALID_STATE, "Connect before renewing credentials."))
        val number = (renewalsStarted[target] ?: 0) + 1
        renewalsStarted[target] = number
        val epoch = generation
        // An audio token is for one call's channel.
        val forCall = state.value.active?.callId
        val result = CompletableDeferred<CommandResult>()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val error = try { withTimeout(connectionConfig.options.operationTimeoutMillis) { transport.renewCredentials(credentials, target) } }
            catch (_: TimeoutCancellationException) { CallingError(CallingErrorCode.TIMEOUT, "Credential renewal timed out.") }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { CallingError(CallingErrorCode.PROVIDER_FAILURE, "Credential renewal failed: $e") }
            result.complete(execute { renewed(credentials, target, error, epoch, number, forCall) })
        }.invokeOnCompletion { result.complete(rejected(CallingErrorCode.DISPOSED, "Session closed.")) }
        return result
    }
    /**
     * Agora's answer to renewal [number] for [target]. Only the latest renewal for this connection keeps its
     * credentials, and an audio token only while [forCall], the call it was renewed for, is still the call.
     */
    private fun renewed(credentials: AgoraCredentials, target: AgoraCredentialScope, error: CallingError?, epoch: Int, number: Int, forCall: String?): CommandResult {
        val scopeName = target.name.lowercase()
        if (error != null) {
            reportUnexpected("token_refused", mapOf("scope" to scopeName, "error_code" to error.code.name,
                "provider_code" to error.providerCode.orEmpty())) { "Agora refused the new token: scope=$scopeName, code=${error.code}" }
            return CommandResult.Rejected(error)
        }
        val connectionConfig = config
        if (connectionConfig == null || epoch != generation) {
            Log.i { "Token renewed for a closed connection; not kept: scope=$scopeName, credentials=$credentials" }
            return rejected(CallingErrorCode.INVALID_STATE, "The connection closed during the renewal.")
        }
        if (number != renewalsStarted[target]) {
            Log.i { "Token renewed, but a newer renewal started; not kept: scope=$scopeName, credentials=$credentials" }
            return CommandResult.Accepted
        }
        Log.i { "Token renewed: scope=$scopeName, credentials=$credentials" }
        if (target == AgoraCredentialScope.SIGNALING) config = connectionConfig.copy(credentials = credentials)
        if (target == AgoraCredentialScope.MEDIA) {
            if (forCall == state.value.active?.callId) callCredentials = credentials
            else Log.i { "Audio token renewed for a call that ended meanwhile; not kept: callId=$forCall" }
        }
        return CommandResult.Accepted
    }

    private companion object {
        /** How long to wait for the peer's END message after they leave the audio channel. */
        const val PEER_LEFT_GRACE_MILLIS = 2_000L
        /** How long an incoming call waits to tell an unreachable caller again that it's ringing. */
        const val RINGING_RETRY_MILLIS = 3_000L
        // While ringing there is no audio yet: the choice is kept and applied when audio joins.
        val CONTROLLABLE_PHASES = setOf(CallPhase.OUTGOING, CallPhase.INCOMING, CallPhase.CONNECTING, CallPhase.IN_CALL, CallPhase.RECONNECTING)
        /** What a callee sends about a call it thinks is ringing here. Each gets END if the call isn't going on. */
        val CALLEE_REPLIES = setOf(SignalAction.RINGING, SignalAction.ACCEPT)
    }
}
