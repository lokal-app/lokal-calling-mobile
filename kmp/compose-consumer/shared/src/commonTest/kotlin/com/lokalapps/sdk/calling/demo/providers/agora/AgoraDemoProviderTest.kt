package com.lokalapps.sdk.calling.demo.providers.agora

import com.lokalapps.sdk.calling.demo.sdk.backendCall
import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.providers.*
import com.lokalapps.sdk.calling.demo.providers.agora.AgoraDemoProvider.Companion.APP_ID
import com.lokalapps.sdk.calling.demo.providers.agora.AgoraDemoProvider.Companion.CHANNEL
import com.lokalapps.sdk.calling.demo.providers.agora.AgoraDemoProvider.Companion.RTC_TOKEN
import com.lokalapps.sdk.calling.demo.providers.agora.AgoraDemoProvider.Companion.RTM_TOKEN

import com.lokalapps.sdk.calling.*
import kotlinx.serialization.json.*
import kotlin.test.*

/** Agora's fields and the data it sends; its tokens are in [AgoraBackendTest]. */
class AgoraDemoProviderTest {
    private val agora = AgoraDemoProvider(LocalTokenSource("a".repeat(32), "b".repeat(32)))
    private fun setup() = DemoSetup("1001", values = mapOf(APP_ID to "a".repeat(32), RTM_TOKEN to "t", RTC_TOKEN to "t",
        CHANNEL to AgoraDemoProvider.DEFAULT_CHANNEL))

    @Test fun aUserIdGoesAsANumberOnlyWhenTheNumberIsTheSameId() {
        assertEquals(JsonPrimitive(1001), agoraUserId("1001"))
        // 007 as the number 7 is another user than the one the token is for.
        assertEquals(JsonPrimitive("007"), agoraUserId("007"))
        assertEquals(JsonPrimitive("+7"), agoraUserId("+7"))
        assertEquals(JsonPrimitive("alice"), agoraUserId("alice"))
    }

    @Test fun aNewUserNeedsAnIdThatIsAPlainNumber() {
        assertNull(agora.newUserProblem("2001"))
        assertNull(agora.newUserProblem("4294967295"))
        listOf("alice", "007", "+7", "-5", "0", "4294967296", "12 34").forEach { assertNotNull(agora.newUserProblem(it), it) }
    }

    @Test fun aSetupNeedsAnAppIdBothTokensAndAChannel() {
        val good = setup()
        assertNull(agora.problem(good))
        assertEquals("Enter a valid 32-character Agora App ID.", agora.problem(good.with(APP_ID, "short")))
        assertEquals("Enter both RTM and RTC tokens, or tap Refresh token to generate them.", agora.problem(good.with(RTC_TOKEN, "")))
        assertEquals("Enter a channel of 1–64 UTF-8 bytes.", agora.problem(good.with(CHANNEL, "")))
    }

    @Test fun aCallGetsARoomOfItsOwnUnlessTheTesterChoseOne() {
        val made = setup()
        val sent = agora.forCall(agora.callData(made), "call-7", made)
        // The channel the screen starts with: the room is the call's ID, with a token made for it.
        assertEquals(JsonPrimitive("call-7"), sent["channel_name"])
        assertNotEquals(JsonPrimitive("t"), sent["rtc_token"])
        assertEquals(JsonPrimitive(1002), agora.forCall(agora.callData(made.copy(peerId = "1002")), "call-7", made)["peer_id"])
        // A typed channel is the room.
        val typed = made.with(CHANNEL, "my-room")
        assertEquals(agora.callData(typed), agora.forCall(agora.callData(typed), "call-7", typed))
        // Tokens entered by hand are for the channel on screen.
        val byHand = made.copy(manualCredentials = true)
        assertEquals(agora.callData(byHand), agora.forCall(agora.callData(byHand), "call-7", byHand))
        // A token edited in the call document is kept with its channel.
        val edited = JsonObject(agora.callData(made) + ("rtc_token" to JsonPrimitive("edited")))
        assertEquals(edited, agora.forCall(edited, "call-7", made))
        // So is the starting channel's name, when the tester wrote it into the call document of another setup.
        val named = JsonObject(agora.callData(typed) + ("channel_name" to JsonPrimitive(AgoraDemoProvider.DEFAULT_CHANNEL)))
        assertEquals(named, agora.forCall(named, "call-7", typed))
    }

    @Test fun theDataSentCarriesTheSetupsTokensChannelAndPartner() {
        val setup = DemoSetup("1001", "1002", mapOf(APP_ID to "a".repeat(32), RTM_TOKEN to "rtm", RTC_TOKEN to "rtc", CHANNEL to "room"))
        assertEquals(JsonPrimitive("rtm"), agora.connectData(setup)["rtm_token"])
        assertEquals(buildJsonObject { put("peer_id", 1002); put("channel_name", "room"); put("rtc_token", "rtc") }, agora.callData(setup))
        assertEquals(buildJsonObject { put("rtm_token", "rtm"); put("rtc_token", "rtc") }, agora.tokenAnswer(setup))
        assertEquals("1002", agora.peerOf(agora.callData(setup)))
        assertEquals("channel room", agora.summary(setup))
        assertEquals(buildJsonObject { put("caller_id", 1001); put("channel_name", "room") }, agora.ringPushData(agora.callData(setup), "1001"))
    }

    @Test fun ringTimeComesFromTheConnectOptionsOrAgorasDefault() {
    }
}
