package com.lokalapps.sdk.calling.demo.presentation

import kotlin.test.Test
import kotlin.test.assertEquals

class FailureTextTest {
    @Test fun aFailureShowsWhatFailedAndTheErrorsMessage() {
        assertEquals("call() failed: No provider is connected.", failureText("call()", IllegalStateException("No provider is connected.")))
    }

    @Test fun aFailureWithNoMessageSaysWhereToLook() {
        val expected = "connect() failed with no message. The log has the details."
        assertEquals(expected, failureText("connect()", IllegalStateException()))
        assertEquals(expected, failureText("connect()", IllegalStateException("  ")))
    }

    @Test fun aFailureNeverShowsTheErrorsClassName() {
        class MadeUpError : Exception("It broke.")
        assertEquals("hold() failed: It broke.", failureText("hold()", MadeUpError()))
    }
}
