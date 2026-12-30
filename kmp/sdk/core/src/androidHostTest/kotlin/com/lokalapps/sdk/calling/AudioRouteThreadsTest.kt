package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.runtime.RuntimeCall
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** An audio route picked on another thread. It needs a real second thread, so it runs on Android only. */
@OptIn(ExperimentalCoroutinesApi::class)
class AudioRouteThreadsTest : CallingRuntimeTestBase() {
    @Test fun aRoutePickedOnAnotherThreadIsShownOnTheSdksOwnThread() = runTest {
        val s = setup()
        val call = assertIs<RuntimeCall>(s.runtime.call(request())); runCurrent()
        s.provider.last().move(CallPhase.IN_CALL); runCurrent()
        val devices = listOf(AudioDevice(AudioRoute.EARPIECE), AudioDevice(AudioRoute.SPEAKER), AudioDevice(AudioRoute.BLUETOOTH, "Buds One"))
        val agreed = CountDownLatch(1)
        call.systemAudioChanged(AudioRoute.EARPIECE, devices) { agreed.countDown(); true }
        val picked = async(Dispatchers.Default) { call.audio.select(AudioRoute.SPEAKER) }
        // The system agreed on the other thread. This thread, the SDK's own, is kept busy, so the change must wait.
        assertTrue(agreed.await(5, TimeUnit.SECONDS))
        Thread.sleep(200)
        assertEquals(AudioRoute.EARPIECE, call.state.value.audioRoute)
        // Earbuds connect before it runs. Their report is newer, and stays.
        call.systemAudioChanged(AudioRoute.BLUETOOTH, devices) { true }
        assertIs<CommandResult.Accepted>(picked.await())
        assertEquals(AudioRoute.BLUETOOTH, call.state.value.audioRoute)
        assertIs<CommandResult.Accepted>(call.hangup()); runCurrent()
    }
}
