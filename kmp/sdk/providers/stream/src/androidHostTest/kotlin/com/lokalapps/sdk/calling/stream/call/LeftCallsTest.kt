package com.lokalapps.sdk.calling.stream.call

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LeftCallsTest {
    @Test fun aLogoutLongAfterTheLeaveStillGetsTheCallToClose() {
        val calls = LeftCalls<String> { 0 }
        calls.ending("a")
        assertTrue(calls.leaveNow("a"))
        // No timer forgets it: the logout closes it whenever it comes.
        assertEquals(listOf("a" to true), calls.takeAll())
    }

    @Test fun aLogoutBeforeTheLeaveGetsTheCallToLeaveAndClose() {
        val calls = LeftCalls<String> { 0 }
        calls.ending("a")
        assertEquals(listOf("a" to false), calls.takeAll())
        // The ending that was on its way finds the call gone, and doesn't leave it again.
        assertFalse(calls.leaveNow("a"))
    }

    @Test fun aCallIsLeftOnlyOnce() {
        val calls = LeftCalls<String> { 0 }
        calls.ending("a")
        assertTrue(calls.leaveNow("a"))
        assertFalse(calls.leaveNow("a"))
        calls.ending("a")
        assertFalse(calls.leaveNow("a"))
    }

    @Test fun aSecondLogoutHasNothingToClose() {
        val calls = LeftCalls<String> { 0 }
        calls.ending("a")
        calls.takeAll()
        assertEquals(emptyList(), calls.takeAll())
    }

    @Test fun aCallIsForgottenOnlyLongAfterItsLeaveAndNeverWhileStillEnding() {
        var time = 0L
        val calls = LeftCalls<String>(keptMillis = 100) { time }
        // Many calls in a short time all stay: Stream may still be closing any of them.
        listOf("a", "b", "c", "d", "e", "f").forEach { calls.ending(it); calls.leaveNow(it); time += 10 }
        calls.ending("g")
        assertEquals(7, calls.takeAll().size)
        calls.ending("h"); calls.leaveNow("h")
        calls.ending("i")
        time = 500
        calls.ending("j")
        // "h" left long ago. "i" never left, so it stays however old it is.
        assertEquals(listOf("i" to false, "j" to false), calls.takeAll())
    }
}
