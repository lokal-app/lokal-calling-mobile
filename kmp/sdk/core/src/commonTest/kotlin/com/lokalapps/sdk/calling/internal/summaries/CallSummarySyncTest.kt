package com.lokalapps.sdk.calling.internal.summaries

import com.lokalapps.sdk.calling.CallSummaryUpload
import com.lokalapps.sdk.calling.CallSummaryUploader
import kotlinx.coroutines.CompletableDeferred
import com.lokalapps.sdk.core.logging.Log
import com.lokalapps.sdk.core.testkit.RecordingLogger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The run that hands stored summaries to the app's uploader. */
@OptIn(ExperimentalCoroutinesApi::class)
class CallSummarySyncTest {
    private val files = MemorySummaryFiles()
    private var time = 1_700_000_000_000L
    private var inCall = false
    private val losses = SummaryLosses()
    private val store = CallSummaryStore(files, { time }, { losses.note(it) })

    /** An uploader that records what it was given and answers with [answer]. With a [gate], each upload waits for it. */
    private class Uploader(var answer: (String) -> CallSummaryUpload = { CallSummaryUpload.SENT }) : CallSummaryUploader {
        val got = mutableListOf<String>()
        var gate: CompletableDeferred<Unit>? = null
        var atOnce = 0
        var mostAtOnce = 0
        override suspend fun upload(summaryJson: String): CallSummaryUpload {
            got += summaryJson
            atOnce++
            mostAtOnce = maxOf(mostAtOnce, atOnce)
            try { gate?.await() } finally { atOnce-- }
            return answer(summaryJson)
        }
    }

    private fun TestScope.sync() = CallSummarySync(store, backgroundScope, callInProgress = { inCall }, losses = losses)

    /** Stores [count] summaries, each a millisecond after the one before, with nothing uploading them. */
    private suspend fun stored(count: Int) = repeat(count) { index ->
        time++
        store.save("call-$index", "summary-$index")
    }

    private suspend fun tries() = store.waiting().map { it.tries }

    @Test fun aFinishedCallsSummaryIsUploadedAndThenForgotten() = runTest {
        val sync = sync(); val uploader = Uploader()
        sync.setUploader(uploader); runCurrent()
        sync.add("call-1", "summary-1"); runCurrent()
        assertEquals(listOf("summary-1"), uploader.got)
        assertEquals(0, store.count())
    }

    @Test fun whatWaitedIsUploadedWhenTheUploaderIsSetOldestFirst() = runTest {
        stored(3)
        val sync = sync(); val uploader = Uploader()
        sync.setUploader(uploader); runCurrent()
        assertEquals(listOf("summary-0", "summary-1", "summary-2"), uploader.got)
        assertEquals(0, store.count())
    }

    @Test fun aSummaryTheBackendRefusedIsForgottenAndTheRunGoesOn() = runTest {
        stored(3)
        val uploader = Uploader { if (it == "summary-1") CallSummaryUpload.GIVE_UP else CallSummaryUpload.SENT }
        sync().setUploader(uploader); runCurrent()
        assertEquals(3, uploader.got.size)
        assertEquals(0, store.count())
    }

    @Test fun atMostTenUploadAtOnce() = runTest {
        stored(25)
        val uploader = Uploader().also { it.gate = CompletableDeferred() }
        sync().setUploader(uploader); runCurrent()
        assertEquals(CallSummarySync.MAX_AT_ONCE, uploader.atOnce)
        uploader.gate?.complete(Unit); runCurrent()
        assertEquals(CallSummarySync.MAX_AT_ONCE, uploader.mostAtOnce)
        assertEquals(25, uploader.got.size)
        assertEquals(0, store.count())
    }

    @Test fun afterATryLaterNoNewUploadStartsAndOnlyThoseTriedUseATry() = runTest {
        stored(25)
        val uploader = Uploader { CallSummaryUpload.TRY_LATER }.also { it.gate = CompletableDeferred() }
        sync().setUploader(uploader); runCurrent()
        uploader.gate?.complete(Unit); runCurrent()
        // The ten that were on their way each used a try. The fifteen behind them were never started.
        assertEquals(CallSummarySync.MAX_AT_ONCE, uploader.got.size)
        assertEquals(List(10) { 1 } + List(15) { 0 }, tries())
    }

    @Test fun anUploaderThatThrowsCountsAsTryLater() = runTest {
        stored(1)
        val sync = sync()
        sync.setUploader(Uploader { error("no network") }); runCurrent()
        assertEquals(listOf(1), tries())
        val uploader = Uploader()
        sync.setUploader(uploader); runCurrent()
        assertEquals(listOf("summary-0"), uploader.got)
    }

