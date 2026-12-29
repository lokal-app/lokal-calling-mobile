package com.lokalapps.sdk.calling.internal.summaries

import com.lokalapps.sdk.calling.internal.summaries.CallSummaryStore.DropReason
import com.lokalapps.sdk.calling.internal.summaries.CallSummaryStore.Dropped
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CallSummaryStoreTest {
    /** Memory files that give way to other coroutines at each step, and fail when told to. */
    private class TestFiles : SummaryFiles {
        private val inner = MemorySummaryFiles()
        var failWrite: (String) -> Boolean = { false }
        var failDelete: (String) -> Boolean = { false }
        var unavailable = false

        override suspend fun read(name: String): String? { yield(); if (unavailable) throw SummaryFilesUnavailable(); return inner.read(name) }
        override suspend fun write(name: String, text: String): Boolean { yield(); return !failWrite(name) && inner.write(name, text) }
        override suspend fun delete(name: String): Boolean { yield(); return !failDelete(name) && inner.delete(name) }
        override suspend fun names(): Set<String> { yield(); return inner.names() }
        override suspend fun clear(): Boolean { yield(); return inner.clear() }
    }

    private val files = TestFiles()
    private val dropped = mutableListOf<Dropped>()
    private var time = START
    private var store = newStore()

    private fun newStore() = CallSummaryStore(files, { time }, { dropped += it })

    private fun header(tries: Int, format: Int = CallSummaryStore.FORMAT) = """{"format":$format,"tries":$tries}"""

    /** Puts a stored call straight into the folder. */
    private suspend fun put(base: String, headerText: String? = header(0), summary: String? = "{}") {
        if (summary != null) files.write("$base.json", summary)
        if (headerText != null) files.write("$base.head", headerText)
    }

    @Test
    fun aSavedSummaryWaitsWithNoTries() = runTest {
        assertTrue(store.save("call-1", """{"call_id":"call-1"}"""))

        val waiting = store.waiting().single()
        assertEquals("$START-call-1", waiting.base)
        assertEquals(START, waiting.savedAt)
        assertEquals(0, waiting.tries)
        assertEquals(setOf("$START-call-1.json", "$START-call-1.head"), files.names())
        assertEquals("""{"format":1,"tries":0}""", files.read("$START-call-1.head"))
        assertEquals("""{"call_id":"call-1"}""", files.read("$START-call-1.json"))
        assertEquals(1, store.count())
        assertTrue(dropped.isEmpty())
    }

    @Test
    fun fileNamesAreSafeForAnyCallId() = runTest {
        val long = "x".repeat(200)
        val ids = listOf("call_1.a-b", "a/b", "a/c", long, long + "y", "", "h-0123456789abcdef")
        ids.forEach { assertTrue(store.save(it, "{}")) }

        val names = files.names()
        assertEquals(ids.size * 2, names.size)
        names.forEach { name ->
            assertTrue(isSafeFileName(name), name)
            assertNotNull(parseSummaryFileName(name), name)
        }
        assertEquals("call_1.a-b", callKey("call_1.a-b"))
        assertEquals("x".repeat(64), callKey("x".repeat(64)))
        assertEquals(18, callKey("x".repeat(65)).length)
        assertEquals("h-e620c3190468cf61", callKey("a/b"))
        assertNotEquals(callKey("a/b"), callKey("a/c"))
        assertNotEquals(callKey(long), callKey(long + "y"))
        assertEquals(ids.size, ids.map(::callKey).toSet().size)
    }

    @Test
    fun aNameIsSplitAtItsFirstHyphen() {
        val name = assertNotNull(parseSummaryFileName("12-a-b.json.head"))
        assertEquals("12-a-b.json", name.base)
        assertEquals(12, name.savedAt)
        assertEquals("a-b.json", name.callKey)
        assertTrue(name.isHeader)
        listOf("12-a.txt", "x12-a.json", "-5-a.json", "12.json", "12-.json", "a.json", "99999999999999999999-a.json", "12-a b.json").forEach {
            assertNull(parseSummaryFileName(it), it)
        }
    }

    @Test
    fun theOldestComesFirst() = runTest {
        time = START + 2; store.save("b", "{}")
        time = START + 1; store.save("c", "{}")
        time = START + 2; store.save("a", "{}")

        assertEquals(listOf("${START + 1}-c", "${START + 2}-a", "${START + 2}-b"), store.waiting().map { it.base })
    }

    @Test
    fun aSummaryOlderThanSevenDaysGoes() = runTest {
        store.save("old", "{}")
        time = START + 10_000
        store.save("future", "{}")
        time = START + CallSummaryStore.MAX_AGE_MILLIS

        assertEquals(listOf("$START-old", "${START + 10_000}-future"), store.waiting().map { it.base })
        assertTrue(dropped.isEmpty())

        time += 1
        assertEquals(listOf("${START + 10_000}-future"), store.waiting().map { it.base })
        assertEquals(listOf(Dropped(DropReason.TOO_OLD, "$START-old", 0, CallSummaryStore.MAX_AGE_MILLIS + 1)), dropped)
        assertEquals(setOf("${START + 10_000}-future.json", "${START + 10_000}-future.head"), files.names())
    }

    @Test
    fun aSummarySavedInTheFutureStays() = runTest {
        put("${START + 100 * CallSummaryStore.MAX_AGE_MILLIS}-later")

        assertEquals(1, store.waiting().size)
        assertTrue(dropped.isEmpty())
    }

    @Test
    fun aSummaryTriedTooOftenGoes() = runTest {
        put("$START-one-left", header(CallSummaryStore.MAX_TRIES - 1))
        put("$START-used-up", header(CallSummaryStore.MAX_TRIES))
        time = START + 5

        assertEquals(listOf("$START-one-left"), store.waiting().map { it.base })
        assertEquals(listOf(Dropped(DropReason.TOO_MANY_TRIES, "$START-used-up", CallSummaryStore.MAX_TRIES, 5)), dropped)
        assertEquals(setOf("$START-one-left.json", "$START-one-left.head"), files.names())
    }

    @Test
    fun aSaveOverTheCapDropsTheOldest() = runTest {
        repeat(CallSummaryStore.MAX_STORED) { index ->
            time = START + index
            assertTrue(store.save("call-$index", "{}"))
        }
        assertTrue(dropped.isEmpty())
        time = START + CallSummaryStore.MAX_STORED
        assertTrue(store.save("call-last", "{}"))

        assertEquals(listOf(Dropped(DropReason.OVER_CAP, "$START-call-0", null, CallSummaryStore.MAX_STORED.toLong())), dropped)
        assertEquals(CallSummaryStore.MAX_STORED, store.count())
        val waiting = store.waiting()
        assertEquals("${START + 1}-call-1", waiting.first().base)
        assertEquals("$time-call-last", waiting.last().base)
    }

    @Test
    fun aSaveOlderThanAFullStoreIsNotKept() = runTest {
        repeat(CallSummaryStore.MAX_STORED) { index -> put("${START + index}-call-$index") }
        time = START - 1

        assertFalse(store.save("early", "{}"))
        assertEquals(listOf(DropReason.OVER_CAP), dropped.map { it.reason })
        assertEquals(CallSummaryStore.MAX_STORED, store.count())
    }

    @Test
    fun theSweepDropsTheOldestOverTheCap() = runTest {
        repeat(CallSummaryStore.MAX_STORED + 2) { index -> put("${START + index}-call-$index", header(index % 3)) }
        time = START + 100

        val waiting = store.waiting()
        assertEquals(CallSummaryStore.MAX_STORED, waiting.size)
        assertEquals("${START + 2}-call-2", waiting.first().base)
        assertEquals(
            listOf(Dropped(DropReason.OVER_CAP, "$START-call-0", 0, 100), Dropped(DropReason.OVER_CAP, "${START + 1}-call-1", 1, 99)),
            dropped,
        )
        assertEquals(CallSummaryStore.MAX_STORED * 2, files.names().size)
    }

    @Test
    fun eachKindOfBrokenFileIsDeletedAndReportedOnce() = runTest {
        files.write("notes.txt", "x")
        files.write("abc-call.json", "{}")
        put("$START-no-header", headerText = null)
        put("$START-no-summary", summary = null)
        put("$START-bad-json", "{not json")
        put("$START-not-object", "[1]")
        put("$START-no-format", """{"tries":0}""")
        put("$START-no-tries", """{"format":1}""")
        put("$START-new-format", header(0, format = 2))
        put("$START-good", """{"format":1,"tries":3,"later_key":true}""")

        assertEquals(listOf("$START-good"), store.waiting().map { it.base })
        assertEquals(3, store.waiting().single().tries)
        assertTrue(dropped.all { it.reason == DropReason.BROKEN })
        assertEquals(
            listOf(
                "$START-bad-json", "$START-new-format", "$START-no-format", "$START-no-header", "$START-no-summary", "$START-no-tries",
                "$START-not-object", "abc-call.json", "notes.txt",
            ),
            dropped.map { it.name }.sorted(),
        )
        assertEquals(setOf("$START-good.json", "$START-good.head"), files.names())
    }

    @Test
    fun aBrokenFileThatCantBeDeletedIsMetAgain() = runTest {
        files.write("notes.txt", "x")
        files.failDelete = { true }
        assertTrue(store.waiting().isEmpty())
        assertTrue(store.waiting().isEmpty())
        files.failDelete = { false }
        assertTrue(store.waiting().isEmpty())
        assertTrue(store.waiting().isEmpty())

        assertEquals(3, dropped.size)
        assertTrue(files.names().isEmpty())
    }

    @Test
    fun brokenComesBeforeOldAndOldBeforeTries() = runTest {
        put("$START-broken", "{not json")
        put("$START-tried", header(CallSummaryStore.MAX_TRIES))
        time = START + CallSummaryStore.MAX_AGE_MILLIS + 1

        assertTrue(store.waiting().isEmpty())
        assertEquals(
            listOf(
                Dropped(DropReason.BROKEN, "$START-broken", null, CallSummaryStore.MAX_AGE_MILLIS + 1),
                Dropped(DropReason.TOO_OLD, "$START-tried", CallSummaryStore.MAX_TRIES, CallSummaryStore.MAX_AGE_MILLIS + 1),
            ),
            dropped,
        )
        assertTrue(files.names().isEmpty())
    }

    @Test
    fun aTryIsCountedAcrossARestart() = runTest {
        store.save("call-1", """{"n":1}""")

        assertEquals("""{"n":1}""", store.startTry(store.waiting().single()))
        store = newStore()
        val waiting = store.waiting().single()
        assertEquals(1, waiting.tries)
        assertEquals("""{"n":1}""", store.startTry(waiting))
        assertEquals("""{"format":1,"tries":2}""", files.read("$START-call-1.head"))
        assertEquals("""{"n":1}""", files.read("$START-call-1.json"))
        assertEquals(2, newStore().waiting().single().tries)
    }

    @Test
    fun theLastTryUsesASummaryUp() = runTest {
        store.save("call-1", "{}")
        repeat(CallSummaryStore.MAX_TRIES) { assertNotNull(store.startTry(store.waiting().single())) }

        assertTrue(store.waiting().isEmpty())
        assertEquals(listOf(DropReason.TOO_MANY_TRIES), dropped.map { it.reason })
    }

    @Test
    fun aTryThatCantBeCountedIsStillMade() = runTest {
        store.save("call-1", """{"n":1}""")
        val waiting = store.waiting().single()
        files.failWrite = { it.endsWith(".head") }

        assertEquals("""{"n":1}""", store.startTry(waiting))
        assertEquals(0, store.waiting().single().tries)
        assertTrue(dropped.isEmpty())
    }

    @Test
    fun aTryOfAnUnreadableSummaryDropsIt() = runTest {
        store.save("call-1", "{}")
        val waiting = store.waiting().single()
        files.delete("$START-call-1.json")
        time = START + 7

        assertNull(store.startTry(waiting))
        // No try was made, so none is counted.
        assertEquals(listOf(Dropped(DropReason.BROKEN, "$START-call-1", 0, 7)), dropped)
        assertTrue(files.names().isEmpty())
    }

    @Test
    fun aTryOfARemovedSummaryReportsNothing() = runTest {
        store.save("call-1", "{}")
        val waiting = store.waiting().single()
        assertTrue(store.remove(waiting))

        assertNull(store.startTry(waiting))
        assertTrue(dropped.isEmpty())
        assertTrue(files.names().isEmpty())
    }

    @Test
    fun aFailedSummaryWriteSavesNothing() = runTest {
        files.failWrite = { it.endsWith(".json") }

        assertFalse(store.save("call-1", "{}"))
        assertEquals(listOf(Dropped(DropReason.NOT_SAVED, "$START-call-1")), dropped)
        assertTrue(files.names().isEmpty())
    }

    @Test
    fun aFailedHeaderWriteDeletesTheSummary() = runTest {
        files.failWrite = { it.endsWith(".head") }

        assertFalse(store.save("call-1", "{}"))
        assertEquals(listOf(Dropped(DropReason.NOT_SAVED, "$START-call-1")), dropped)
        assertTrue(files.names().isEmpty())
        assertEquals(0, store.count())
    }

    @Test
    fun removeDeletesBothFilesAndReportsNothing() = runTest {
        store.save("call-1", "{}")
        store.save("call-2", "{}")
        val first = store.waiting().first()

        files.failDelete = { it.endsWith(".json") }
        assertFalse(store.remove(first))
        files.failDelete = { false }
        assertTrue(store.remove(first))
        assertTrue(dropped.isEmpty())
        assertEquals(setOf("$START-call-2.json", "$START-call-2.head"), files.names())
    }

    @Test
    fun clearRemovesEverything() = runTest {
        store.save("call-1", "{}")
        store.save("a/b", "{}")
        files.write("notes.txt", "x")

        assertTrue(store.clear())
        assertTrue(files.names().isEmpty())
        assertTrue(store.waiting().isEmpty())
        assertTrue(dropped.isEmpty())
    }

    @Test
    fun aSecondSaveOfACallReplacesTheFirst() = runTest {
        store.save("call-1", """{"n":1}""")
        store.startTry(store.waiting().single())
        time = START + 50
        assertTrue(store.save("call-1", """{"n":2}"""))

        val waiting = store.waiting().single()
        assertEquals("${START + 50}-call-1", waiting.base)
        assertEquals(0, waiting.tries)
        assertEquals("""{"n":2}""", store.startTry(waiting))
        assertEquals(2, files.names().size)
        assertTrue(dropped.isEmpty())
    }

    @Test
    fun savesAndASweepAtOnceLoseNothing() = runTest {
        store.save("call-0", "{}")
        var swept = emptyList<CallSummaryStore.Waiting>()

        joinAll(
            launch { assertTrue(store.save("call-1", """{"n":1}""")) },
            launch { swept = store.waiting() },
            launch { assertTrue(store.save("call-2", """{"n":2}""")) },
        )

        assertTrue(swept.size in 1..3)
        assertEquals(listOf("$START-call-0", "$START-call-1", "$START-call-2"), store.waiting().map { it.base })
        assertTrue(dropped.isEmpty())
    }

    private companion object {
        const val START = 1_700_000_000_000L
    }

    @Test fun storageThatCanNotBeReadNowDropsNothingAndUploadsNothing() = runTest {
        store.save("one", "{}")
        files.unavailable = true
        assertTrue(store.waiting().isEmpty())
        assertTrue(dropped.isEmpty())
        files.unavailable = false
        val waiting = store.waiting().single()
        files.unavailable = true
        assertNull(store.startTry(waiting))
        assertTrue(dropped.isEmpty())
        files.unavailable = false
        // The try that couldn't be made wasn't counted.
        assertEquals(0, store.waiting().single().tries)
        assertEquals("{}", store.startTry(waiting))
        assertEquals(1, store.waiting().single().tries)
    }
}
