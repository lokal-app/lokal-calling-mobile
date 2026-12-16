package com.lokalapps.sdk.calling

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** The phone's audio is logged while a call goes on, and no longer once it ends. */
@OptIn(ExperimentalCoroutinesApi::class)
class AudioLogTest : CallingRuntimeTestBase() {
    @Test fun theAudioIsLoggedUntilTheCallEnds() = runTest {
        val s = setup(); runCurrent()
        assertNotNull(s.provider.invite()); runCurrent()
        val call = assertNotNull(s.runtime.currentCall.value)
        assertEquals(listOf("follow ${call.callId}"), s.audioLog.log)

        assertIs<CommandResult.Accepted>(call.accept()); runCurrent()
        assertIs<CommandResult.Accepted>(call.hangup()); runCurrent()
        assertEquals(listOf("follow ${call.callId}", "stop ${call.callId}"), s.audioLog.log)
    }
}