    @Test fun noRunStartsDuringACallAndTheNextStartSendsThem() = runTest {
        stored(2)
        val sync = sync(); val uploader = Uploader()
        inCall = true
        sync.setUploader(uploader); runCurrent()
        assertTrue(uploader.got.isEmpty())
        inCall = false
        sync.start(); runCurrent()
        assertEquals(2, uploader.got.size)
    }

    @Test fun aSummaryAddedDuringARunIsSentByTheRunThatFollowsIt() = runTest {
        stored(1)
        val sync = sync(); val uploader = Uploader().also { it.gate = CompletableDeferred() }
        sync.setUploader(uploader); runCurrent()
        time++
        sync.add("late", "summary-late"); runCurrent()
        assertEquals(listOf("summary-0"), uploader.got)
        uploader.gate?.complete(Unit); runCurrent()
        assertEquals(listOf("summary-0", "summary-late"), uploader.got)
        assertEquals(0, store.count())
    }

    @Test fun withNoUploaderEverSetNothingIsKept() = runTest {
        val sync = sync()
        sync.add("call-1", "summary-1"); runCurrent()
        assertEquals(0, store.count())
    }

    @Test fun summariesAreKeptBeforeTheUploaderIsSetAgainInALaterRun() = runTest {
        val sync = sync()
        sync.keeping = true
        sync.add("call-1", "summary-1"); runCurrent()
        assertEquals(1, store.count())
        val uploader = Uploader()
        sync.setUploader(uploader); runCurrent()
        assertEquals(listOf("summary-1"), uploader.got)
    }

    @Test fun removingTheUploaderForgetsWhatIsStored() = runTest {
        stored(2)
        val sync = sync()
        sync.setUploader(null); runCurrent()
        assertEquals(0, store.count())
        sync.add("call-9", "summary-9"); runCurrent()
        assertEquals(0, store.count())
    }

    /** Runs [block] and returns the lost-summary reports it made. */
    private suspend fun reports(block: suspend () -> Unit): List<Map<String, String>> {
        val log = RecordingLogger().also { Log.setLogger(it) }
        try { block() } finally { Log.setLogger(null) }
        return log.entries.filter { it.extras["event"] == SummaryLosses.EVENT }.onEach { assertEquals(RecordingLogger.Level.NON_FATAL, it.level) }.map { it.extras }
    }

    @Test fun aLogoutSendsWhatWaitsAndReportsNothing() = runTest {
        stored(12)
        val sync = sync(); val uploader = Uploader()
        inCall = true
        sync.setUploader(uploader); runCurrent()
        val reports = reports { sync.logout() }
        // The call in progress doesn't hold a logout's try back.
        assertEquals(12, uploader.got.size)
        assertEquals(0, store.count())
        assertTrue(reports.isEmpty())
    }

    @Test fun aLogoutTriesEverySummaryOnceEvenAfterATryLaterThenRemovesThemAll() = runTest {
        stored(12)
        val sync = sync(); val uploader = Uploader { if (it == "summary-0") CallSummaryUpload.TRY_LATER else CallSummaryUpload.SENT }
        inCall = true
        sync.setUploader(uploader); runCurrent()
        inCall = false
        val reports = reports { sync.logout() }
        assertEquals(12, uploader.got.size)
        assertEquals(0, store.count())
        val report = reports.single()
        assertEquals("logout", report["reason"])
        assertEquals("1", report["count"])
    }

    @Test fun aTryThatWasCountedCanBeTakenBack() = runTest {
        stored(1)
        val waiting = store.waiting().single()
        store.startTry(waiting)
        assertEquals(listOf(1), tries())
        store.undoTry(waiting)
        assertEquals(listOf(0), tries())
        // A second one takes nothing more: the count is no longer the one that try wrote.
        store.startTry(waiting); store.startTry(store.waiting().single())
        store.undoTry(waiting)
        assertEquals(listOf(2), tries())
    }

    @Test fun aLogoutLeavesWhatASessionThatSignedInMeanwhileStored() = runTest {
        stored(2)
        val disconnectBegan = time
        time += 1_000
        store.save("call-next", "summary-next")
        val sync = sync(); val uploader = Uploader { CallSummaryUpload.TRY_LATER }
        inCall = true
        sync.setUploader(uploader); runCurrent()
        sync.logout(savedBy = disconnectBegan)
        assertEquals(listOf("summary-0", "summary-1"), uploader.got)
        assertEquals(1, store.count())
    }

