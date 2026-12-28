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

    @Test fun errorsIsThePillAfterThisCall() {
        assertEquals("Errors", TimelineFilter.entries.last().label)
        assertEquals(TimelineFilter.THIS_CALL, TimelineFilter.entries[TimelineFilter.entries.size - 2])
    }
}
