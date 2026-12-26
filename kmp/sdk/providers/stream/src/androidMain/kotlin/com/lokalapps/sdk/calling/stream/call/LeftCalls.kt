package com.lokalapps.sdk.calling.stream.call

/**
 * The calls this phone is leaving or has left, for a logout to close.
 *
 * Stream's leave only starts the work: it closes the audio later, on the client's own scope, and a logout cancels
 * that scope. The call then keeps the microphone recording, and the phone looks busy to every later call. Stream
 * doesn't say when its closing is done, so a logout closes each of these calls itself first. Closing a call twice
 * does nothing.
 *
 * A call is forgotten [keptMillis] after its leave was called, by the clock [now]. Stream has closed it by then:
 * that time is a guess with a wide margin, since Stream gives no bound.
 */
internal class LeftCalls<C : Any>(private val keptMillis: Long = KEPT_MILLIS, private val now: () -> Long) {
    /** Each call with when Stream's leave was called, null while that is still to come. Oldest first. */
    private val calls = linkedMapOf<C, Long?>()

    /** [call] is ending: Stream's leave is still to come. */
    fun ending(call: C) {
        if (call !in calls) calls[call] = null
        val time = now()
        // Never one whose leave is still to come, however many there are.
        calls.entries.removeAll { entry -> entry.value?.let { time - it > keptMillis } == true }
    }

    /** Whether Stream's leave is still to be called for [call], which is then counted as called. False after a logout took the call. */
    fun leaveNow(call: C): Boolean {
        if (call !in calls || calls[call] != null) return false
        calls[call] = now()
        return true
    }

    /** Every call kept, each with whether Stream's leave was called. They are then forgotten. */
    fun takeAll(): List<Pair<C, Boolean>> = calls.map { it.key to (it.value != null) }.also { calls.clear() }

    private companion object {
        const val KEPT_MILLIS = 60_000L
    }
}
