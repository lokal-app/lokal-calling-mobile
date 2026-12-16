package com.lokalapps.sdk.calling.agora

import com.lokalapps.sdk.calling.agora.common.AgoraCallPayload
import com.lokalapps.sdk.calling.agora.common.AgoraConnectPayload
import com.lokalapps.sdk.calling.agora.common.AgoraPayloadReader
import com.lokalapps.sdk.calling.agora.common.AgoraPushPayload
import com.lokalapps.sdk.calling.agora.common.AgoraTokenAnswer
import com.lokalapps.sdk.calling.agora.common.AgoraTokenAsk
import com.lokalapps.sdk.calling.agora.common.AgoraTokenRequest
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Holds Agora's own part of the backend's JSON, each `provider_data` and the token request and answer, to the shared
 * fixture. Core's test of the same name covers the rest. Host test only: it reads a file of the repository.
 */
class BackendJsonFixtureTest {
    private val fixture = fixture()
    private val receives = fixture.getValue("backend_receives").jsonObject
    private val sends = fixture.getValue("backend_sends").jsonObject

    @Test fun theTokenRequestIsTheFixturesCredentialRequestData() {
        val ask = AgoraTokenAsk(1001, listOf(AgoraTokenRequest.Signaling, AgoraTokenRequest.Media("call-channel", "call-1")))
        assertEquals(receives.getValue("credential_request").jsonObject.getValue("data"), AgoraPayloadReader.write(ask))
    }

    @Test fun theFixturesConnectProviderDataIsRead() {
        val entry = (sends.getValue("connect_data").jsonObject.getValue("providers") as JsonArray).single().jsonObject
        assertEquals(
            AgoraConnectPayload("0123456789abcdef0123456789abcdef", 1001u, "made-up-rtm-token", "server"),
            AgoraPayloadReader.read(AgoraConnectPayload.serializer(), entry.getValue("provider_data").jsonObject),
        )
    }

    @Test fun theFixturesCallProviderDataIsRead() {
        val data = sends.getValue("call_data").jsonObject.getValue("provider_data").jsonObject
        assertEquals(AgoraCallPayload(1002u, "call-channel", "made-up-rtc-token"), AgoraPayloadReader.read(AgoraCallPayload.serializer(), data))
    }

    @Test fun theFixturesPushProviderDataIsRead() {
        val data = sends.getValue("ring_push").jsonObject.getValue("provider_data").jsonObject
        assertEquals(AgoraPushPayload(1001u, "call-channel", "made-up-rtc-token"), AgoraPayloadReader.read(AgoraPushPayload.serializer(), data))
    }

    @Test fun theFixturesCredentialAnswerIsRead() {
        val answer = AgoraPayloadReader.read(AgoraTokenAnswer.serializer(), sends.getValue("credential_answer").jsonObject)
        assertEquals(AgoraTokenAnswer("made-up-rtm-token", "made-up-rtc-token"), answer)
    }

    private fun fixture(): JsonObject {
        val relative = "react-native/lokal-calling-expo-sdk/test-fixtures/backend-json.json"
        val start = File(System.getProperty("user.dir") ?: error("user.dir isn't set")).absoluteFile
        val file = generateSequence(start) { it.parentFile }.map { File(it, relative) }.firstOrNull { it.isFile }
            ?: error("$relative not found above $start")
        return Json.parseToJsonElement(file.readText()).jsonObject
    }
}
