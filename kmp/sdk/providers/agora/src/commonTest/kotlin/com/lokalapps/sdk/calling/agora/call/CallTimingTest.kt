package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.*
import kotlin.test.*
import kotlinx.coroutines.test.*

class CallTimingTest {
    private class FakeClock(var elapsed: Long = 0) : CallClock {
        override fun wallMillis() = 1_000L
        override fun elapsedMillis() = elapsed
    }
    private val clock = FakeClock()
    private val timing = CallTiming(clock)

    @Test fun durationIsZeroUntilTheCallConnects() {
        clock.elapsed = 50_000
        assertFalse(timing.connected)
        assertEquals(0, timing.durationSeconds())
    }

    @Test fun durationCountsWholeSecondsFromConnecting() {
        clock.elapsed = 10_000
        timing.markConnected()
        assertTrue(timing.connected)
        clock.elapsed = 15_999
        assertEquals(5, timing.durationSeconds())
    }

    @Test fun durationStopsWhileThePeerIsGoneAndCountsTheGapOnceTheyRejoin() {
        timing.markConnected()
        clock.elapsed = 5_000
        timing.markPeerLeft()
        assertTrue(timing.peerHasLeft)
        clock.elapsed = 9_000
        assertEquals(5, timing.durationSeconds())
        timing.peerRejoined()
        assertFalse(timing.peerHasLeft)
        assertEquals(9, timing.durationSeconds())
    }

    @Test fun recoveryIsMeasuredFromTheDropIncludingTimeAlreadyWaited() {
        clock.elapsed = 30_000
        timing.startRecovery(alreadyWaited = 10_000)
        assertTrue(timing.recovering)
        clock.elapsed = 35_000
        assertEquals(15_000, timing.recoveryMillis())
        timing.recovered()
        assertFalse(timing.recovering)
    }

    @Test fun durationIsNeverNegative() {
        clock.elapsed = 10_000
        timing.markConnected()
        clock.elapsed = 9_000
        assertEquals(0, timing.durationSeconds())
    }

    @Test fun resetForgetsTheConnectionThePeerLeavingAndRecovery() {
        timing.markConnected(); timing.markPeerLeft(); timing.startRecovery(alreadyWaited = 0)
        timing.reset()
        assertFalse(timing.connected); assertFalse(timing.peerHasLeft); assertFalse(timing.recovering)
        assertEquals(0, timing.durationSeconds())
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CallTimersTest {
    @Test fun alreadyQueuedConnectionTimeoutIsInvalidAfterCancellation() = runTest {
        var notification: Triple<TimerKind, String?, Long>? = null
        val timers = CallTimers(backgroundScope) { kind, id, version -> notification = Triple(kind,id,version) }
        timers.start(TimerKind.CONNECTION,10)
        advanceTimeBy(11); runCurrent()
        val queued = assertNotNull(notification)
        assertTrue(timers.isCurrent(queued.first,queued.third))
        timers.cancelAll(); timers.start(TimerKind.CONNECTION,10)
        assertFalse(timers.isCurrent(queued.first,queued.third))
    }
}
