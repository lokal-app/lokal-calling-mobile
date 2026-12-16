package com.lokalapps.sdk.calling.demo.providers.agora

import com.lokalapps.sdk.calling.demo.backend.*
import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.providers.agora.StrictAgoraProvider.Companion.ROOM
import com.lokalapps.sdk.calling.demo.providers.agora.StrictAgoraProvider.Companion.ROOM_TOKEN
import com.lokalapps.sdk.calling.demo.providers.agora.StrictAgoraProvider.Companion.SESSION_TOKEN

import com.lokalapps.sdk.calling.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

/** The strict backend: users must be created, each call gets a room, and each job can be switched to fail. */
class StrictBackendTest {
    private val issued = mutableListOf<String>()
    private val backend = StrictBackend(object : TokenSource {
        override val appId = "a".repeat(32)
        override fun issue(userId: String, channel: String, lifetimeSeconds: Int): IssuedToken {
            issued += channel
            return IssuedToken("$userId@$channel", 3600)
        }
    }, jobMillis = 0)
    private val user = DemoUser("1001", "User A")

    @Test fun itNeedsUsersCreatedAndRoomsMade() {
        assertTrue(backend.capabilities.createsUsers)
        assertTrue(backend.capabilities.preparesCalls)
        assertFalse(backend.capabilities.manualCredentials)
        assertFalse(backend.capabilities.tokenLifetime)
    }

    @Test fun aTokenNeedsTheUserCreatedFirst() = runTest {
        assertFalse(backend.userReady("1001"))
        val refused = assertFailsWith<BackendException> { backend.issueCredentials(DemoSetup("1001")) }
        assertEquals("1001 doesn't exist on this backend. Create them first.", refused.message)
        backend.createUser(user)
        assertTrue(backend.userReady("1001"))
        assertEquals("1001@strict-lobby", backend.issueCredentials(DemoSetup("1001"))[SESSION_TOKEN])
    }

    @Test fun eachCallGetsItsOwnRoomAndTheCalleeATokenForIt() = runTest {
        backend.createUser(user)
        val first = backend.prepareCall(DemoSetup("1001"))
        val second = backend.prepareCall(DemoSetup("1001"))
        assertTrue(first[ROOM].startsWith("room-"))
        assertNotEquals(first[ROOM], second[ROOM])
        assertEquals("1001@${first[ROOM]}", first[ROOM_TOKEN])
        val media = CredentialRequest(CallingProvider.AGORA, buildJsonObject { put("user_id", 1001); putJsonArray("tokens") { addJsonObject { put("scope", "media"); put("channel_name", first[ROOM]) } } })
        assertEquals("1001@${first[ROOM]}", backend.answer(media, DemoSetup("1001"))[SESSION_TOKEN])
    }

    @Test fun eachSwitchMakesItsJobFailUntilTurnedOff() = runTest {
        assertEquals(listOf("fail-users", "fail-tokens", "fail-rooms"), backend.switches.value.map { it.key })
        backend.setSwitch("fail-users", true)
        assertFailsWith<BackendException> { backend.createUser(user) }
        backend.setSwitch("fail-users", false)
        backend.createUser(user)
        backend.setSwitch("fail-tokens", true)
        assertFailsWith<BackendException> { backend.issueCredentials(DemoSetup("1001")) }
        backend.setSwitch("fail-rooms", true)
        assertFailsWith<BackendException> { backend.prepareCall(DemoSetup("1001")) }
        assertTrue(backend.switches.value.first { it.key == "fail-rooms" }.on)
    }
}
