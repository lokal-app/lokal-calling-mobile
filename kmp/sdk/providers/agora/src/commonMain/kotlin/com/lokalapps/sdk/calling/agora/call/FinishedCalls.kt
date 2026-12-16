package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.*

/**
 * Call IDs this phone finished recently. A message for one of them is ignored, so it can't ring or revive the call.
 * Each keeps the end reason the other phone was told, so a CHECK gets the same answer.
 *
 * An END can come before its call was ever seen here, as when the caller cancels before the invitation arrives.
 * There's no peer yet to check its sender against, and anyone logged in can send one for a call ID. So such an END
 * is kept with its sender ([remember]'s `from`), and counts only against messages from that sender. Several
 * senders can each end the same ID early; none undoes another's.
 */
internal class FinishedCalls(private val clock: CallClock) {
    /** [from]: the senders it's finished for. Null: for everyone, as when this phone finished the call itself. */
    private class Finished(val until: Long, val told: CallEndReason?, val from: Set<String>?)
    private val finished = linkedMapOf<String, Finished>()
    /** Whether [id] is finished for a message from [sender]. */
    fun contains(id: String, sender: String): Boolean {
        prune()
        val known = finished[id] ?: return false
        return known.from == null || sender in known.from
    }
    /** The end reason the other phone was told for [id]; null if it was told none, or [id] is forgotten. */
    fun told(id: String): CallEndReason? { prune(); return finished[id]?.told }
    fun remember(id: String, told: CallEndReason? = null, from: String? = null) {
        prune()
        val known = finished[id]
        // Finished for everyone stays so. Else each early sender is added, so a later one can't undo an earlier one's END.
        val senders = if (from == null || (known != null && known.from == null)) null else known?.from.orEmpty() + from
        finished[id] = Finished(clock.elapsedMillis() + REMEMBER_MILLIS, told ?: known?.told, senders)
        if (finished.size > MAX_REMEMBERED) finished.remove(finished.keys.first())
    }
    private fun prune() { val now = clock.elapsedMillis(); finished.entries.removeAll { it.value.until <= now } }

    private companion object {
        const val REMEMBER_MILLIS = 120_000
        const val MAX_REMEMBERED = 1024
    }
}
