package com.lokalapps.sdk.calling.agora.common

import kotlin.test.*

class EngineReleaseTest {
    private val timers = mutableListOf<() -> Unit>()
    private val releases = EngineRelease(fallbackMillis = 5_000) { _, block -> timers += block }
    private val started = mutableListOf<String>()
    /** Two audio engines sharing the barrier, as an old and a new engine do after shutdown and reuse. */
    private val engine = "engine"
    private val newer = "newer engine"

    @Test fun startsAtOnceWhenNothingIsReleasing() {
        releases.whenReleased(engine) { started += "first" }
        assertEquals(listOf("first"), started)
    }

    @Test fun theNextEngineWaitsForTheRelease() {
        var done: (() -> Unit)? = null
        releases.release { done = it }
        releases.whenReleased(engine) { started += "next" }
        assertTrue(started.isEmpty())
        assertNotNull(done).invoke()
        assertEquals(listOf("next"), started)
    }

    @Test fun aStartWhoseCallEndedIsDropped() {
        var done: (() -> Unit)? = null
        releases.release { done = it }
        releases.whenReleased(engine) { started += "ended" }
        releases.cancelWaiting(engine)
        assertNotNull(done).invoke()
        assertTrue(started.isEmpty())
    }

    @Test fun onlyTheLatestWaitingStartRuns() {
        var done: (() -> Unit)? = null
        releases.release { done = it }
        releases.whenReleased(engine) { started += "older" }
        releases.whenReleased(engine) { started += "newer" }
        assertNotNull(done).invoke()
        assertEquals(listOf("newer"), started)
    }

    @Test fun withoutAReportTheNextEngineStartsAfterTheFallback() {
        var done: (() -> Unit)? = null
        releases.release { done = it }
        releases.whenReleased(engine) { started += "next" }
        timers.single().invoke()
        assertEquals(listOf("next"), started)
        // A late report changes nothing.
        assertNotNull(done).invoke()
        assertEquals(listOf("next"), started)
    }

    @Test fun anOldFallbackDoesNotEndANewerRelease() {
        var first: (() -> Unit)? = null
        releases.release { first = it }
        assertNotNull(first).invoke()
        releases.release { }
        releases.whenReleased(engine) { started += "next" }
        // The first release's fallback fires late.
        timers.first().invoke()
        assertTrue(started.isEmpty())
    }

    @Test fun aReleaseThatThrowsDoesNotBlockTheNextEngine() {
        assertFailsWith<IllegalStateException> { releases.release { error("native destroy failed") } }
        releases.whenReleased(engine) { started += "next" }
        assertEquals(listOf("next"), started)
    }

    // One barrier for the process: after shutdown and reuse, a new engine waits for the old one's release.

    @Test fun aNewerEngineWaitsForAnOlderEnginesRelease() {
        var done: (() -> Unit)? = null
        releases.release { done = it }
        releases.whenReleased(newer) { started += "newer" }
        assertTrue(started.isEmpty())
        assertNotNull(done).invoke()
        assertEquals(listOf("newer"), started)
    }

    @Test fun anOlderEngineCanNotDropANewerEnginesStart() {
        var done: (() -> Unit)? = null
        releases.release { done = it }
        releases.whenReleased(newer) { started += "newer" }
        // The old engine leaves again while being cleaned up.
        releases.cancelWaiting(engine)
        assertNotNull(done).invoke()
        assertEquals(listOf("newer"), started)
    }

    @Test fun theNextEngineWaitsForEveryReleaseInProgress() {
        var first: (() -> Unit)? = null
        var second: (() -> Unit)? = null
        releases.release { first = it }
        releases.release { second = it }
        releases.whenReleased(newer) { started += "newer" }
        assertNotNull(second).invoke()
        assertTrue(started.isEmpty())
        assertNotNull(first).invoke()
        assertEquals(listOf("newer"), started)
    }

    @Test fun eachReleaseHasItsOwnFallback() {
        releases.release { }
        releases.release { }
        releases.whenReleased(newer) { started += "newer" }
        timers[0].invoke()
        assertTrue(started.isEmpty())
        timers[1].invoke()
        assertEquals(listOf("newer"), started)
    }
}
