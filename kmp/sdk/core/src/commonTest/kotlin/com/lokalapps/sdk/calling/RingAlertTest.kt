package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.summaries.MemorySummaryFiles
import com.lokalapps.sdk.calling.internal.ringing.*
import com.lokalapps.sdk.calling.internal.runtime.*

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** The Android incoming-call alert: shown while a call rings and the app isn't on screen. And the full-screen permission. */
@OptIn(ExperimentalCoroutinesApi::class)
class RingAlertTest {
    private val ringing = CallState(CallStatus.Ongoing(CallPhase.INCOMING))

    @Test fun showsWhileRingingInTheBackgroundAndHidesWhenTheAppComesToTheFront() = runTest {
        val state = MutableStateFlow(ringing)
        val inFront = MutableStateFlow(false)
        val shown = mutableListOf<Boolean>()
        backgroundScope.launch { ringAlert(state, inFront).collect { shown += it } }; runCurrent()
        inFront.value = true; runCurrent()
        inFront.value = false; runCurrent()
        assertEquals(listOf(true, false, true), shown)
    }

    @Test fun stopsWatchingTheAppOnceTheCallStopsRinging() = runTest {
        val state = MutableStateFlow(ringing)
        val inFront = MutableStateFlow(false)
        val shown = mutableListOf<Boolean>()
        val job = backgroundScope.launch { ringAlert(state, inFront).collect { shown += it } }; runCurrent()
        state.value = CallState(CallStatus.Ended(CallEndReason.CANCELLED)); runCurrent()
        assertEquals(listOf(true, false), shown)
        // Nothing stays behind for a call that has stopped ringing.
        assertTrue(job.isCompleted)
        assertEquals(0, inFront.subscriptionCount.value)
        inFront.value = true; inFront.value = false; runCurrent()
        assertEquals(listOf(true, false), shown)
    }

    @Test fun anAnsweredCallHidesTheAlertAndStops() = runTest {
        val state = MutableStateFlow(ringing)
        val inFront = MutableStateFlow(false)
        val shown = mutableListOf<Boolean>()
        val job = backgroundScope.launch { ringAlert(state, inFront).collect { shown += it } }; runCurrent()
        state.value = CallState(CallStatus.Ongoing(CallPhase.CONNECTING)); runCurrent()
        assertEquals(listOf(true, false), shown)
        assertTrue(job.isCompleted)
    }

    @Test fun canRingInBackgroundIsReadFreshEachTime() = runTest {
        var on = true
        val runtime = CallingRuntime(backgroundScope, MemorySummaryFiles(), FakeMicrophone(), backgroundRinging = { on })
        assertTrue(runtime.canRingInBackground)
        // The user turns notifications off in the settings.
        on = false
        assertFalse(runtime.canRingInBackground)
    }
}
