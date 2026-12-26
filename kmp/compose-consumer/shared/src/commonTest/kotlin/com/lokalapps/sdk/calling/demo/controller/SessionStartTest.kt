package com.lokalapps.sdk.calling.demo.controller

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SessionStartTest {
    @Test fun aCallFromBeforeTheLastConnectOrDisconnectIsNotThisSessions() {
        var now = 1_000L
        val session = SessionStart { now }
        // Nothing connected yet: every call counts.
        assertTrue(session.has(500))
        now = 5_000; session.restart()
        // It began before the disconnect, and its summary comes after it.
        assertFalse(session.has(3_000))
        assertFalse(session.has(5_000))
        assertTrue(session.has(5_001))
        now = 9_000; session.restart()
        assertFalse(session.has(5_001))
    }
}
