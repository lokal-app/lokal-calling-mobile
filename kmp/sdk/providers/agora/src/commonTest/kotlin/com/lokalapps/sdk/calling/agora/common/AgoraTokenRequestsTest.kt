package com.lokalapps.sdk.calling.agora.common


import com.lokalapps.sdk.calling.*

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class AgoraTokenRequestsTest {
    private val config = AgoraConnectionConfig(1001u, AgoraCredentials("a".repeat(32), "rtm"), AgoraSessionOptions(operationTimeoutMillis = 100))

    private val media = AgoraTokenRequest.Media("room", "call-1")
    private val signaling = AgoraTokenRequest.Signaling

    @Test fun aMediaRequestAsksTheHostForTheUsersTokenForTheCallsChannelAndId() = runTest {
        val asked = mutableListOf<JsonObject>()
        val tokens = AgoraTokenRequests(backgroundScope, CredentialSource { asked += it; buildJsonObject { put("rtc_token", "media-token") } })
        assertEquals("media-token", tokens.fetch(config, media))
        assertEquals(Json.parseToJsonElement("""{"user_id":1001,"tokens":[{"scope":"media","channel_name":"room","call_id":"call-1"}]}"""), asked.single())
    }

    @Test fun aSignalingRequestAsksForTheUsersTokenOnly() = runTest {
        val asked = mutableListOf<JsonObject>()
        val tokens = AgoraTokenRequests(backgroundScope, CredentialSource { asked += it; buildJsonObject { put("rtm_token", "login-token") } })
        assertEquals("login-token", tokens.fetch(config, signaling))
        assertEquals(Json.parseToJsonElement("""{"user_id":1001,"tokens":[{"scope":"signaling"}]}"""), asked.single())
    }

    @Test fun eachRequestReadsOnlyItsOwnTokenAndIgnoresOtherKeys() = runTest {
        val answer = buildJsonObject { put("rtc_token", "media-token"); put("rtm_token", "login-token"); put("expires_at", 123) }
        val tokens = AgoraTokenRequests(backgroundScope, CredentialSource { answer })
        assertEquals("media-token", tokens.fetch(config, media))
        assertEquals("login-token", tokens.fetch(config, signaling))
    }

    @Test fun oneRequestAsksForSeveralTokensAndKeepsTheOnesTheAnswerHas() = runTest {
        val asked = mutableListOf<JsonObject>()
        val tokens = AgoraTokenRequests(backgroundScope, CredentialSource { asked += it; buildJsonObject { put("rtc_token", "media-token") } })
        assertEquals(mapOf<AgoraTokenRequest, String>(media to "media-token"), tokens.fetch(config, listOf(signaling, media)))
        assertEquals(Json.parseToJsonElement("""{"user_id":1001,"tokens":[{"scope":"signaling"},{"scope":"media","channel_name":"room","call_id":"call-1"}]}"""), asked.single())
    }

    @Test fun anAnswerWithoutAUsableTokenCountsAsNone() = runTest {
        val answers = listOf(
            null,
            buildJsonObject { },
            buildJsonObject { put("rtc_token", " ") },
            buildJsonObject { put("rtm_token", "wrong-key") },
            buildJsonObject { put("token", "unknown-key") },
            buildJsonObject { put("rtc_token", 123) },
            buildJsonObject { putJsonObject("rtc_token") { put("value", "nested") } },
        )
        for (answer in answers) {
            val tokens = AgoraTokenRequests(backgroundScope, CredentialSource { answer })
            assertNull(tokens.fetch(config, media), "answer=$answer")
        }
    }

    @Test fun aHostSlowerThanTheOperationTimeoutTimesOut() = runTest {
        val tokens = AgoraTokenRequests(backgroundScope, CredentialSource { delay(1_000); buildJsonObject { put("rtc_token", "late") } })
        assertFailsWith<TimeoutCancellationException> { tokens.fetch(config, media) }
    }

    @Test fun aSecondRenewalForTheSameScopeIsSkippedWhileTheFirstRuns() = runTest {
        val tokens = AgoraTokenRequests(backgroundScope, CredentialSource { null })
        val started = mutableListOf<String>()
        tokens.startRenewal(setOf(AgoraCredentialScope.SIGNALING)) { started += "first"; awaitCancellation() }
        tokens.startRenewal(setOf(AgoraCredentialScope.SIGNALING)) { started += "second" }
        tokens.startRenewal(setOf(AgoraCredentialScope.MEDIA)) { started += "media" }
        runCurrent()
        assertEquals(listOf("first", "media"), started)
    }

    @Test fun aRenewalOfBothTokensBlocksAnotherForEither() = runTest {
        val tokens = AgoraTokenRequests(backgroundScope, CredentialSource { null })
        val started = mutableListOf<String>()
        tokens.startRenewal(setOf(AgoraCredentialScope.SIGNALING, AgoraCredentialScope.MEDIA)) { started += "both"; awaitCancellation() }
        tokens.startRenewal(setOf(AgoraCredentialScope.SIGNALING)) { started += "signaling" }
        tokens.startRenewal(setOf(AgoraCredentialScope.MEDIA)) { started += "media" }
        runCurrent()
        assertEquals(listOf("both"), started)
    }

    @Test fun cancellingMediaLeavesRenewalsAndCancellingAllStopsEverything() = runTest {
        val tokens = AgoraTokenRequests(backgroundScope, CredentialSource { null })
        val finished = mutableListOf<String>()
        tokens.startMedia { delay(1_000); finished += "media" }
        tokens.startRenewal(setOf(AgoraCredentialScope.SIGNALING)) { delay(1_000); finished += "signaling" }
        tokens.cancelMedia()
        advanceTimeBy(2_000)
        assertEquals(listOf("signaling"), finished)
        tokens.startMedia { delay(1_000); finished += "media" }
        tokens.startRenewal(setOf(AgoraCredentialScope.MEDIA)) { delay(1_000); finished += "renewal" }
        tokens.cancelAll()
        advanceTimeBy(2_000)
        assertEquals(listOf("signaling"), finished)
    }
}
