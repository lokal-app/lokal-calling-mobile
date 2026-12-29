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
    private val bridge: AgoraTransport,
    parentScope: CoroutineScope?,
    private val clock: CallClock,
    private val credentials: CredentialSource = CredentialSource { null },
    /** Whether a new call starts on the speaker. Read when each call is created. */
    private val startOnSpeaker: () -> Boolean = { false },
) {
    private val owner = SupervisorJob(parentScope?.coroutineContext?.get(Job))
    private val context = parentScope?.coroutineContext ?: Dispatchers.Main
    private val scope = CoroutineScope(context.minusKey(Job) + owner)
    private data class Work(val result: CompletableDeferred<CommandResult>?, val action: suspend () -> CommandResult)
    private val queue = Channel<Work>(Channel.UNLIMITED)
    private val closing = MutableStateFlow(false)
    private val disposed = CompletableDeferred<Unit>()
    private val mutable = MutableStateFlow(AgoraCallState())
    val state = mutable.asStateFlow()
    private val handlerMutable = MutableStateFlow<SessionCallState>(SessionCallState.Idle)
    val handlerState = handlerMutable.asStateFlow()
    private val connectionMutable = MutableStateFlow(ProviderConnection())
    val connection = connectionMutable.asStateFlow()
    private val emitted = MutableSharedFlow<SessionCallState>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val updates = emitted.asSharedFlow()
    private val forApp = MutableSharedFlow<JsonObject>(extraBufferCapacity = Channel.UNLIMITED)
    /** The app parts of the backend's messages, each once. */
    val backendMessages = forApp.asSharedFlow()
    private val protocol = CallProtocol()
    private val finished = FinishedCalls(clock)
    private val timers: CallTimers = CallTimers(scope) { kind, id, version -> post { if (timers.isCurrent(kind, version)) timer(kind, id) } }
    private var config: AgoraConnectionConfig? = null
    /**
     * A ring push waiting for the connection: the caller's user ID, the invitation the push stands for, and when it
     * stops waiting (on the monotonic clock).
     */
    private data class PendingPush(val callerId: String, val signal: Signal, val deadline: Long, val rtcToken: String?)
    /** Ring pushes waiting for the connection, by call ID, oldest first. */
    private val pushedInvites = LinkedHashMap<String, PendingPush>()
    internal val pendingPushCount: Int get() = pushedInvites.size
    private var generation = 0
    private var invitationDeadline = 0L
    /** The incoming call whose RINGING was already sent again after the caller couldn't be reached. */
    private var ringingRetried: String? = null
    private val timing = CallTiming(clock)
    /** The current call's numbers, for its summary. */
    private val audioStats = AudioStatsCollector()
    /** The active call's numbers so far, renewed with each of Agora's channel reports. Null with no call. */
    val liveQuality = MutableStateFlow<CallQuality?>(null)
    /** The active call's own Agora numbers so far, renewed with [liveQuality]. Null with no call. */
    val liveProviderStats = MutableStateFlow<JsonObject?>(null)
    /** False until this phone joins the call's audio; settings chosen before then are applied on joining. */
    private var audioJoined = false
    /**
     * A headset left during the call. Agora may then move the sound by itself, ignoring the speaker setting, so
     * its next route is checked against that setting once.
     */
    private var headsetLeft = false
    /** The route the user picked before this call's audio joined, applied on joining. Null: none, or its device left. */
    private var chosenBeforeJoin: AudioRoute? = null
    /** The route the current engine started on. */
    private var joinedOnSpeaker = true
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
                    clearPushes()
                    tokens.cancelAll()
                    generation++
                    safely("disconnect") { bridge.disconnect() }
                    config = null
                    update(state.value.copy(connection = ConnectionState.CLOSED, active = null, lastEndReason = CallEndReason.DISPOSED))
                    queue.close()
                    while (true) {
                        val pending = queue.tryReceive().getOrNull() ?: break
                        pending.result?.complete(rejected(CallingErrorCode.DISPOSED, "Session closed."))
                    }
                }
                owner.cancel()
                disposed.complete(Unit)
            }
        }
    }
    suspend fun execute(action: suspend () -> CommandResult): CommandResult {
        if (closing.value || !owner.isActive) return rejected(CallingErrorCode.DISPOSED, "Session closed.")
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
        val old = state.value
        val previous = handlerMutable.value
        mutable.value = next
        connectionMutable.value = ProviderConnection(next.connection, next.connectionError)
        val active = next.active
        val snapshot = when {
            active != null -> {
                val retained = previous.context?.takeIf { it.callId == active.callId } ?: active.toProviderContext()
                active.toProviderState(retained)
            }
            old.active != null -> {
                val retained = previous.context?.takeIf { it.callId == old.active.callId } ?: old.active.toProviderContext()
                next.error?.let { SessionCallState.Failed(retained, it, finalDurationSeconds ?: timing.durationSeconds(), stats) }
                    ?: SessionCallState.Ended(retained, next.lastEndReason ?: CallEndReason.UNKNOWN, finalDurationSeconds ?: timing.durationSeconds(), stats)
            }
            // Listener updates and cleanup retain the last call outcome.
            else -> previous
        }
        handlerMutable.value = snapshot
        val transition = snapshot != previous && (snapshot !is SessionCallState.Ongoing ||
            previous !is SessionCallState.Ongoing || snapshot.context.callId != previous.context.callId ||
            snapshot.phase != previous.phase)
        if (transition) emitted.tryEmit(snapshot)
    }
    private fun rejected(code: CallingErrorCode, message: String) = CommandResult.Rejected(CallingError(code, message))
    /** Runs one cleanup step. A failure is logged and never changes how the call or connection ended. */
    private fun safely(step: String, action: () -> Unit) {
        try { action() } catch (e: Exception) { reportUnexpected("cleanup_failed", mapOf("step" to step), e) { "Agora cleanup failed: $step" } }
    }
    /** Lists the call's audio devices from ringing on. Without the list, the call shows the earpiece and the speaker. */
    private fun watchAudioDevices(callId: String) {
        try { bridge.watchAudioDevices(callId) } catch (e: Exception) {
            reportUnexpected("audio_devices_watch_failed", mapOf("call_id" to callId), e) { "Could not watch the audio devices: callId=$callId" }
        }
    }
    fun connect(value: AgoraConnectionConfig): CommandResult {
        if (state.value.connecting || state.value.ready) return rejected(CallingErrorCode.INVALID_STATE, "Already connected or connecting.")
        config = value
        Log.i { "Logging in to Agora: $value" }
        beginConnection()
        return CommandResult.Accepted
    }
    private fun beginConnection() {
        val value = config ?: return
        dropHeld("a new connection starts")
        generation++
        val epoch = generation
        update(AgoraCallState(connection = ConnectionState.CONNECTING))
        timers.start(TimerKind.CONNECTION, value.options.connectionTimeoutMillis)
        fun dispatch(action: suspend () -> Unit) = post { if (epoch == generation) action() }
        bridge.connect(value, object : AgoraTransportEvents {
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
                    reconnectWindowDone()
                }
                media(callId, remote = true)
            }
            override fun onAudioReconnecting(callId: String) = dispatch {
                val call = state.value.active?.takeIf { it.callId == callId } ?: return@dispatch
                if (call.reconnecting) return@dispatch
                Log.i { "Audio connection dropped; Agora is reconnecting: callId=$callId" }
                update(state.value.reconnecting(callId, reconnecting = true))
                if (state.value.active?.reconnecting == true) startReconnectWindow(callId)
            }
            override fun onAudioConnected(callId: String) = dispatch {
                Log.i { "Audio connected: callId=$callId" }
                val wasReconnecting = state.value.active?.takeIf { it.callId == callId }?.reconnecting == true
                update(state.value.reconnecting(callId, reconnecting = false))
                reconnectWindowDone()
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
                        startReconnectWindow(callId, alreadyWaited = joinedDisconnectDetectionMillis)
                    }
                    dropped -> fail(CallingError(CallingErrorCode.CONNECTION_LOST, "The other phone lost its connection."))
                    else -> peerLeft(callId)
                }
            }
            override fun onMicrophoneFailed(callId: String, reason: Int) = dispatch {
                if (state.value.active?.callId != callId) return@dispatch
                // A phone call takes the microphone, and Android may report that as any reason, not only busy.
                if (AgoraErrors.microphoneRecovers(reason) || HoldCause.PHONE_CALL in holds) {
                    Log.i { "The microphone is busy or interrupted ($reason): callId=$callId" }
                    timers.cancel(TimerKind.MICROPHONE_BACK)
                    hold(HoldCause.MICROPHONE, true)
                } else {
                    Log.w { "The microphone failed ($reason): callId=$callId" }
                    // The hold was just lifted without Agora's word that the microphone was back, and it wasn't.
                    if (microphoneSettling) {
                        reportUnexpected("microphone_failed_after_resume", mapOf("call_id" to callId, "code" to reason.toString())) {
                            "The microphone failed right after the call resumed without Agora's word: callId=$callId, reason=$reason"
                        }
                    }
                    fail(AgoraErrors.localAudioFailed(reason))
                }
            }
            override fun onAudioRouteChanged(callId: String, route: AudioRoute) = dispatch {
                val call = state.value.active?.takeIf { it.callId == callId && it.audioRoute != route } ?: return@dispatch
                update(state.value.copy(active = call.copy(audioRoute = route)))
                if (audioJoined) keepSpeakerSetting(call, route)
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
                Log.i { "Audio devices: ${devices.joinToString { d -> d.name?.let { "${d.route} ($it)" } ?: d.route.name }}, callId=$callId" }
                var next = call.copy(audioDevices = devices)
                val chosen = chosenBeforeJoin
                if (!audioJoined && chosen != null && chosen !in next.selectable) {
                    // The device the user picked while the call rang is gone: back to where the call would start.
                    Log.i { "The route chosen before the audio joined is gone: $chosen, callId=$callId" }
                    chosenBeforeJoin = null
                    next = next.copy(audioRoute = null)
                }
                update(state.value.copy(active = next))
                if (audioJoined) followDevices(call, next)
            }
            override fun onMicrophoneBack(callId: String) = dispatch {
                if (state.value.active?.callId != callId || HoldCause.MICROPHONE !in holds) return@dispatch
                Log.i { "The microphone is back: callId=$callId" }
                timers.cancel(TimerKind.MICROPHONE_BACK)
                hold(HoldCause.MICROPHONE, false)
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
        val c = config ?: return rejected(CallingErrorCode.INVALID_STATE, "Connect before calling.")
        if (!state.value.ready || state.value.active != null) return rejected(CallingErrorCode.INVALID_STATE, "A connected idle session is required.")
        val call = AgoraActiveCall(
            request.callId, request.peerId, request.channel,
            clock.wallMillis() + c.options.invitationTimeoutMillis, CallPhase.OUTGOING,
            speakerphoneEnabled = startOnSpeaker(), metadata = request.metadata, version = CallProtocol.VERSION,
            pushWakesCallee = request.pushWakesCallee, callType = request.callType, caller = request.caller,
        )
        invitationDeadline = clock.elapsedMillis() + c.options.invitationTimeoutMillis
        update(state.value.start(call))
        watchAudioDevices(call.callId)
        callCredentials = request.rtcToken?.takeIf { it.isNotBlank() }?.let { c.credentials.copy(rtcToken = it) }
        send(call, SignalAction.INVITE)
        timers.start(TimerKind.INVITATION, c.options.invitationTimeoutMillis, request.callId)
        return CommandResult.Accepted
    }
    private var callCredentials: AgoraCredentials? = null
    suspend fun accept(id: String): CommandResult {
        val call = state.value.active?.takeIf { it.callId == id && it.phase == CallPhase.INCOMING }
            ?: return rejected(CallingErrorCode.INVALID_STATE, "Incoming call does not match.")
        if (clock.elapsedMillis() >= invitationDeadline) {
            finish(CallEndReason.NO_ANSWER, true)
            return rejected(CallingErrorCode.INVALID_STATE, "Invitation expired.")
        }
        send(call, SignalAction.ACCEPT)
        join()
        return CommandResult.Accepted
    }
    fun reject(id: String, reason: RejectReason = RejectReason.DECLINED): CommandResult {
        if (state.value.active?.let { it.callId == id && it.phase == CallPhase.INCOMING } != true) return rejected(CallingErrorCode.INVALID_STATE, "Incoming call does not match.")
        when (reason) {
            RejectReason.DECLINED -> finish(CallEndReason.DECLINED, true, action = SignalAction.REJECT)
            RejectReason.BUSY -> finish(CallEndReason.BUSY, true, action = SignalAction.BUSY)
        }
        return CommandResult.Accepted
    }
    fun hangup(id: String): CommandResult {
        val call = state.value.active?.takeIf { it.callId == id } ?: return rejected(CallingErrorCode.INVALID_STATE, "Call does not match.")
        finish(if (call.phase == CallPhase.OUTGOING) CallEndReason.CANCELLED else CallEndReason.LOCAL_HANGUP, true)
        return CommandResult.Accepted
    }
    /** Ends the call for [reason], or fails it with [error], as core decided, and tells the other phone. */
    fun end(id: String, reason: CallEndReason?, error: CallingError?): CommandResult {
        state.value.active?.takeIf { it.callId == id } ?: return rejected(CallingErrorCode.INVALID_STATE, "Call does not match.")
        Log.i { "Ending the call as core asked: callId=$id, reason=$reason, error=$error" }
        finish(reason, true, error)
        return CommandResult.Accepted
    }
    fun setMicrophoneMuted(id: String, value: Boolean): CommandResult {
        val call = controllable(id) ?: return rejected(CallingErrorCode.INVALID_STATE, "Media call does not match.")
        // Before audio is joined there is nothing to change yet; the setting is applied on joining.
        // While held nothing is sent; the choice applies when the call resumes.
        if (call.microphoneMuted != value && audioJoined && !call.onHold) {
            val result = bridge.setMicrophoneMuted(value)
            if (result is CommandResult.Rejected) return result
        }
        update(state.value.copy(active = call.copy(microphoneMuted = value)))
        return CommandResult.Accepted
    }
    fun selectAudioRoute(id: String, route: AudioRoute): CommandResult {
        val call = controllable(id) ?: return rejected(CallingErrorCode.INVALID_STATE, "Media call does not match.")
        if (route !in call.selectable) return rejected(CallingErrorCode.INVALID_STATE, "$route isn't connected.")
        return route(call, route)
    }
    /**
     * Plays the sound on [route], the user's choice, and remembers whether that's the speaker. It shows at once;
     * Agora's next report corrects it if the sound ends up elsewhere. Before audio is joined only the choice is
     * kept ([chosenBeforeJoin]); it's applied on joining.
     */
    private fun route(call: AgoraActiveCall, route: AudioRoute): CommandResult {
        headsetLeft = false
        if (audioJoined) {
            val result = bridge.setAudioRoute(route)
            if (result is CommandResult.Rejected) return result
        } else {
            chosenBeforeJoin = route
        }
        update(state.value.copy(active = call.copy(speakerphoneEnabled = route == AudioRoute.SPEAKER, audioRoute = route)))
        return CommandResult.Accepted
    }
    /**
     * Moves the sound when headsets come and go, like a phone call does. A headset that connects takes the sound.
     * When the one playing leaves, the sound goes back to the speaker setting: the speaker, or else another headset
     * or the earpiece. The speaker setting itself stays, so it's there to go back to.
     */
    private fun followDevices(before: AgoraActiveCall, after: AgoraActiveCall) {
        val playing = after.audioRoute
        if ((before.headsets - after.headsets.toSet()).isNotEmpty()) headsetLeft = true
        val target = when {
            // The first list only says what was already there.
            before.audioDevices.isNotEmpty() && (after.headsets - before.headsets.toSet()).isNotEmpty() ->
                (after.headsets - before.headsets.toSet()).first()
            playing != null && playing !in BUILT_IN_ROUTES && playing !in after.headsets ->
                if (after.speakerphoneEnabled) AudioRoute.SPEAKER else after.headsetOrEarpiece
            else -> return
        }
        if (target !in BUILT_IN_ROUTES) headsetLeft = false
        move(after, target)
    }
    /**
     * After a headset left, Agora picks a route by itself: on Android, the earpiece even when the speaker was on.
     * With no headset left, the first route that disagrees with the speaker setting is put back.
     */
    private fun keepSpeakerSetting(call: AgoraActiveCall, route: AudioRoute) {
        if (!headsetLeft || call.headsets.isNotEmpty() || route !in BUILT_IN_ROUTES) return
        val wanted = if (call.speakerphoneEnabled) AudioRoute.SPEAKER else AudioRoute.EARPIECE
        if (route == wanted) return
        headsetLeft = false
        Log.i { "Agora moved the sound to $route after a headset left; back to the speaker setting" }
        move(call, wanted)
    }
    private fun move(call: AgoraActiveCall, target: AudioRoute) {
        Log.i { "Moving the sound to $target: callId=${call.callId}" }
        val result = bridge.setAudioRoute(target)
        if (result is CommandResult.Rejected) reportUnexpected("audio_route_refused", mapOf("call_id" to call.callId, "route" to target.name,
            "error_code" to result.error.code.name, "provider_code" to result.error.providerCode.orEmpty())) { "Could not move the sound to $target: ${result.error}" }
    }
    /** The active call, if it's [id] and takes mute and speaker commands: while ringing, connecting or in the call. */
    private fun controllable(id: String) = state.value.active?.takeIf { it.callId == id && it.phase in CONTROLLABLE_PHASES }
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
        message.app?.let { forApp.tryEmit(it) }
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
        val c = config ?: return
        if (finished.contains(signal.callId, publisher)) return
        val current = state.value.active
        val remaining = signal.expiresAt - clock.wallMillis()
        if (remaining < -c.options.clockSkewMillis || remaining > 60_000 + c.options.clockSkewMillis) {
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
        val ttl = remaining.coerceIn(1, c.options.invitationTimeoutMillis)
        invitationDeadline = clock.elapsedMillis() + ttl
        callCredentials = rtcToken?.let { c.credentials.copy(rtcToken = it) }
        update(state.value.start(incoming))
        watchAudioDevices(incoming.callId)
        timers.start(TimerKind.INVITATION, ttl, signal.callId)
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
                prunePushes()
                // As a connected phone would: a push a little past its time still rings, as this phone's clock may be fast.
                // By this phone's clock the ring is over: the clock may be fast, so the push waits for what is left of the allowance.
                val left = signal.expiresAt - clock.wallMillis()
                val remaining = if (left > 0) left else left + clockSkewMillis
                if (remaining <= 0) return@post
                pushedInvites.remove(signal.callId)
                if (pushedInvites.size >= MAX_PENDING_PUSHES) {
                    val oldest = pushedInvites.keys.first()
                    pushedInvites.remove(oldest)
                    // Ring pushes wait only until the connection is up, so this many shouldn't pile up.
                    reportUnexpected("pending_pushes_dropped", mapOf("call_id" to oldest, "limit" to MAX_PENDING_PUSHES.toString())) {
                        "Dropped the oldest ring push waiting for the connection: callId=$oldest, limit=$MAX_PENDING_PUSHES"
                    }
                }
                pushedInvites[signal.callId] = PendingPush(callerId, signal, clock.elapsedMillis() + remaining.coerceAtMost(MAX_PUSH_WAIT_MILLIS), rtcToken)
                schedulePushExpiry()
            }
        }
    }

    /**
     * A ring push's audio token for call [callId], whose invitation rang first: answering joins with it. Only while
     * the call rings and has no token of its own. Returns whether it was kept.
     */
    private fun keepPushToken(callId: String, rtcToken: String?): Boolean {
        val c = config ?: return false
        val call = state.value.active?.takeIf { it.callId == callId && it.phase == CallPhase.INCOMING } ?: return false
        if (rtcToken == null || callCredentials != null) return false
        callCredentials = c.credentials.copy(rtcToken = rtcToken)
        Log.i { "Ring push for a call already ringing: answering joins with its audio token, callId=${call.callId}" }
        return true
    }

    /**
     * A cancel push: the caller gave up before an answer, or someone else answered ([reason]). An answered call is
     * left to its own messages.
     */
    fun cancelFromPush(callId: String, reason: CallEndReason = CallEndReason.CANCELLED) = post {
        pushedInvites.remove(callId)
        schedulePushExpiry()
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
    fun dropPushes() = post { clearPushes() }

    /** How far past its time a waiting ring push may be: what [invite] allows. Before the first connect, the default. */
    private val clockSkewMillis get() = config?.options?.clockSkewMillis ?: RING_CLOCK_ALLOWANCE_MILLIS

    private fun prunePushes() {
        val wall = clock.wallMillis()
        val elapsed = clock.elapsedMillis()
        pushedInvites.entries.removeAll { (_, entry) -> entry.signal.expiresAt + clockSkewMillis <= wall || entry.deadline <= elapsed }
    }

    private fun clearPushes() {
        pushedInvites.clear()
        timers.cancel(TimerKind.PENDING_PUSHES)
    }

    /** Drops the expired pushes, and sets the timer for the next one to expire. */
    private fun schedulePushExpiry() {
        prunePushes()
        val wait = pushedInvites.values.minOfOrNull {
            minOf(it.signal.expiresAt + clockSkewMillis - clock.wallMillis(), it.deadline - clock.elapsedMillis())
        } ?: return timers.cancel(TimerKind.PENDING_PUSHES)
        timers.start(TimerKind.PENDING_PUSHES, wait.coerceAtLeast(1))
    }

    private suspend fun ringPushed() {
        prunePushes()
        val waiting = pushedInvites.values.toList()
        clearPushes()
        waiting.forEach { invite(it.callerId, it.signal, it.rtcToken) }
    }

    private fun notFromPeer(publisher: String, signal: Signal) =
        reportUnexpected("reply_from_stranger", mapOf("sender" to publisher, "call_id" to signal.callId, "action" to signal.action.name.lowercase(),
            "channel_name" to signal.channel)) {
            "Ignored reply: not from this call's peer, sender=$publisher, callId=${signal.callId}, action=${signal.action}, channel=${signal.channel}"
        }
    private suspend fun join() {
        val c = config ?: return
        val call = state.value.active ?: return
        val explicitCredentials = callCredentials
        timers.cancel(TimerKind.INVITATION)
        update(state.value.joining())
        timers.start(TimerKind.MEDIA, c.options.mediaTimeoutMillis, call.callId)
        val epoch = generation
        Log.i { "Joining the audio: callId=${call.callId}, channel=${call.channel}" }
        tokens.startMedia {
            // The call's own token, else a fresh one from the host. Audio tokens belong to one channel, so there's no other fallback.
            // Asking the host anyway, the same request renews the Signaling token, so the call starts with both fresh.
            val media = AgoraTokenRequest.Media(call.channel, call.callId)
            val fresh = try {
                explicitCredentials?.rtcToken?.let { mapOf(media to it) } ?: tokens.fetch(c, listOf(AgoraTokenRequest.Signaling, media))
            } catch (_: TimeoutCancellationException) {
                post { if (epoch == generation && state.value.active?.callId == call.callId) fail(CallingError(CallingErrorCode.TIMEOUT, "Media credential request timed out.")) }
                return@startMedia
            }
            post {
                val active = state.value.active
                if (epoch != generation) return@post
                val token = fresh[media]
                if (active?.callId == call.callId) {
                    if (token == null) fail(CallingError(CallingErrorCode.CREDENTIAL_FAILURE, "No media token is available for this call."))
                    else {
                        // The latest choice, which may have changed while the token was fetched.
                        joinedOnSpeaker = active.speakerphoneEnabled
                        joinedDisconnectDetectionMillis = c.options.disconnectDetectionTimeoutMillis
                        bridge.joinAudio(call.callId, call.channel, c.uid, c.credentials.copy(rtcToken = token), joinedOnSpeaker, joinedDisconnectDetectionMillis)
                    }
                }
                fresh[AgoraTokenRequest.Signaling]?.let { renewToken(AgoraCredentialScope.SIGNALING, it) }
            }
        }
    }

    private fun media(id: String, local: Boolean = false, remote: Boolean = false) {
        if (state.value.active?.callId != id) return
        if (remote && timing.peerHasLeft) {
            // The peer's audio came back during the wait: the call goes on, and its duration counts again.
            Log.i { "Peer rejoined the audio; the call goes on: callId=$id" }
            timers.cancel(TimerKind.PEER_LEFT)
            timing.peerRejoined()
        }
        var next = state.value.media(id, local, remote)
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
        if (call.microphoneMuted && bridge.setMicrophoneMuted(true) is CommandResult.Rejected) actual = actual.copy(microphoneMuted = false)
        // Where the engine starts by itself: the speaker if it joined on it, else a connected headset or the earpiece.
        val joinedOn = if (joinedOnSpeaker) AudioRoute.SPEAKER else call.headsetOrEarpiece
        val chosen = chosenBeforeJoin?.takeIf { it in call.selectable } ?: if (call.speakerphoneEnabled) AudioRoute.SPEAKER else call.headsetOrEarpiece
        chosenBeforeJoin = null
        if (chosen != joinedOn && bridge.setAudioRoute(chosen) is CommandResult.Rejected) {
            actual = actual.copy(speakerphoneEnabled = joinedOnSpeaker, audioRoute = null)
        }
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

    /** Why the call is on hold: another call (core asks), or a taken microphone (Agora says). Empty when it isn't. */
    private val holds = mutableSetOf<HoldCause>()
    private enum class HoldCause { PHONE_CALL, MICROPHONE }
    /** True for a moment after a microphone hold was lifted without Agora's word. A microphone failure that ends the call is then reported. */
    private var microphoneSettling = false

    /** Core's hold for another call, a phone call or another app's. Only a call in progress can be held. */
    fun setOnHold(id: String, onHold: Boolean): CommandResult {
        val call = state.value.active?.takeIf { it.callId == id && it.phase in AgoraCallState.IN_PROGRESS }
            ?: return rejected(CallingErrorCode.INVALID_STATE, "Only a call in progress can be held.")
        Log.i { "${if (onHold) "Holding" else "Resuming"} the call for another call: callId=${call.callId}" }
        // On first, so the call sends sound as soon as it resumes. Agora may not start it again by itself.
        // Each resume starts its own wait, so an earlier one can't lift a hold that a later refusal set.
        timers.cancel(TimerKind.MICROPHONE_BACK)
        if (onHold) {
            // Held again: nothing to turn on.
        } else if (!setMicrophoneOn(call.callId, true)) {
            // The call stays on hold, without sound, until the microphone comes back or the user hangs up.
            hold(HoldCause.MICROPHONE, true)
        } else if (HoldCause.MICROPHONE in holds) {
            // Agora took the microphone back, but it doesn't always say so after it was turned off and on.
            timers.start(TimerKind.MICROPHONE_BACK, MICROPHONE_BACK_WAIT_MILLIS, call.callId)
        }
        val result = hold(HoldCause.PHONE_CALL, onHold)
        // Off while held, so Android gives the microphone to the other call's app even with this app in front.
        if (onHold && result is CommandResult.Accepted) setMicrophoneOn(call.callId, false)
        return result
    }

    /** Turns the microphone on or off once the audio has joined. Returns false if Agora refused. */
    private fun setMicrophoneOn(callId: String, on: Boolean): Boolean {
        if (!audioJoined) return true
        val result = bridge.setMicrophoneOn(on)
        if (result !is CommandResult.Rejected) return true
        val name = if (on) "on" else "off"
        reportUnexpected("microphone_${name}_rejected", mapOf("call_id" to callId, "code" to result.error.providerCode.orEmpty())) {
            "Couldn't turn the microphone $name: callId=$callId, error=${result.error}"
        }
        return false
    }

    /**
     * Adds or removes a [cause]. The call is held while any cause remains: no audio either way, no time limit.
     * A microphone hold keeps the microphone open, so Agora can still say when it's free. A hold for another call
     * also turns it off ([setOnHold]).
     */
    private fun hold(cause: HoldCause, on: Boolean): CommandResult {
        val call = state.value.active ?: return CommandResult.Accepted
        if (on) holds += cause else holds -= cause
        val held = holds.isNotEmpty()
        if (held == call.onHold) return CommandResult.Accepted
        if (audioJoined) {
            val result = bridge.setOnHold(held, call.microphoneMuted)
            if (result is CommandResult.Rejected) { if (on) holds -= cause else holds += cause; return result }
        }
        Log.i { "Call ${if (held) "on hold" else "off hold"}: callId=${call.callId}, causes=$holds" }
        update(state.value.copy(active = call.copy(onHold = held)))
        // So the other phone can say "On hold" rather than play silence.
        send(call, if (held) SignalAction.HOLD else SignalAction.RESUME)
        return CommandResult.Accepted
    }

    /** A connection dropped: wait up to the reconnect window, from the drop, unless already waiting. */
    private fun startReconnectWindow(callId: String, alreadyWaited: Long = 0) {
        if (timing.recovering) return
        val window = config?.options?.reconnectTimeoutMillis ?: return
        timing.startRecovery(alreadyWaited)
        Log.i { "Waiting up to ${window}ms for the connection to come back: callId=$callId" }
        timers.start(TimerKind.RECONNECT, (window - alreadyWaited).coerceAtLeast(0), callId)
    }

    /** Stops waiting once neither phone is reconnecting. */
    private fun reconnectWindowDone() {
        val call = state.value.active
        if (!timing.recovering || call?.reconnecting == true || call?.peerReconnecting == true) return
        Log.i { "The connection came back after ${timing.recoveryMillis()}ms: callId=${call?.callId}" }
        timing.recovered()
        timers.cancel(TimerKind.RECONNECT)
    }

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
        bridge.publish(message.recipient, body, message.id)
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
        holds.clear()
        microphoneSettling = false
        tokens.cancelMedia()
        safely("stop watching audio devices") { bridge.stopWatchingAudioDevices() }
        safely("leave audio") { bridge.leaveAudio() }
        val stats = audioStats.finish()
        liveQuality.value = null; liveProviderStats.value = null
        callCredentials = null
        timing.reset()
        audioJoined = false
        headsetLeft = false
        chosenBeforeJoin = null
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
        schedulePushExpiry()
        tokens.cancelAll()
        safely("disconnect") { bridge.disconnect() }
        config = null
        // The call's outcome was set by finish(); this records only why the connection closed.
        update(state.value.copy(connection = ConnectionState.DISCONNECTED, active = null, connectionError = error))
    }
    private fun timer(kind: TimerKind, id: String?) {
        Log.i { "Timer fired: ${kind.name.lowercase()}, callId=$id" }
        when (kind) {
            TimerKind.CONNECTION -> closeConnection(error = CallingError(CallingErrorCode.TIMEOUT, "Signaling connection timed out."))
            TimerKind.INVITATION -> if (state.value.active?.callId == id) finish(CallEndReason.NO_ANSWER, true)
            TimerKind.MEDIA -> if (state.value.active?.callId == id) fail(CallingError(CallingErrorCode.TIMEOUT, "Media connection timed out."))
            TimerKind.PEER_LEFT -> if (state.value.active?.callId == id) finish(CallEndReason.UNKNOWN, false)
            TimerKind.PENDING_PUSHES -> schedulePushExpiry()
            TimerKind.MICROPHONE_BACK -> if (state.value.active?.callId == id && holds == setOf(HoldCause.MICROPHONE)) {
                Log.i { "Agora didn't say the microphone is back; resuming the call anyway: callId=$id" }
                // Only once the call did resume: a refused resume leaves it held, and nothing to report later.
                if (hold(HoldCause.MICROPHONE, false) is CommandResult.Accepted) {
                    microphoneSettling = true
                    timers.start(TimerKind.MICROPHONE_SETTLING, MICROPHONE_SETTLING_MILLIS, id)
                }
            }
            TimerKind.MICROPHONE_SETTLING -> microphoneSettling = false
            TimerKind.RINGING_RETRY -> state.value.active?.takeIf { it.callId == id && it.phase == CallPhase.INCOMING }?.let { send(it, SignalAction.RINGING) }
            TimerKind.RECONNECT -> state.value.active?.takeIf { it.callId == id && it.phase == CallPhase.RECONNECTING }?.let {
                fail(CallingError(CallingErrorCode.CONNECTION_LOST,
                    if (it.reconnecting) "Audio connection lost." else "The other phone lost its connection."))
            }
        }
    }
    /**
     * A token is about to expire: fetch a new one from the host and hand it to Agora. During a call's audio, one
     * request renews both tokens, since the other one expires too, sooner or later.
     * A failure is only logged. The connection still works until the token really expires; then Agora
     * drops it and the connection fails with CREDENTIAL_FAILURE, which tells the app to connect again.
     */
    private fun requestCredentials(expiring: AgoraCredentialScope) {
        val c = config ?: return
        val call = state.value.active
        // An audio token belongs to one call's channel; with no call there's nothing to renew.
        if (expiring == AgoraCredentialScope.MEDIA && call == null) { Log.w { "Audio token expiring with no call; not renewing it." }; return }
        val media = call?.takeIf { expiring == AgoraCredentialScope.MEDIA || audioJoined }?.let { AgoraTokenRequest.Media(it.channel, it.callId) }
        val requests = listOfNotNull(AgoraTokenRequest.Signaling, media)
        val names = requests.joinToString(",") { it.credentialScope.name.lowercase() }
        val epoch = generation
        tokens.startRenewal(requests.map { it.credentialScope }.toSet()) {
            val fresh = try { tokens.fetch(c, requests) }
            catch (_: TimeoutCancellationException) {
                Log.w { "Token refresh timed out: scope=$names" }
                return@startRenewal
            }
            post {
                if (epoch != generation) return@post
                for (request in requests) {
                    if (request is AgoraTokenRequest.Media && request.callId != state.value.active?.callId) continue
                    val token = fresh[request]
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
        val c = config ?: return rejected(CallingErrorCode.INVALID_STATE, "Connect before changing settings.")
        Log.i { "New settings: $options" }
        config = c.copy(options = options)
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
        val c = config ?: return CompletableDeferred(rejected(CallingErrorCode.INVALID_STATE, "Connect before renewing credentials."))
        val number = (renewalsStarted[target] ?: 0) + 1
        renewalsStarted[target] = number
        val epoch = generation
        // An audio token is for one call's channel.
        val forCall = state.value.active?.callId
        val result = CompletableDeferred<CommandResult>()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val error = try { withTimeout(c.options.operationTimeoutMillis) { bridge.renewCredentials(credentials, target) } }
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
        val c = config
        if (c == null || epoch != generation) {
            Log.i { "Token renewed for a closed connection; not kept: scope=$scopeName, credentials=$credentials" }
            return rejected(CallingErrorCode.INVALID_STATE, "The connection closed during the renewal.")
        }
        if (number != renewalsStarted[target]) {
            Log.i { "Token renewed, but a newer renewal started; not kept: scope=$scopeName, credentials=$credentials" }
            return CommandResult.Accepted
        }
        Log.i { "Token renewed: scope=$scopeName, credentials=$credentials" }
        if (target == AgoraCredentialScope.SIGNALING) config = c.copy(credentials = credentials)
        if (target == AgoraCredentialScope.MEDIA) {
            if (forCall == state.value.active?.callId) callCredentials = credentials
            else Log.i { "Audio token renewed for a call that ended meanwhile; not kept: callId=$forCall" }
        }
        return CommandResult.Accepted
    }

    private companion object {
        /** The most ring pushes kept waiting for the connection; the oldest goes first. */
        const val MAX_PENDING_PUSHES = 20
        /** The longest a ring push waits for the connection: the longest invitation timeout. */
        const val MAX_PUSH_WAIT_MILLIS = 60_000L
        /** How long to wait for the peer's END message after they leave the audio channel. */
        const val PEER_LEFT_GRACE_MILLIS = 2_000L
        /** How long a call waits, after another call ends, for Agora to say the microphone is back. Then it resumes anyway. */
        const val MICROPHONE_BACK_WAIT_MILLIS = 6_000L
        /** How long after that a microphone failure that ends the call is reported as a non-fatal. */
        const val MICROPHONE_SETTLING_MILLIS = 10_000L
        /** How long an incoming call waits to tell an unreachable caller again that it's ringing. */
        const val RINGING_RETRY_MILLIS = 3_000L
        // While ringing there is no audio yet: the choice is kept and applied when audio joins.
        val CONTROLLABLE_PHASES = setOf(CallPhase.OUTGOING, CallPhase.INCOMING, CallPhase.CONNECTING, CallPhase.IN_CALL, CallPhase.RECONNECTING)
        /** What a callee sends about a call it thinks is ringing here. Each gets END if the call isn't going on. */
        val CALLEE_REPLIES = setOf(SignalAction.RINGING, SignalAction.ACCEPT)
    }
}