    @Test fun aLogoutWaitsFiveSecondsForItsUploadsAndNoLonger() = runTest {
        stored(3)
        val sync = sync(); val uploader = Uploader().also { it.gate = CompletableDeferred() }
        inCall = true
        sync.setUploader(uploader); runCurrent()
        var reports = emptyList<Map<String, String>>()
        val logout = launch { reports = reports { sync.logout() } }
        advanceTimeBy(CallSummarySync.LOGOUT_MILLIS - 1); runCurrent()
        assertTrue(logout.isActive)
        assertEquals(3, store.count())
        advanceTimeBy(1); runCurrent()
        assertTrue(logout.isCompleted)
        assertEquals(0, store.count())
        assertEquals(mapOf("reason" to "logout", "count" to "3"), reports.single().filterKeys { it == "reason" || it == "count" })
    }

    @Test fun aLogoutWithNoUploaderRemovesWhatWaits() = runTest {
        stored(2)
        val sync = sync()
        sync.keeping = true
        val reports = reports { sync.logout() }
        assertEquals(0, store.count())
        assertEquals("2", reports.single()["count"])
    }

    @Test fun aLogoutTakesOverFromARunInProgress() = runTest {
        stored(2)
        val sync = sync(); val uploader = Uploader().also { it.gate = CompletableDeferred() }
        sync.setUploader(uploader); runCurrent()
        assertEquals(2, uploader.atOnce)
        val logout = launch { sync.logout() }; runCurrent()
        // The run's two uploads were stopped, and the logout started them again.
        assertEquals(4, uploader.got.size)
        uploader.gate?.complete(Unit); runCurrent()
        assertTrue(logout.isCompleted)
        assertEquals(0, store.count())
    }

    @Test fun aSummaryStoredDuringALogoutStays() = runTest {
        stored(1)
        val sync = sync(); val uploader = Uploader().also { it.gate = CompletableDeferred() }
        inCall = true
        sync.setUploader(uploader); runCurrent()
        inCall = false
        val logout = launch { sync.logout() }; runCurrent()
        time++
        sync.add("ended-by-logout", "summary-late"); runCurrent()
        uploader.gate?.complete(Unit); runCurrent()
        assertTrue(logout.isCompleted)
        assertEquals(1, store.count())
        assertEquals(listOf("summary-0"), uploader.got)
    }

    @Test fun aLogoutWhoseCallerWasCancelledStillRemovesWhatWaited() = runTest {
        stored(2)
        val sync = sync(); val uploader = Uploader().also { it.gate = CompletableDeferred() }
        inCall = true
        sync.setUploader(uploader); runCurrent()
        val logout = launch { sync.logout() }; runCurrent()
        assertEquals(2, uploader.atOnce)
        logout.cancel(); runCurrent()
        assertEquals(0, store.count())
        // The next run isn't held back.
        inCall = false
        time++
        sync.add("next", "summary-next"); runCurrent()
        assertEquals("summary-next", uploader.got.last())
    }

    @Test fun aNewUploaderGetsItsRunEvenWhenTheOldOneSaidTryLater() = runTest {
        stored(2)
        val sync = sync()
        val old = Uploader { CallSummaryUpload.TRY_LATER }.also { it.gate = CompletableDeferred() }
        sync.setUploader(old); runCurrent()
        val new = Uploader()
        sync.setUploader(new); runCurrent()
        old.gate?.complete(Unit); runCurrent()
        assertEquals(listOf("summary-0", "summary-1"), new.got)
        assertEquals(0, store.count())
    }

    @Test fun summariesTheBackendRefusedAreReportedOnceForTheRun() = runTest {
        stored(3)
        val sync = sync()
        val reports = reports { sync.setUploader(Uploader { CallSummaryUpload.GIVE_UP }); runCurrent() }
        val report = reports.single()
        assertEquals("gave_up", report["reason"])
        assertEquals("3", report["count"])
        assertEquals("1", report["most_tries"])
    }

    @Test fun summariesTheSweepDroppedAreReportedOnceForEachReason() = runTest {
        stored(2)
        time += CallSummaryStore.MAX_AGE_MILLIS + 1
        store.save("call-new", "summary-new")
        val sync = sync(); val uploader = Uploader { CallSummaryUpload.TRY_LATER }
        val reports = reports { sync.setUploader(uploader); runCurrent() }
        // Two were too old. The one that is tried again later is no loss.
        assertEquals(mapOf("reason" to "too_old", "count" to "2"), reports.single().filterKeys { it == "reason" || it == "count" })
        assertEquals(listOf("summary-new"), uploader.got)
    }
}
