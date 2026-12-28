package com.lokalapps.sdk.calling.demo.controller

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RequestCountsTest {
    @Test fun nothingIsCountedAtFirst() {
        assertEquals("0 requests; 0 connect requests.", RequestCounts().text)
        assertNull(RequestCounts().lastCredentialRequest)
    }

    @Test fun eachRequestIsCountedOnItsOwn() {
        val counts = RequestCounts().connectRequested().credentialRequested("""{"scope":"login"}""")
        assertEquals("1 requests; 1 connect requests.", counts.text)
        assertEquals(RequestCounts(credential = 1, connect = 1, lastCredentialRequest = """{"scope":"login"}"""), counts)
    }

    @Test fun theLastTokenRequestIsKeptThroughConnectRequests() {
        val counts = RequestCounts().credentialRequested("first").credentialRequested("second").connectRequested().connectRequested()
        assertEquals("2 requests; 2 connect requests.", counts.text)
        assertEquals("second", counts.lastCredentialRequest)
    }
}
