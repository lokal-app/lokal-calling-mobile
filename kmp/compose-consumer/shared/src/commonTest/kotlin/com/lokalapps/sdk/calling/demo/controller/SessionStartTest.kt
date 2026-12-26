package com.lokalapps.sdk.calling.demo.controller

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SessionStartTest {
    @Test fun aCallSeenBeforeTheLastConnectOrDisconnectIsNotThisSessions() {
        val session = SessionStart()
        session.saw("first")
        // Still this session's: its summary shows.
        assertTrue(session.has("first"))
        session.restart()
        // The disconnect ended it, and its summary comes after.
        assertFalse(session.has("first"))
        // A late event of the same call changes nothing.
        session.saw("first")
        session.restart()
        assertFalse(session.has("first"))
        session.saw("next")
        assertTrue(session.has("next"))
    }

    @Test fun theRuleDoesNotGoByThePhonesClock() {
        // No time goes in, so a clock set back during a call can't make an old call look new.
        val session = SessionStart()
        session.saw("started-before-the-clock-went-back")
        session.restart()
        assertFalse(session.has("started-before-the-clock-went-back"))
    }
}
