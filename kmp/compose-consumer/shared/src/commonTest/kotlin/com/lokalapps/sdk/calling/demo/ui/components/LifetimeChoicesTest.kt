package com.lokalapps.sdk.calling.demo.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LifetimeChoicesTest {
    @Test fun oneMinuteIsAChoiceForFirstAndRenewedTokens() {
        assertEquals("1 min", TOKEN_LIFETIMES.first { it.first == 60 }.second)
        assertEquals("1 min", RENEWAL_LIFETIMES.first { it.first == 60 }.second)
        assertEquals(listOf(3600, 300, 120, 60), TOKEN_LIFETIMES.map { it.first })
        assertEquals(listOf(null, 60, 120, 300, 3600), RENEWAL_LIFETIMES.map { it.first })
    }

    @Test fun onlyALifetimeThatIsNoChoiceIsCustom() {
        assertFalse(isCustomLifetime(60, TOKEN_LIFETIMES))
        assertTrue(isCustomLifetime(180, TOKEN_LIFETIMES))
        // "As the first token" is a choice for renewals only.
        assertFalse(isCustomLifetime(null, RENEWAL_LIFETIMES))
        assertTrue(isCustomLifetime(null, TOKEN_LIFETIMES))
    }
}
