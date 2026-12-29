package com.lokalapps.sdk.calling.internal.summaries

import com.lokalapps.sdk.core.logging.Log

/**
 * Collects the summaries that were lost, and reports them as non-fatals: one for each reason, however many summaries it
 * took, so a sweep that drops fifty makes one report and not fifty. An upload that is tried again later is no loss and
 * isn't noted.
 *
 * Not thread-safe: used on the SDK's own thread.
 */
internal class SummaryLosses {
    private class Tally(val firstName: String) {
        var count = 0
        var mostTries = 0
    }

    private val tallies = LinkedHashMap<String, Tally>()

    /** Notes a lost summary. [reason] is one of the constants below or a store's drop reason, in lower case. */
    fun note(reason: String, name: String, tries: Int?) {
        val tally = tallies.getOrPut(reason) { Tally(name) }
        tally.count++
        tally.mostTries = maxOf(tally.mostTries, tries ?: 0)
    }

    fun note(dropped: CallSummaryStore.Dropped) = note(dropped.reason.name.lowercase(), dropped.name, dropped.tries)

    /** Reports what was noted since the last report, then forgets it. */
    fun report() {
        for ((reason, tally) in tallies) {
            Log.unexpected(EVENT, mapOf("reason" to reason, "count" to tally.count.toString(), "most_tries" to tally.mostTries.toString(), "name" to tally.firstName)) {
                "Call summaries were lost and never reached the backend: reason=$reason, count=${tally.count}, mostTries=${tally.mostTries}, first=${tally.firstName}"
            }
        }
        tallies.clear()
    }

    companion object {
        const val EVENT = "call_summary_lost"
        /** The app's uploader said the backend refused it for good. */
        const val GAVE_UP = "gave_up"
        /** It was still waiting when the user logged out, and the last try didn't send it. */
        const val LOGOUT = "logout"
    }
}
