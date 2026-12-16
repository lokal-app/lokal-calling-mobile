package com.lokalapps.sdk.calling.demo.providers.agora

import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.providers.*
import com.lokalapps.sdk.calling.demo.providers.agora.AgoraDemoProvider.Companion.APP_ID
import com.lokalapps.sdk.calling.demo.providers.agora.AgoraDemoProvider.Companion.CHANNEL
import com.lokalapps.sdk.calling.demo.providers.agora.AgoraDemoProvider.Companion.RTC_TOKEN
import com.lokalapps.sdk.calling.demo.providers.agora.AgoraDemoProvider.Companion.RTM_TOKEN

import com.lokalapps.sdk.calling.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

/** Agora's backend, as the demo plays it: no user setup, and tokens signed here. */
class AgoraBackendTest {
    private var sequence = 0
    private val agora = AgoraDemoProvider(object : TokenSource {
        override val appId = "a".repeat(32)
        override fun issue(userId: String, channel: String, lifetimeSeconds: Int): IssuedToken {
            sequence++
            return IssuedToken("token-$sequence", 3600)
        }
    })
    private val backend = agora.backend
    private fun request(vararg scopes: String, userId: String = "1001", channel: String? = null) =
        CredentialRequest(CallingProvider.AGORA, buildJsonObject {
            put("user_id", agoraUserId(userId))
            putJsonArray("tokens") {
                scopes.forEach { scope -> addJsonObject { put("scope", scope); if (scope == "media") channel?.let { put("channel_name", it) } } }
            }
        })
    private suspend fun setup(channel: String = AgoraDemoProvider.DEFAULT_CHANNEL) =
        backend.issueCredentials(agora.newSetup("1001").with(CHANNEL, channel))

    @Test fun usersNeedNoSetupAndCallsNoRoom() = runTest {
        assertFalse(backend.capabilities.createsUsers)
        assertFalse(backend.capabilities.preparesCalls)
        assertTrue(backend.userReady("anyone"))
        val ready = setup()
        assertEquals(ready, backend.prepareCall(ready))
    }

    @Test fun eachConnectionAndRenewalReceivesNewCredentials() = runTest {
        val connected = setup()
        val fresh = backend.answer(request("signaling"), connected)
        assertEquals("token-1", connected[RTM_TOKEN])
        assertEquals("token-1", connected[RTC_TOKEN])
        assertEquals("a".repeat(32), connected[APP_ID])
        assertEquals("token-2", fresh[RTM_TOKEN])
        assertEquals("1001", fresh.userId)
        assertEquals("token-3", setup()[RTM_TOKEN])
    }

    @Test fun mediaCredentialsUseTheRequestedCallChannel() = runTest {
        val connected = setup(channel = "default-channel")
        val media = backend.answer(request("media", channel = "incoming-channel"), connected)
        assertEquals("incoming-channel", media[CHANNEL])
        assertFalse(agora.sameSettings(media, connected))
        val signaling = backend.answer(request("signaling"), connected)
        assertEquals("default-channel", signaling[CHANNEL])
        assertTrue(agora.sameSettings(signaling, connected))
    }

    @Test fun bothTokensAtOnceUseTheCallChannel() = runTest {
        val both = backend.answer(request("signaling", "media", channel = "incoming-channel"), setup())
        assertEquals("incoming-channel", both[CHANNEL])
        assertEquals(both[RTM_TOKEN], both[RTC_TOKEN])
    }

    @Test fun wrongUserMissingChannelUnknownScopeAndNoTokensAreRejected() = runTest {
        val connected = setup()
        assertFailsWith<IllegalArgumentException> { backend.answer(request("signaling", userId = "1002"), connected) }
        assertFailsWith<IllegalArgumentException> { backend.answer(request("media"), connected) }
        assertFailsWith<IllegalArgumentException> { backend.answer(request("unknown"), connected) }
        assertFailsWith<IllegalArgumentException> { backend.answer(request(), connected) }
    }

    @Test fun manualTokensArePreservedForConnectCallAndRenewal() = runTest {
        val manual = DemoSetup("1001", values = mapOf(APP_ID to "b".repeat(32), RTM_TOKEN to "manual-rtm", RTC_TOKEN to "manual-rtc",
            CHANNEL to "original"), manualCredentials = true)
        assertEquals(manual, backend.issueCredentials(manual))
        assertEquals(manual, backend.answer(request("signaling"), manual))
        assertEquals(manual.with(CHANNEL, "incoming"), backend.answer(request("media", channel = "incoming"), manual))
        assertEquals(0, sequence)
        assertFailsWith<IllegalArgumentException> { backend.answer(request("signaling", userId = "1002"), manual) }
    }

    @Test fun missingKeysFailWithTheirSetupMessage() = runTest {
        val missing = AgoraDemoProvider(LocalTokenSource("", "")).backend
        assertTrue(requireNotNull(missing.configurationError).contains("local.properties"))
        val error = assertFailsWith<IllegalArgumentException> { missing.issueCredentials(DemoSetup("1001", values = mapOf(CHANNEL to "c"))) }
        assertEquals(missing.configurationError, error.message)
    }
}
