package com.lokalapps.sdk.calling

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(CallingProviderApi::class)
class CallStatsGuardsTest {
    @Test fun aFaultInTheNumbersIsReportedOnceAndNeverThrown() {
        val reported = mutableListOf<String>()
        val guard = CallStatsGuard("fake") { step, _ -> reported += step }
        assertEquals(3, guard.run("add") { 3 })
        assertNull(guard.run("add") { error("a bug in the numbers") })
        assertTrue(guard.broken)
        // The numbers stop for this call: nothing more runs, and nothing more is reported.
        var ran = false
        assertNull(guard.run("snapshot") { ran = true; 1 })
        assertEquals(false, ran)
        assertEquals(listOf("add"), reported)
    }

    @Test fun theNextCallStartsClean() {
        val guard = CallStatsGuard("fake") { _, _ -> }
        guard.run("add") { error("a bug") }
        guard.reset()
        assertEquals(1, guard.run("add") { 1 })
    }

    @Test fun aCancelledCoroutineIsNotAFault() {
        val guard = CallStatsGuard("fake") { _, _ -> error("not a fault") }
        assertFailsWith<CancellationException> { guard.run("add") { throw CancellationException("cancelled") } }
        assertEquals(false, guard.broken)
    }

    @Test fun aFaultWhileReadingTheVendorsNumbersGivesNothingAndIsReportedOnce() {
        val reported = mutableListOf<String>()
        val reading = CallStatsReading("fake") { part, cause -> reported += "$part: ${cause.message}" }
        assertEquals(3, reading.read("channel") { 3 })
        // An Error, not an Exception: what a field missing from another version of the vendor's SDK throws.
        assertNull(reading.read<Int>("remote_audio") { throw Error("no such field") })
        assertNull(reading.read<Int>("channel") { error("another fault") })
        // The other numbers are still read.
        assertEquals(4, reading.read("local_audio") { 4 })
        assertEquals(listOf("remote_audio: no such field"), reported)
    }

    @Test fun anErrorInOneWatcherEndsThatWatcherAloneAndIsReported() = runTest {
        val reported = mutableListOf<String>()
        var other = 0
        watchingCallStats("fake", "session", "made-up-call", { part, cause -> reported += "$part: ${cause.message}" }) { throw Error("no such method") }
        watchingCallStats("fake", "participants", "made-up-call", { part, _ -> reported += part }) { other++ }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("session: no such method"), reported)
        assertEquals(1, other)
    }

    @Test fun aCancelledWatcherIsNotAFault() = runTest {
        val reported = mutableListOf<String>()
        val watcher = watchingCallStats("fake", "network", "made-up-call", { part, _ -> reported += part }) { awaitCancellation() }
        testScheduler.advanceUntilIdle()
        watcher.cancel()
        testScheduler.advanceUntilIdle()
        assertTrue(watcher.isCancelled)
        assertEquals(emptyList(), reported)
    }
}
