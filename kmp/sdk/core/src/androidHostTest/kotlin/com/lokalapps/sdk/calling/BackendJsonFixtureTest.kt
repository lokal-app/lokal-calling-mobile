package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.runtime.PushData
import com.lokalapps.sdk.calling.internal.runtime.readPush
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Holds the JSON a backend exchanges with the SDK to the shared fixture. What the backend receives, the SDK must
 * produce exactly. What the backend sends, the SDK must read, with the fixture's values. So a key changed in the code
 * and not in the fixture fails here. The Agora module's test of the same name covers each `provider_data`.
 * Host test only: it reads a file of the repository.
 */
class BackendJsonFixtureTest {
    private val receives = backendJsonFixture().getValue("backend_receives").jsonObject
    private val sends = backendJsonFixture().getValue("backend_sends").jsonObject
    private val versions = mapOf("rtc" to "1.2.3", "rtm" to "4.5.6")

    @Test fun configurableProvidersToJsonIsTheFixture() {
        val providers = ConfigurableProviders("9.9.9", listOf(ConfigurableProvider(CallingProvider.AGORA, ProviderMetadata("9.9.9", versions))))
        assertEquals(receives.getValue("configurable_providers"), Json.parseToJsonElement(providers.toJson()))
    }

    @Test fun providerStatusToJsonIsTheFixture() {
        val report = ProviderStatusReport(
            callingSdkVersion = "9.9.9",
            available = listOf(AvailableProvider(CallingProvider.AGORA, ProviderMetadata("9.9.9", versions, mapOf("region" to "demo")))),
            unavailable = listOf(UnavailableProvider(CallingProvider.AGORA, "not_connected", "Agora isn't connected.", ProviderMetadata("9.9.9", versions))),
        )
        assertEquals(receives.getValue("provider_status"), Json.parseToJsonElement(report.toJson()))
    }

    @Test fun credentialRequestToJsonIsTheFixture() {
        val fixture = receives.getValue("credential_request").jsonObject
        val request = CredentialRequest(CallingProvider.AGORA, fixture.getValue("data").jsonObject)
        assertEquals(fixture, Json.parseToJsonElement(request.toJson()))
    }

    @Test fun theFixturesConnectDataIsRead() {
        val fixture = sends.getValue("connect_data").jsonObject
        val request = ConnectRequest.fromJson(fixture)
        assertEquals(
            CallingSettings(
                incomingCallRingTimeoutMillis = 45_000, callReconnectTimeoutMillis = 25_000, disconnectDetectionTimeoutMillis = 8_000,
                providerConnectionTimeoutMillis = 12_000, callMediaConnectionTimeoutMillis = 18_000, credentialRequestTimeoutMillis = 9_000,
                callStepTimeoutMillis = 7_000, callStepMode = CallStepMode.SEQUENTIAL,
                callSummaryMaxSamples = 120, androidTelecomEnabled = false,
            ),
            request.settings,
        )
        assertEquals(listOf(CallingProvider.AGORA), request.providers.map { it.provider })
        assertEquals(providerData(fixture), request.providers.single().providerData)
        assertEquals(emptyList(), request.unknownProviders)
        // As text too: how Swift and React Native pass it.
        assertEquals(request, ConnectRequest.fromJson(fixture.toString()))
    }

    @Test fun theFixturesCallDataIsRead() {
        val fixture = sends.getValue("call_data").jsonObject
        val request = CallRequest.fromJson(fixture)
        assertEquals(
            CallRequest(
                callId = "call-1", provider = CallingProvider.AGORA, providerData = fixture.getValue("provider_data").jsonObject,
                metadata = fixture.getValue("metadata").jsonObject, pushWakesCallee = false, callType = CallType.AUDIO,
                caller = Caller("Asha", "https://example.com/asha.png"),
            ),
            request,
        )
        assertEquals(request, CallRequest.fromJson(fixture.toString()))
    }

    @Test fun theFixturesCredentialAnswerIsRead() {
        val fixture = sends.getValue("credential_answer").jsonObject
        assertEquals(fixture, CredentialAnswer.fromJson(fixture).data)
        assertEquals(fixture, CredentialAnswer.fromJson(fixture.toString()).data)
    }

    @Test fun theFixturesRingPushIsRead() {
        val fixture = sends.getValue("ring_push").jsonObject
        val push = assertIs<PushData.Valid>(readPush(mapOf(CallPush.DATA_KEY to fixture.toString()))).push
        assertEquals(CallPushAction.RING, push.action)
        assertEquals("call-1", push.callId)
        assertEquals(CallingProvider.AGORA, push.provider)
        assertEquals(CallType.AUDIO, push.callType)
        assertEquals<Long?>(1_791_980_934_426L, push.expiresAt)
        assertEquals(fixture.getValue("provider_data").jsonObject, push.providerData)
        assertEquals<JsonObject?>(fixture.getValue("metadata").jsonObject, push.metadata)
        assertEquals("Asha", push.title)
        assertEquals("https://example.com/asha.png", push.imageUrl)
        assertEquals(1, push.version)
    }

    @Test fun theFixturesCancelPushIsRead() {
        val fixture = sends.getValue("cancel_push").jsonObject
        val push = assertIs<PushData.Valid>(readPush(mapOf(CallPush.DATA_KEY to fixture.toString()))).push
        assertEquals(CallPushAction.CANCEL, push.action)
        assertEquals("call-1", push.callId)
        assertEquals(CallingProvider.AGORA, push.provider)
        assertEquals(CallEndReason.ANSWERED_ELSEWHERE, push.cancelReason)
    }

    private fun providerData(connectData: JsonObject) =
        (connectData.getValue("providers") as kotlinx.serialization.json.JsonArray).single().jsonObject.getValue("provider_data").jsonObject

    /** The guides' examples are copied from the fixture, so an edit to one and not the other fails here. */
    @Test fun theGuidesShowTheFixturesExamples() {
        assertGuideShows("backend-contract.md", receives, "configurable_providers", "provider_status", "credential_request")
        assertGuideShows("receiving-calls.md", sends, "ring_push", "cancel_push")
    }

    private fun assertGuideShows(guide: String, fixture: JsonObject, vararg names: String) {
        val text = repositoryFile("kmp/sdk/docs/$guide").readText()
        val examples = Regex("```json\\r?\\n(.*?)\\r?\\n```", RegexOption.DOT_MATCHES_ALL).findAll(text).map { Json.parseToJsonElement(it.groupValues[1]) }.toList()
        for (name in names) assertTrue(fixture.getValue(name) in examples, "$guide has no json example equal to the fixture's $name")
    }
}

/** The shared fixture, found from the folder the test runs in. */
internal fun backendJsonFixture(): JsonObject =
    Json.parseToJsonElement(repositoryFile("react-native/lokal-calling-expo-sdk/test-fixtures/backend-json.json").readText()).jsonObject

/** A file of the repository by its path from the root, found from the folder the test runs in. */
internal fun repositoryFile(relative: String): File {
    val start = File(System.getProperty("user.dir") ?: error("user.dir isn't set")).absoluteFile
    return generateSequence(start) { it.parentFile }.map { File(it, relative) }.firstOrNull { it.isFile }
        ?: error("$relative not found above $start")
}
