package com.lokalapps.sdk.calling.stream.call

import com.lokalapps.sdk.calling.CallingError
import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.calling.stream.common.StreamCallRef
import kotlin.time.Clock
import kotlin.time.TimeSource
import kotlin.concurrent.Volatile
import kotlinx.coroutines.Job
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal interface CallClock {
    fun wallMillis(): Long
    fun elapsedMillis(): Long
}

@OptIn(kotlin.time.ExperimentalTime::class)
internal class SystemCallClock : CallClock {
    private val origin = TimeSource.Monotonic.markNow()
    override fun wallMillis() = Clock.System.now().toEpochMilliseconds()
    override fun elapsedMillis() = origin.elapsedNow().inWholeMilliseconds
}

/**
 * One call attempt and what the handler tracks about it. The handler changes it, on its own dispatcher;
 * the commands go back to the handler.
 */
internal class StreamProviderCall(
    override val context: ProviderCallContext,
    initial: ProviderCallState,
    private val handler: StreamCallingHandler,
    val ref: StreamCallRef,
    /** This phone rang the other one. */
    val outgoing: Boolean,
    /** The other user's ID in Stream. Null for a call that failed before it was read. */
    val peerId: String? = null,
    override val recordsWhileOnHold: Boolean = false,
) : ProviderCall {
    private val mutable = MutableStateFlow(initial)
    override val state: StateFlow<ProviderCallState> = mutable.asStateFlow()

    val ongoing: ProviderCallState.Ongoing? get() = mutable.value as? ProviderCallState.Ongoing
    val phase: CallPhase? get() = ongoing?.phase

    /** The ring request went to Stream, so the other phone may know of the call. */
    var ringRequested = false
    /** This phone's audio joined. */
    var joined = false
    /** The other phone's audio joined. */
    var remoteJoined = false
    /** The call's sound flows both ways, as the transport said, or the wait for that is over. */
    var soundFlowing = false
    /** Waits a short time for the sound to flow, once both phones' audio has joined. */
    var soundTimer: Job? = null
    /** When the call reached IN_CALL, on the elapsed clock. */
    var connectedAtElapsed: Long? = null
    /** The step in progress: ringing the other phone, or accepting and joining. */
    var work: Job? = null
    /** The caller's audio joining while the call rings, where the transport does that. A ring that ends unanswered leaves it. */
    var earlyJoin: Job? = null
    /** This phone's audio dropped and Stream is getting it back. */
    var reconnecting = false
    /** The other phone's audio left the call that nobody ended. */
    var peerLeft = false
    /** The other phone said it put the call on hold. */
    var peerOnHold = false
    /** The timer of the current phase: ringing, waiting for the audio, or waiting for this phone's audio to come back. */
    var timer: Job? = null
    /** Waits for the other phone to join again after it left. */
    var peerTimer: Job? = null
    /** Stream's login dropped during the call: the other phone's hang-up, hold and the backend's end can't arrive. */
    var loginLost = false
    /** Why the login was lost, when Stream said. */
    var loginError: CallingError? = null
    /** Waits for the login to come back. */
    var loginTimer: Job? = null
    /** Adds up what Stream reports about the call's sound. */
    val stats = StreamStatsCollector()
    /** The finished call's numbers. Set just before the call's last state. */
    @Volatile var finalStats: StreamCallStats? = null
    override val quality: CallQuality? get() = finalStats?.quality
    override val providerStats: JsonObject? get() = finalStats?.providerStats
    /** The call's numbers so far, renewed whenever Stream reports something. */
    val live = MutableStateFlow<CallQuality?>(null)
    override val liveQuality: StateFlow<CallQuality?> = live.asStateFlow()
    val liveStats = MutableStateFlow<JsonObject?>(null)
    override val liveProviderStats: StateFlow<JsonObject?> = liveStats.asStateFlow()

    fun update(change: (ProviderCallState.Ongoing) -> ProviderCallState.Ongoing) {
        val now = ongoing ?: return
        mutable.value = change(now)
    }

    /** Ends the call with [outcome]. False when it had already ended. */
    fun finish(outcome: ProviderCallState): Boolean {
        if (ongoing == null) return false
        mutable.value = outcome
        timer?.cancel()
        peerTimer?.cancel()
        loginTimer?.cancel()
        work?.cancel()
        soundTimer?.cancel()
        // A join still running from the ring stops here. Whoever ended the call leaves its audio.
        earlyJoin?.cancel()
        return true
    }

    fun durationSeconds(clock: CallClock): Int = connectedAtElapsed?.let {
        ((clock.elapsedMillis() - it).coerceAtLeast(0) / 1_000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    } ?: 0

    override suspend fun accept() = handler.accept(this)
    override suspend fun reject(reason: RejectReason) = handler.reject(this, reason)
    override fun ringing() = handler.ringing(this)
    override suspend fun hangup() = handler.hangup(this)
    override suspend fun end(reason: CallEndReason) = handler.end(this, ProviderCallState.Ended(reason))
    override suspend fun fail(error: CallingError) = handler.end(this, ProviderCallState.Failed(error))
    override suspend fun setOnHold(onHold: Boolean) = handler.setOnHold(this, onHold)
    override suspend fun setMicrophoneMuted(muted: Boolean) = handler.setMicrophoneMuted(this, muted)
    override suspend fun selectAudioRoute(route: AudioRoute) = handler.selectAudioRoute(this, route)

    override fun toString() = "StreamProviderCall(callId=${context.callId})"
}
