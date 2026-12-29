package com.lokalapps.sdk.calling.internal.runtime

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.core.logging.Log

/**
 * What the runtime remembers of the latest calls, by call ID: their ring pushes, the calls that finished, and the
 * provider each belongs to. Each list keeps only the newest few. Read and changed on the runtime's own thread.
 */
internal class RecentCalls {
    /** The latest ring pushes, for their caller's name and photo: the push may come before its call. */
    private val ringPushes = linkedMapOf<String, CallPush>()
    /** When each of the latest ring pushes first arrived, on the monotonic clock, for the call's summary. */
    private val pushArrivals = linkedMapOf<String, Long>()
    /** The last calls to finish here: a ring push for one of them comes too late to ring. */
    private val finished = linkedSetOf<String>()
    /**
     * The provider each of the latest call IDs belongs to: the first one a ring push named or a call came over. A call
     * stays on one provider for its whole life, so a push or a ring for its ID from another provider is dropped.
     */
    private val owners = linkedMapOf<String, CallingProvider>()

    /** The latest ring push for [callId], if it is still remembered. */
    fun ringPush(callId: String): CallPush? = ringPushes[callId]

    /** When the first ring push for [callId] arrived, if it is still remembered. */
    fun pushArrivedAt(callId: String): Long? = pushArrivals[callId]

    /** A ring push came, at [arrived]. Only its call's first push sets the arrival time. */
    fun ringPushed(push: CallPush, arrived: Long) {
        if (push.callId !in pushArrivals) {
            pushArrivals[push.callId] = arrived
            if (pushArrivals.size > MAX_RING_PUSHES) pushArrivals.remove(pushArrivals.keys.first())
        }
        ringPushes.remove(push.callId)
        ringPushes[push.callId] = push
        if (ringPushes.size > MAX_RING_PUSHES) ringPushes.remove(ringPushes.keys.first())
    }

    fun hasFinished(callId: String): Boolean = callId in finished

    fun finished(callId: String) {
        finished.remove(callId)
        finished += callId
        if (finished.size > MAX_FINISHED_CALLS) finished.remove(finished.first())
    }

    /**
     * Whether [callId] is [provider]'s: no other provider had it first. A new ID becomes [provider]'s. A ring or push
     * from the wrong provider is the backend's mistake, and is reported: [what] names it. [live] are the calls going
     * on now, whose IDs are never forgotten.
     */
    fun owns(provider: CallingProvider, callId: String, what: String, live: () -> Set<String>): Boolean {
        val owner = owners[callId]
        if (owner == null) {
            owners[callId] = provider
            // The oldest goes, but never a live call's: its ID must stay its provider's until it ends.
            if (owners.size > MAX_CALL_OWNERS) {
                val liveNow = live()
                owners.keys.firstOrNull { it !in liveNow }?.let(owners::remove)
            }
            return true
        }
        if (owner == provider) return true
        Log.unexpected("call_id_on_two_providers", mapOf("call_id" to callId, "provider" to provider.code, "owner" to owner.code, "what" to what)) {
            "Dropped a $what: the call is ${owner.code}'s, and this came over ${provider.code}, callId=$callId"
        }
        return false
    }
}

/** How many ring pushes are kept for their caller's name and photo. */
private const val MAX_RING_PUSHES = 20

/** How many call IDs' providers are remembered. */
private const val MAX_CALL_OWNERS = 40

/** How many finished calls are remembered, so a late ring push for one of them doesn't ring. */
private const val MAX_FINISHED_CALLS = 20
