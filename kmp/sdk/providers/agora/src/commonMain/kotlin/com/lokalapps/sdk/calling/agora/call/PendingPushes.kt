package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.agora.common.*
import com.lokalapps.sdk.calling.agora.signaling.*

/**
 * A ring push waiting for the connection: the caller's user ID, the invitation the push stands for, and when it
 * stops waiting (on the monotonic clock).
 */
internal data class PendingPush(val callerId: String, val signal: Signal, val deadline: Long, val rtcToken: String?)

/**
 * Ring pushes that arrived before the connection was up. They ring once it is, unless they expire first.
 * [clockSkewMillis] is how far past its time a waiting push may be. [timers] holds the [TimerKind.PENDING_PUSHES]
 * timer, which the coordinator answers with [scheduleExpiry].
 */
internal class PendingPushes(private val clock: CallClock, private val timers: CallTimers, private val clockSkewMillis: () -> Long) {
    /** By call ID, oldest first. */
    private val waiting = LinkedHashMap<String, PendingPush>()
    val count: Int get() = waiting.size

    /** Keeps a ring push until the connection is up. One already past its time, allowance included, isn't kept. */
    fun add(callerId: String, signal: Signal, rtcToken: String?) {
        prune()
        // As a connected phone would: a push a little past its time still rings, as this phone's clock may be fast.
        // By this phone's clock the ring is over: the clock may be fast, so the push waits for what is left of the allowance.
        val millisLeft = signal.expiresAt - clock.wallMillis()
        val millisToWait = if (millisLeft > 0) millisLeft else millisLeft + clockSkewMillis()
        if (millisToWait <= 0) return
        waiting.remove(signal.callId)
        if (waiting.size >= MAX_PENDING_PUSHES) {
            val oldest = waiting.keys.first()
            waiting.remove(oldest)
            // Ring pushes wait only until the connection is up, so this many shouldn't pile up.
            reportUnexpected("pending_pushes_dropped", mapOf("call_id" to oldest, "limit" to MAX_PENDING_PUSHES.toString())) {
                "Dropped the oldest ring push waiting for the connection: callId=$oldest, limit=$MAX_PENDING_PUSHES"
            }
        }
        waiting[signal.callId] = PendingPush(callerId, signal, clock.elapsedMillis() + millisToWait.coerceAtMost(MAX_PUSH_WAIT_MILLIS), rtcToken)
        scheduleExpiry()
    }

    /** The call was cancelled: its push no longer waits. */
    fun remove(callId: String) {
        waiting.remove(callId)
        scheduleExpiry()
    }

    fun clear() {
        waiting.clear()
        timers.cancel(TimerKind.PENDING_PUSHES)
    }

    /** Drops the expired pushes, and sets the timer for the next one to expire. */
    fun scheduleExpiry() {
        prune()
        val nextExpiryMillis = waiting.values.minOfOrNull {
            minOf(it.signal.expiresAt + clockSkewMillis() - clock.wallMillis(), it.deadline - clock.elapsedMillis())
        } ?: return timers.cancel(TimerKind.PENDING_PUSHES)
        timers.start(TimerKind.PENDING_PUSHES, nextExpiryMillis.coerceAtLeast(1))
    }

    /** The connection is up: the pushes still waiting, oldest first. None wait after this. */
    fun take(): List<PendingPush> {
        prune()
        val taken = waiting.values.toList()
        clear()
        return taken
    }

    private fun prune() {
        val wallNow = clock.wallMillis()
        val elapsedNow = clock.elapsedMillis()
        waiting.entries.removeAll { (_, entry) -> entry.signal.expiresAt + clockSkewMillis() <= wallNow || entry.deadline <= elapsedNow }
    }

    private companion object {
        /** The most ring pushes kept waiting for the connection; the oldest goes first. */
        const val MAX_PENDING_PUSHES = 20
        /** The longest a ring push waits for the connection: the longest invitation timeout. */
        const val MAX_PUSH_WAIT_MILLIS = 60_000L
    }
}
