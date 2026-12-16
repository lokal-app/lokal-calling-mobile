package com.lokalapps.sdk.calling.demo.providers.agora

import kotlin.test.*

class LocalTokenSourceTest {
    @Test fun combinedTokenMatchesOfficialAgoraBuilder() {
        // Fixed non-secret inputs verified with Agora's official Python AccessToken2 builder.
        val source = LocalTokenSource("a".repeat(32), "b".repeat(32), nowSeconds = { 1_700_000_000 }, salt = { 12345 })
        val issued = source.issue("1001")
        assertEquals(1_700_003_600, issued.expiresAt)
        assertEquals(issued.token, issued.token)
        assertEquals("007eJxTYLgx/fdbt/Ol4WIXFgUx+z+3i+7KPBitU3zCYEL8MdOpzHsVGBIJAIaPwakCfAwMlgYMDEwMjGAM4jOBSV6G5NwC3cTSlMx83YL8ZBYGQwMDQ5ASiCIIHwCgmSVH", issued.token)
    }

    @Test fun eachUserAndIssueTimeGetsItsOwnToken() {
        var now = 1_700_000_000L
        val source = LocalTokenSource("a".repeat(32), "b".repeat(32), nowSeconds = { now }, salt = { 12345 })
        val first = source.issue("1001")
        assertNotEquals(first.token, source.issue("1001", "other-channel").token)
        assertNotEquals(first.token, source.issue("1002").token)
        now += 3600
        assertNotEquals(first.token, source.issue("1001").token)
    }

    @Test fun invalidConfigurationAndBlankUsersCannotIssueTokens() {
        val missing = LocalTokenSource("", "")
        assertTrue(requireNotNull(missing.configurationError).contains("local.properties"))
        assertFailsWith<IllegalArgumentException> { missing.issue("1001") }
        val configured = LocalTokenSource("a".repeat(32), "b".repeat(32))
        assertNull(configured.configurationError)
        assertFailsWith<IllegalArgumentException> { configured.issue(" ") }
        // Any other ID works: Agora needs no setup for a user.
        assertTrue(configured.issue("9999").token.isNotEmpty())
        assertFailsWith<IllegalArgumentException> { LocalTokenSource("a".repeat(32), "b".repeat(32), ttlSeconds = 59) }
    }
}
