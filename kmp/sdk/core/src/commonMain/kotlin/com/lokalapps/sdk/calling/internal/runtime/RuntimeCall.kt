package com.lokalapps.sdk.calling.internal.runtime

import com.lokalapps.sdk.calling.internal.microphone.*
import com.lokalapps.sdk.calling.internal.summaries.TimelineRecorder

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.core.permissions.PermissionState
import com.lokalapps.sdk.core.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

/**
 * The SDK's [CallHandle]: everything about one call. It follows the provider's call, mirrors its
 * state, sends the call's events and forwards the app's commands.
 * State changes happen on [scope]'s dispatcher.
 *
 * Sections, in order: state, the app's commands, following the provider, outcomes, command helpers.
 */
internal class RuntimeCall(
    override val context: CallContext,
    firstPhase: CallPhase,
    private val scope: CoroutineScope,
    private val notify: (CallingEvent) -> Unit,
    /** Tells the runtime this call has finished, before its final event is sent. */
    private val onFinished: (RuntimeCall) -> Unit,
    /** Tells the runtime the user answered this call: at once, or, when [waitsForCheck], before the provider answers. */
    private val onAnswered: (RuntimeCall) -> Unit = {},
    /** Whether the provider answers only after the app's accept check says GO: see [answerAfterCheck]. */
    private val waitsForCheck: (RuntimeCall) -> Boolean = { false },
    /** Tells the runtime the user answered or declined this call while it rang, before the provider acts. */
    private val onRingHandled: (RuntimeCall) -> Unit = {},
    /** Checks microphone permission before answering, asking the user if it's missing. */
    private val allowMicrophone: suspend (RuntimeCall) -> PermissionState = { PermissionState.GRANTED },
    startOnSpeaker: Boolean = false,
    /** Whether Android may register this call with Telecom: the backend's setting, read when the call starts. */
    val androidTelecom: () -> Boolean = { true },
    /** Milliseconds on a clock that never jumps, for the call's [CallSummary]. */
    private val elapsedMillis: () -> Long = { 0 },
    /** The phone's own clock, in milliseconds since 1970, for the summary's start and end. */
    private val wallMillis: () -> Long = { 0 },
    /** When an incoming call's ring push arrived, by [elapsedMillis], or null with no push before the call. */
    private var pushedAt: Long? = null,
    /** Gets the call's summary once, after its last event. */
    private val onSummary: (CallSummary) -> Unit = {},
    /** The user the call's provider is logged in as now, for the summary. Null when nobody is. */
    private val userId: () -> String? = { null },
    caller: Caller = Caller(),
    /** How the invitation asked to show the caller. A later ring push's name and photo come before it. */
    val invited: Caller = Caller(),
) : CallHandle {
    private val mutableCaller = MutableStateFlow(caller)
    override val caller: StateFlow<Caller> = mutableCaller.asStateFlow()
    /** The ring push named the caller after the call began ringing. */
    fun showCaller(caller: Caller) {
        if (caller == mutableCaller.value) return
        Log.i { "Caller updated from the ring push: $about, caller=$caller" }
        mutableCaller.value = caller
    }
    /** Whether this call came in, rather than went out. */
    val isIncoming get() = firstPhaseWas == CallPhase.INCOMING
    private val firstPhaseWas = firstPhase
    private val mutableState = MutableStateFlow(CallState(CallStatus.Ongoing(firstPhase), audioRoute = if (startOnSpeaker) AudioRoute.SPEAKER else AudioRoute.EARPIECE, audioDevices = BUILT_IN_DEVICES))
    override val state: StateFlow<CallState> = mutableState.asStateFlow()
    internal fun setSystemIncomingCallVisible(visible: Boolean) {
        mutableState.update { it.copy(systemIncomingCallVisible = visible && (it.status as? CallStatus.Ongoing)?.phase == CallPhase.INCOMING) }
    }
    override val microphone = Microphone()
    override val audio = Audio()

    val provider get() = context.call.provider
    // Kept from the first time it is known: a call that ends because the user logged out has no login left when its
    // summary is made. Read once the provider has the call, on the SDK's thread, never on the thread that called call().
    private var userIdSeen: String? = null
    private fun knownUserId(): String? = userIdSeen ?: userId()?.also { userIdSeen = it }
    /** Starts every log line about this call. */
    private val about get() = "provider=${provider.code}, callId=$callId"
    val completed get() = state.value.status.let { it is CallStatus.Ended || it is CallStatus.Failed }
    /** Whether the call is still ringing here. */
    val ringing get() = (state.value.status as? CallStatus.Ongoing)?.phase == CallPhase.INCOMING
    /** The user accepted, and the provider answers once the app's accept check says GO. The call shows CONNECTING meanwhile. */
    @Volatile var waitingForCheck = false
        private set

    /** Null until the provider has the call, and forever if it never got it. */
    @Volatile private var providerCall: ProviderCall? = null
    /** Whether [CallingEvent.CallConnected] has been sent; it's sent once per call. */
    private var connectedAnnounced = false
    /** Whether the call ever reached IN_CALL. */
    val connected get() = connectedAnnounced
    // Times for the summary, by [elapsedMillis]. A call starts when call() is made, or when it rings here.
    private val startedAt = elapsedMillis()
    private var rangAt: Long? = null
    private var answeredAt: Long? = null
    private var connectedAt: Long? = null
    private val startedAtWall = wallMillis()
    /** When an outgoing call was answered, or an incoming one stopped ringing here without [accept]. */
    private var ringEndedAt: Long? = null
    /** The step the call was at when it finished. */
    private var endedIn = firstPhase
    private val reconnects = Spans()
    private val mutes = Spans()
    private val holds = Spans()
    /** The other phone has the call on hold. */
    private var peerHeld = false
    /** The call's last audio route, or null before one was given. */
    private var lastRoute: AudioRoute? = null
    private var routeChanges = 0
    // An incoming call rings here from its start.
    private val timeline = TimelineRecorder(startedAt).also { if (context.direction == CallDirection.INCOMING) it.event(CallTimelineEventType.RINGING, startedAt) }

    private val commands = Mutex()
    private val confined = scope.coroutineContext.minusKey(Job)

    // The app's commands.

    inner class Microphone : CallMicrophone {
        override suspend fun setMuted(muted: Boolean) = command("mute $muted") { it.setMicrophoneMuted(muted) }
        override suspend fun toggle() = command("mute toggle") { it.setMicrophoneMuted(!it.now.microphoneMuted) }
    }

    inner class Audio : CallAudio {
        override suspend fun select(route: AudioRoute) = command("audio route $route") { call ->
            val system = systemAudio ?: return@command call.selectAudioRoute(route)
            if (system.devices.none { it.route == route }) return@command CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "$route isn't connected."))
            if (!system.select(route)) return@command CommandResult.Rejected(CallingError(CallingErrorCode.PROVIDER_FAILURE, "The phone didn't change the audio route."))
            // Shown at once. The system's own report follows, and corrects it if the sound ends up elsewhere.
            // A report that came while the system was asked is newer, and stays. The system reports on the SDK's
            // own thread, so the check and the change run there too: no report can come between them.
            withContext(confined) {
                if (systemAudio === system) systemAudioChanged(route, system.devices, system.select)
            }
            CommandResult.Accepted
        }
    }

    /** The system's routes for this call, while the system has it. */
    private class SystemAudio(val route: AudioRoute, val devices: List<AudioDevice>, val select: suspend (AudioRoute) -> Boolean)
    private var systemAudio: SystemAudio? = null

    /**
     * The system has this call and owns its audio route: Telecom on Android. Its [route] and [devices] replace the
     * provider's in the state, and [select] asks it for a route, returning whether it agreed. Called on each change.
     */
    fun systemAudioChanged(route: AudioRoute, devices: List<AudioDevice>, select: suspend (AudioRoute) -> Boolean) {
        if (completed) return
        val before = systemAudio
        systemAudio = SystemAudio(route, devices, select)
        if (before?.route != route || before.devices != devices) Log.i { "The system's audio route: $about, route=$route, devices=$devices" }
        mutableState.update { it.copy(audioRoute = route, audioDevices = devices.ifEmpty { BUILT_IN_DEVICES }) }
        noteRoute(route, elapsedMillis())
    }

    /** The system let the call's audio go while the call goes on. The provider's routes show again. */
    fun systemAudioGone() {
        if (systemAudio == null) return
        systemAudio = null
        if (completed) return
        Log.i { "The system's audio route is gone; the provider's shows again: $about" }
        (providerCall?.state?.value as? ProviderCallState.Ongoing)?.let(::update)
    }

    /** Counts a change of route for the summary and the timeline. */
    private fun noteRoute(route: AudioRoute, now: Long) {
        // Only once the two phones are in the call: before that, a provider may still be finding the real route.
        if (connectedAt != null && lastRoute != null && lastRoute != route) {
            routeChanges++
            timeline.event(CallTimelineEventType.AUDIO_ROUTE_CHANGED, now, route)
        }
        lastRoute = route
    }

    /** The call's ring push arrived at [at], and is handled only now, after the call rang. A push that came after the ring isn't what rang it. */
    fun pushArrived(at: Long) { if (isIncoming && pushedAt == null && at <= startedAt) pushedAt = at }

    override suspend fun accept(): CommandResult {
        if (waitingForCheck) return invalid()
        if (ringing) withContext(confined) {
            // Still ringing: the provider may have answered by itself while this waited for its turn.
            if (answeredAt == null && ringing) elapsedMillis().let { answeredAt = it; timeline.event(CallTimelineEventType.ANSWERED, it) }
            onRingHandled(this@RuntimeCall)
        }
        if (ringing) allowMicrophone(this).let { if (it != PermissionState.GRANTED) return withContext(confined) { declineWithoutMicrophone(it) } }
        if (ringing && waitsForCheck(this)) return withContext(confined) { waitForCheck() }
        // In the SDK's scope, not the caller's: the provider may answer although the caller was cancelled while it
        // waited, and an answered call needs its answer hook either way.
        return scope.async {
            command("accept") { it.accept() }.also { if (it is CommandResult.Accepted) onAnswered(this@RuntimeCall) }
        }.await()
    }

    override suspend fun reject(): CommandResult {
        if (ringing) withContext(confined) { onRingHandled(this@RuntimeCall) }
        return command("reject") { it.reject() }
    }

    override suspend fun hangup() = when {
        cancelBeforeStart() -> CommandResult.Accepted
        // Hanging up a call that is still ringing here is declining it, so the caller sees DECLINED. So is one waiting
        // for the accept check: the caller hasn't been told it was answered.
        ringing || waitingForCheck -> reject()
        else -> command("hangup") { it.hangup() }
    }

    /**
     * The accept check said GO: the provider answers now. If it can't, the call fails, as the app was told it was
     * accepted. Does nothing for a call that isn't waiting, or has already ended.
     */
    suspend fun answerAfterCheck() {
        if (!waitingForCheck) return
        val result = command("accept") { it.accept() }
        withContext(confined) {
            waitingForCheck = false
            // A ringing snapshot was shown as CONNECTING; show the provider's own phase again.
            providerCall?.state?.value?.let { if (it is ProviderCallState.Ongoing && !completed) update(it) }
        }
        if (result is CommandResult.Rejected && !completed) {
            Log.w { "The provider couldn't answer after the accept check; failing the call: $about, error=${result.error}" }
            failAs(result.error)
        }
    }

    /** Ends the call as core decided, through the provider, so the other phone is told [reason]. */
    suspend fun endAs(reason: CallEndReason) = command("end $reason") { it.end(reason) }.also { reportIfRefused("end", it) }

    /** Fails the call as core decided, through the provider, so the other phone is told. */
    suspend fun failAs(error: CallingError) = command("fail") { it.fail(error) }.also { reportIfRefused("fail", it) }

    /**
     * A provider must end a call core tells it to end. One that refuses leaves the call going on, and this handle
     * with it: ending the handle alone would say the call is over while its audio may still be running. So it's
     * only reported. A call that ended meanwhile refuses too, and that's fine.
     */
    private fun reportIfRefused(command: String, result: CommandResult) {
        if (result !is CommandResult.Rejected || completed || providerCall?.state?.value !is ProviderCallState.Ongoing) return
        Log.unexpected("provider_refused_to_end_call", mapOf("provider" to provider.code, "call_id" to callId, "command" to command,
            "error_code" to result.error.code.name, "provider_code" to result.error.providerCode.orEmpty())) {
            "Provider contract violation: the provider refused to end a call that is still going on: $about, command=$command, error=${result.error}"
        }
    }

    override fun toString() = "CallHandle(callId=$callId)"

    // Following the provider's call.

    /** Gives this call to the provider's [call] and follows its state until it ends. */
    fun follow(call: ProviderCall) {
        knownUserId()
        providerCall = call
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            call.state
                .transformWhile { emit(it); it is ProviderCallState.Ongoing }
                .collect { state ->
                    when (state) {
                        is ProviderCallState.Ongoing -> update(state)
                        is ProviderCallState.Ended -> end(state.reason, state.durationSeconds)
                        is ProviderCallState.Failed -> fail(state.error, state.durationSeconds)
                    }
                }
        }
    }

    /**
     * Applies the provider's outcome now if it already has one. Its collector may not have run yet,
     * for example when a provider ends one call and starts another in the same moment.
     */
    fun catchUp() {
        when (val state = providerCall?.state?.value) {
            is ProviderCallState.Ended -> end(state.reason, state.durationSeconds)
            is ProviderCallState.Failed -> fail(state.error, state.durationSeconds)
            else -> Unit
        }
    }

    private fun update(snapshot: ProviderCallState.Ongoing) {
        knownUserId()
        val wasPreparing = (state.value.status as? CallStatus.Ongoing)?.phase == CallPhase.PREPARING
        // The provider still rings until the accept check says GO; here, the user has already answered.
        val phase = if (waitingForCheck && snapshot.phase == CallPhase.INCOMING) CallPhase.CONNECTING else snapshot.phase
        mutableState.value = CallState(
            status = CallStatus.Ongoing(phase),
            microphoneMuted = snapshot.microphoneMuted,
            connectedAtMillis = snapshot.connectedAtMillis,
            peer = snapshot.peer,
            onHold = snapshot.onHold,
            systemIncomingCallVisible = phase == CallPhase.INCOMING && state.value.systemIncomingCallVisible,
            audioRoute = systemAudio?.route ?: snapshot.audioRoute,
            audioDevices = (systemAudio?.devices ?: snapshot.audioDevices).ifEmpty { BUILT_IN_DEVICES },
        )

        val now = elapsedMillis()
        val wasReconnecting = reconnects.on; val wasMuted = mutes.on; val wasHeld = holds.on
        reconnects.set(snapshot.phase == CallPhase.RECONNECTING, now)
        if (reconnects.on != wasReconnecting) timeline.event(if (wasReconnecting) CallTimelineEventType.RECONNECTED else CallTimelineEventType.RECONNECTING, now)
        noteRoute(systemAudio?.route ?: snapshot.audioRoute, now)
        if (wasPreparing && snapshot.phase != CallPhase.PREPARING) {
            rangAt = now
            timeline.event(CallTimelineEventType.RINGING, now)
            Log.i { "Ringing the other phone: $about" }
            notify(CallingEvent.OutgoingCall(this))
        }
        if (snapshot.phase == CallPhase.IN_CALL && !connectedAnnounced) {
            connectedAnnounced = true
            connectedAt = now
            timeline.event(CallTimelineEventType.CONNECTED, now)
            // From the answer, where this phone saw one. The time the other person took to answer is no fault.
            (answeredAt ?: ringEndedAt)?.let { answered ->
                if (now - answered >= TimelineRecorder.SLOW_CONNECT_MILLIS) timeline.unusual(CallTimelineEventType.SLOW_CONNECT, now, (now - answered).toDouble())
            }
            Log.i { "Call connected: $about" }
            notify(CallingEvent.CallConnected(this))
        }
        // The ring is over once the call moves on: the other phone answered, or this one did without accept().
        val stillRinging = if (isIncoming) snapshot.phase == CallPhase.INCOMING else snapshot.phase == CallPhase.PREPARING || snapshot.phase == CallPhase.OUTGOING
        if (!stillRinging && ringEndedAt == null) ringEndedAt = now
        // Mute and hold count only once the two phones are in the call.
        mutes.set(connectedAt != null && snapshot.microphoneMuted, now)
        holds.set(connectedAt != null && snapshot.onHold, now)
        if (mutes.on != wasMuted) timeline.event(if (wasMuted) CallTimelineEventType.UNMUTED else CallTimelineEventType.MUTED, now)
        if (holds.on != wasHeld) timeline.event(if (wasHeld) CallTimelineEventType.RESUMED else CallTimelineEventType.HELD, now)
        // The other phone's hold, as it reports it. While that phone reconnects, its status says only that, so its
        // hold is taken as unchanged.
        val peerHeldNow = connectedAt != null && when (snapshot.peer) {
            PeerStatus.ON_HOLD -> true
            PeerStatus.RECONNECTING -> peerHeld
            else -> false
        }
        if (peerHeldNow != peerHeld) {
            peerHeld = peerHeldNow
            timeline.event(if (peerHeldNow) CallTimelineEventType.PEER_HELD else CallTimelineEventType.PEER_RESUMED, now)
        }
    }

    /** Takes the provider's numbers so far as a sample for the summary's timeline, once the two phones are in the call. */
    fun sample(quality: CallQuality) {
        if (connectedAt == null || completed) return
        // The timeline is for reading later: a fault in it is reported and never reaches the call.
        try {
            timeline.sample(quality, elapsedMillis())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.unexpected("timeline_sample_failed", mapOf("call_id" to callId), e) { "A timeline sample was left out: callId=$callId, problem=$e" }
        }
    }

    // Outcomes. Each call finishes once, as ended or failed.

    fun end(reason: CallEndReason, durationSeconds: Int = 0) {
        if (!finish(CallStatus.Ended(reason))) return
        Log.i { "Call ended: $about, reason=$reason, duration=${durationSeconds}s" }
        notify(CallingEvent.CallEnded(this, reason, durationSeconds))
        summarize(reason, null, durationSeconds)
    }

    fun fail(error: CallingError, durationSeconds: Int = 0) {
        if (!finish(CallStatus.Failed(error))) return
        Log.w { "Call failed: $about, error=$error, duration=${durationSeconds}s" }
        notify(CallingEvent.CallFailed(this, error, durationSeconds))
        summarize(null, error, durationSeconds)
    }

    /** Sends the finished call's summary: its provider, its times, and how it ended. */
    private fun summarize(reason: CallEndReason?, error: CallingError?, durationSeconds: Int) {
        // A call that ended while reconnecting, muted or on hold was so until now.
        val now = elapsedMillis()
        reconnects.stop(now); mutes.stop(now); holds.stop(now)
        // An incoming call is answered through accept(). One a provider answers by itself counts from when it stopped ringing.
        val connectFrom = if (isIncoming) answeredAt ?: ringEndedAt else startedAt
        // An incoming call rings from its start. An unanswered ring lasted until now.
        val rangFrom = if (isIncoming) startedAt else rangAt
        val rangUntil = listOfNotNull(answeredAt, ringEndedAt).minOrNull() ?: now
        // The summary is for reading later: a fault in it is reported, and the call still ends as it should.
        try {
            onSummary(CallSummary(
                callId, provider, context.direction,
                timeToRingMillis = if (isIncoming) pushedAt?.let { startedAt - it } else rangAt?.let { it - startedAt },
                timeToConnectMillis = connectedAt?.let { connected -> connectFrom?.let { connected - it } },
                reconnectCount = reconnects.count, reconnectMillis = reconnects.millis, durationSeconds = durationSeconds,
                endReason = reason, error = error,
                ringMillis = rangFrom?.let { rangUntil - it },
                endedIn = endedIn,
                muteCount = mutes.count, mutedMillis = mutes.millis, holdCount = holds.count, heldMillis = holds.millis,
                audioRoute = lastRoute ?: state.value.audioRoute, audioRouteChanges = routeChanges,
                longestReconnectMillis = reconnects.longest,
                fromPush = pushedAt != null,
                startedAtEpochMillis = startedAtWall, endedAtEpochMillis = wallMillis(),
                quality = providerCall?.quality, providerStats = providerCall?.providerStats,
                timeline = timeline.timeline(),
                userId = knownUserId(),
            ))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.unexpected("call_summary_failed", mapOf("call_id" to callId), e) { "The call's summary was not sent: callId=$callId, problem=$e" }
        }
    }

    /** Records the outcome once; returns false if the call had already finished. */
    private fun finish(status: CallStatus): Boolean {
        if (completed) return false
        (mutableState.value.status as? CallStatus.Ongoing)?.let { endedIn = it.phase }
        mutableState.value = mutableState.value.copy(status = status, systemIncomingCallVisible = false)
        onFinished(this)
        return true
    }

    // Command helpers.

    /**
     * The user answered but the microphone isn't allowed. The call fails here with PERMISSION_REQUIRED (it's off) or
     * INVALID_CONFIGURATION (the app isn't set up for the microphone), and the caller sees it declined.
     */
    private suspend fun declineWithoutMicrophone(permission: PermissionState): CommandResult {
        // The caller may have given up while the prompt was showing.
        if (completed) return invalid()
        val error = microphoneRefused(permission)
        fail(error)
        val call = providerCall
        if (call != null && call.state.value is ProviderCallState.Ongoing) {
            try {
                call.reject(RejectReason.DECLINED)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.unexpected("provider_reject_threw", mapOf("provider" to provider.code, "call_id" to callId), e) { "Provider reject threw: $about" }
            }
        }
        return CommandResult.Rejected(error)
    }

    /**
     * The user accepted, and the provider answers only after the accept check says GO. The call shows CONNECTING, and
     * the accept succeeds now, so CallKit's answer isn't held up by the backend.
     */
    private fun waitForCheck(): CommandResult {
        if (completed || !ringing) return invalid()
        Log.i { "Accepted; the provider answers after the app's accept check: $about" }
        waitingForCheck = true
        mutableState.update { it.copy(status = CallStatus.Ongoing(CallPhase.CONNECTING), systemIncomingCallVisible = false) }
        onAnswered(this)
        return CommandResult.Accepted
    }

    /** A call hung up before the provider got it ends here, as CANCELLED. */
    private suspend fun cancelBeforeStart(): Boolean = withContext(confined) {
        val unstarted = providerCall == null && !completed
        if (unstarted) end(CallEndReason.CANCELLED)
        unstarted
    }

    /**
     * Holds or resumes the call. Not public: hold is automatic, asked by the runtime for another call and by
     * CallKit on iOS. Runs in turn with the app's commands.
     */
    suspend fun hold(onHold: Boolean): CommandResult = command("setOnHold") { it.setOnHold(onHold) }

    /** Runs one command at a time, only while the provider's call is ongoing. */
    private suspend fun command(name: String, action: suspend (ProviderCall) -> CommandResult): CommandResult {
        val call = providerCall ?: return invalid()
        val result = commands.withLock {
            if (completed || call.state.value !is ProviderCallState.Ongoing) return@withLock invalid()
            try {
                action(call)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.unexpected("provider_call_command_threw", mapOf("provider" to provider.code, "call_id" to callId, "command" to name), e) {
                    "Provider command threw: $about, command=$name"
                }
                CommandResult.Rejected(CallingError(CallingErrorCode.PROVIDER_FAILURE, "Provider command failed."))
            }
        }
        Log.d { "Command $name: $about, result=$result" }
        return result
    }

    /** The provider's latest settings. Safe inside [command], which has checked the call is ongoing. */
    private val ProviderCall.now get() = state.value as ProviderCallState.Ongoing

    private fun invalid() = CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "The call does not accept this command now."))
}

/** What every phone has, offered until the provider lists the real devices. */
private val BUILT_IN_DEVICES = listOf(AudioDevice(AudioRoute.EARPIECE), AudioDevice(AudioRoute.SPEAKER))

/** Counts the times something was on, such as the microphone being muted, with how long in all and the longest time. */
private class Spans {
    var count = 0
        private set
    var millis = 0L
        private set
    var longest = 0L
        private set
    private var since: Long? = null
    val on get() = since != null

    /** Whether it is [on] at [now]. Turning on counts once, until it is off again. */
    fun set(on: Boolean, now: Long) {
        if (!on) return stop(now)
        if (since == null) { count++; since = now }
    }

    /** It is off at [now], if it was on. */
    fun stop(now: Long) {
        val from = since ?: return
        since = null
        millis += now - from
        if (now - from > longest) longest = now - from
    }
}
