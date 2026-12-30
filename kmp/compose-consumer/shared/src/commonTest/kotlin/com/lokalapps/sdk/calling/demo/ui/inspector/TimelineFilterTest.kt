package com.lokalapps.sdk.calling.demo.ui.inspector

import com.lokalapps.sdk.calling.demo.presentation.Tone
import com.lokalapps.sdk.calling.demo.timeline.EntryKind
import com.lokalapps.sdk.calling.demo.timeline.TimelineEntry
import kotlin.test.Test
import kotlin.test.assertEquals

class TimelineFilterTest {
    private fun entry(id: Long, kind: EntryKind, tone: Tone, callId: String? = null) = TimelineEntry(id, "00:00:00.000", kind, "title", "summary", tone, callId)
    private val entries = listOf(
        entry(1, EntryKind.COMMAND, Tone.GOOD),
        entry(2, EntryKind.COMMAND, Tone.BAD, callId = "call-1"),
        entry(3, EntryKind.EVENT, Tone.BAD, callId = "call-2"),
        entry(4, EntryKind.LOG, Tone.WARN),
        entry(5, EntryKind.BACKEND, Tone.BAD),
        entry(6, EntryKind.STATE, Tone.NEUTRAL),
    )
    private fun kept(filter: TimelineFilter, callId: String? = null) = entries.filter { filter.keeps(it, callId) }.map { it.id }

    @Test fun errorsKeepsWhatWentWrongWhateverItsKind() {
        assertEquals(listOf(2L, 3L, 5L), kept(TimelineFilter.ERRORS))
        // The current call doesn't narrow it.
        assertEquals(listOf(2L, 3L, 5L), kept(TimelineFilter.ERRORS, callId = "call-1"))
    }

    @Test fun theOtherFiltersKeepTheirKindOrCall() {
        assertEquals(entries.map { it.id }, kept(TimelineFilter.ALL))
        assertEquals(listOf(1L, 2L), kept(TimelineFilter.COMMANDS))
        assertEquals(listOf(2L), kept(TimelineFilter.THIS_CALL, callId = "call-1"))
        assertEquals(emptyList(), kept(TimelineFilter.THIS_CALL))
    }

    @Test fun errorsAndNonFatalsAreThePillsAfterThisCall() {
        assertEquals(listOf("This call", "Errors", "Non-fatals"), TimelineFilter.entries.takeLast(3).map { it.label })
    }

    @Test fun nonFatalsKeepsOnlyTheLogsTitledAsOne() {
        val log = TimelineEntry(7, "00:00:00.000", EntryKind.LOG, "error", "summary", Tone.BAD)
        val nonFatal = log.copy(id = 8, title = "non_fatal · made_up_event")
        val bare = log.copy(id = 9, title = "non_fatal")
        val event = log.copy(id = 10, kind = EntryKind.EVENT, title = "non_fatal")
        val kept = (entries + listOf(log, nonFatal, bare, event)).filter { TimelineFilter.NON_FATALS.keeps(it, null) }.map { it.id }
        assertEquals(listOf(8L, 9L), kept)
        // A non-fatal is an error too.
        assertEquals(true, TimelineFilter.ERRORS.keeps(nonFatal, null))
    }
}
