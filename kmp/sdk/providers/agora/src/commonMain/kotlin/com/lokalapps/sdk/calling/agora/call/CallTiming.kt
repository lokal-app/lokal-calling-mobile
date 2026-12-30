package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.*
import kotlin.time.Clock
import kotlin.time.TimeSource
import kotlinx.coroutines.*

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
 * Elapsed-time markers for one call attempt: when it connected, when the peer left, and when a dropped
 * connection started recovering. Only reads the clock; the coordinator owns the timers and every decision.
 */
internal class CallTiming(private val clock: CallClock) {
    private var connectedAt: Long? = null
    /** When the peer left the audio channel; duration stops there while we wait for their END message. */
    private var peerLeftAt: Long? = null
    /** When the current drop started (this phone's or the other's), while the call waits for it to recover. */
    private var reconnectingSince: Long? = null

    val connected: Boolean get() = connectedAt != null
    val peerHasLeft: Boolean get() = peerLeftAt != null
    val recovering: Boolean get() = reconnectingSince != null

    fun markConnected() { connectedAt = clock.elapsedMillis() }
    fun markPeerLeft() { peerLeftAt = clock.elapsedMillis() }
    /** The peer's audio came back: duration counts again, the short gap included. */
    fun peerRejoined() { peerLeftAt = null }

    fun startRecovery(alreadyWaited: Long) { reconnectingSince = clock.elapsedMillis() - alreadyWaited }
    fun recoveryMillis(): Long = clock.elapsedMillis() - (reconnectingSince ?: 0)
    fun recovered() { reconnectingSince = null }

    fun durationSeconds(): Int = connectedAt?.let {
        (((peerLeftAt ?: clock.elapsedMillis()) - it).coerceAtLeast(0) / 1_000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    } ?: 0

    fun reset() {
        connectedAt = null
        peerLeftAt = null
        reconnectingSince = null
    }
}

/**
 * [PENDING_PUSHES] isn't a call's timer: it drops ring pushes that expired while waiting for the connection.
 * [MICROPHONE_BACK] waits for Agora to say the microphone is back after another call, and [MICROPHONE_SETTLING]
 * is the time after that wait ran out. [MICROPHONE_HELD] is how long a call may be held for the microphone alone
 * before that is reported.
 */
internal enum class TimerKind {
    CONNECTION, INVITATION, MEDIA, PEER_LEFT, RECONNECT, RINGING_RETRY, PENDING_PUSHES, MICROPHONE_BACK, MICROPHONE_SETTLING,
    MICROPHONE_HELD
}
/** Generations fence timer notifications that were already queued when cancellation occurred. */
internal class CallTimers(private val scope: CoroutineScope, private val fire: (TimerKind, String?, Long) -> Unit) {
    private val jobs = mutableMapOf<TimerKind, Job>()
    private val versions = mutableMapOf<TimerKind, Long>()
    fun isCurrent(kind: TimerKind, version: Long): Boolean = versions[kind] == version
    fun start(kind: TimerKind, delayMillis: Long, callId: String? = null) {
        cancel(kind)
        val version = versions.getValue(kind)
        jobs[kind] = scope.launch { delay(delayMillis); fire(kind, callId, version) }
    }
    fun cancel(kind: TimerKind) { jobs.remove(kind)?.cancel(); versions[kind] = (versions[kind] ?: 0) + 1 }
    fun cancelCall() {
        listOf(TimerKind.INVITATION, TimerKind.MEDIA, TimerKind.PEER_LEFT, TimerKind.RECONNECT, TimerKind.RINGING_RETRY,
            TimerKind.MICROPHONE_BACK, TimerKind.MICROPHONE_SETTLING, TimerKind.MICROPHONE_HELD).forEach(::cancel)
    }
    fun cancelAll() { TimerKind.entries.forEach(::cancel) }
}
