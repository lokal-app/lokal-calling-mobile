package com.lokalapps.sdk.calling

import com.lokalapps.sdk.core.logging.Log
import com.lokalapps.sdk.core.testkit.RecordingLogger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

/** Reading the backend's connect and call data, as the app does before handing it to the SDK. */
class BackendDataTest {
    @Test fun connectDataListsTheBackendsProviders() {
        val request = ConnectRequest.fromJson("""{"providers":[{"provider":"agora","provider_data":{"user_id":"1001"}}],"extra":1}""")
        assertEquals(listOf(ProviderConnect(CallingProvider.AGORA, buildJsonObject { put("user_id", "1001") })), request.providers)
        assertTrue(request.unknownProviders.isEmpty())
        // No provider at all: the user is on none.
        assertTrue(ConnectRequest.fromJson("""{"providers":[]}""").providers.isEmpty())
    }

    @Test fun aProviderThisSdkDoesNotKnowIsSkipped() {
        val request = ConnectRequest.fromJson(
            """{"providers":[{"provider":"newcomer","provider_data":{}},{"provider":"agora","provider_data":{}}]}""")
        assertEquals(listOf(CallingProvider.AGORA), request.providers.map { it.provider })
        assertEquals(listOf("newcomer"), request.unknownProviders)
    }

    @Test fun badConnectDataNamesTheKey() {
        fun problem(text: String) = assertFailsWith<InvalidBackendDataException> { ConnectRequest.fromJson(text) }.message
        assertEquals("providers must be a list", problem("""{"provider":"agora"}"""))
        assertEquals("providers[0].provider must be a provider code", problem("""{"providers":[{"provider_data":{}}]}"""))
        assertEquals("providers[0].provider_data must be an object", problem("""{"providers":[{"provider":"agora","provider_data":"x"}]}"""))
        assertEquals("agora is listed twice in providers",
            problem("""{"providers":[{"provider":"agora","provider_data":{}},{"provider":"agora","provider_data":{}}]}"""))
        assertEquals("the data must be a JSON object", problem("[]"))
        assertTrue(problem("not json").orEmpty().startsWith("the data isn't valid JSON"))
    }

    @Test fun callDataCarriesTheBackendsProvider() {
        val request = CallRequest.fromJson(
            """{"call_id":"c-789","provider":"agora","provider_data":{"peer_id":"1002"},"metadata":{"caller_name":"Asha"}}""")
        assertEquals("c-789", request.callId)
        assertEquals(CallingProvider.AGORA, request.provider)
        assertEquals(buildJsonObject { put("peer_id", "1002") }, request.providerData)
        assertEquals(buildJsonObject { put("caller_name", "Asha") }, request.metadata)
        assertNull(CallRequest.fromJson("""{"call_id":"c","provider":"agora","provider_data":{},"metadata":null}""").metadata)
    }

    @Test fun badCallDataNamesTheKey() {
        fun problem(text: String) = assertFailsWith<InvalidBackendDataException> { CallRequest.fromJson(text) }.message
        assertEquals("call_id must be text", problem("""{"provider":"agora","provider_data":{}}"""))
        assertEquals("provider must be a provider code", problem("""{"call_id":"c","provider_data":{}}"""))
        assertEquals("provider \"newcomer\" isn't known to this SDK (it knows agora, stream)", problem("""{"call_id":"c","provider":"newcomer","provider_data":{}}"""))
        assertEquals("provider_data must be an object", problem("""{"call_id":"c","provider":"agora"}"""))
        assertEquals("metadata must be an object", problem("""{"call_id":"c","provider":"agora","provider_data":{},"metadata":"x"}"""))
    }

    @Test fun settingsAreOptionalAndChecked() {
        assertEquals(CallingSettings(), ConnectRequest.fromJson("""{"providers":[]}""").settings)
        assertEquals(CallingSettings(20_000, 45_000),
            ConnectRequest.fromJson("""{"settings":{"incoming_call_ring_timeout_millis":20000,"call_reconnect_timeout_millis":45000},"providers":[]}""").settings)
        fun problem(settings: String) =
            assertFailsWith<InvalidBackendDataException> { ConnectRequest.fromJson("""{"settings":$settings,"providers":[]}""") }.message
        assertEquals("settings.incoming_call_ring_timeout_millis must be a whole number of milliseconds, 1 to 60000", problem("""{"incoming_call_ring_timeout_millis":90000}"""))
        assertEquals("settings.incoming_call_ring_timeout_millis must be a whole number of milliseconds, 1 to 60000", problem("""{"incoming_call_ring_timeout_millis":"30000"}"""))
        assertEquals("settings.call_reconnect_timeout_millis must be a whole number of milliseconds, above 0", problem("""{"call_reconnect_timeout_millis":0}"""))
        assertEquals("settings must be an object", problem("5"))
    }

    @Test fun allTimeoutSettingsAreConfigurableAndRejectInvalidDurations() {
        val keys = listOf("incoming_call_ring_timeout_millis", "call_reconnect_timeout_millis",
            "disconnect_detection_timeout_millis", "provider_connection_timeout_millis",
            "call_media_connection_timeout_millis", "credential_request_timeout_millis", "call_step_timeout_millis")
        for (key in keys) {
            assertNotEquals(CallingSettings(), ConnectRequest.fromJson(
                """{"settings":{"$key":5000},"providers":[]}""").settings, key)
            for (value in listOf("0", "-1", "1.5", "\"5000\"")) {
                val problem = assertFailsWith<InvalidBackendDataException> {
                    ConnectRequest.fromJson("""{"settings":{"$key":$value},"providers":[]}""")
                }
                assertTrue(problem.message.orEmpty().startsWith("settings.$key must be a whole number of milliseconds"))
            }
        }
    }

    @Test fun settingsDefaultsAndCustomValuesUseThePublicProperties() {
        assertEquals(CallingSettings(30_000, 30_000, 10_000, 15_000, 20_000, 10_000, 10_000), CallingSettings())
        val settings = ConnectRequest.fromJson("""{"providers":[],"settings":{
            "incoming_call_ring_timeout_millis":11000,"call_reconnect_timeout_millis":22000,
            "disconnect_detection_timeout_millis":3000,"provider_connection_timeout_millis":4000,
            "call_media_connection_timeout_millis":5000,"credential_request_timeout_millis":6000,
            "call_step_timeout_millis":7000}}""").settings
        assertEquals(CallingSettings(11_000, 22_000, 3_000, 4_000, 5_000, 6_000, 7_000), settings)
        for (invalid in listOf(0L, -1L)) {
            assertFailsWith<IllegalArgumentException> { CallingSettings(disconnectDetectionTimeoutMillis = invalid) }
            assertFailsWith<IllegalArgumentException> { CallingSettings(providerConnectionTimeoutMillis = invalid) }
            assertFailsWith<IllegalArgumentException> { CallingSettings(callMediaConnectionTimeoutMillis = invalid) }
            assertFailsWith<IllegalArgumentException> { CallingSettings(credentialRequestTimeoutMillis = invalid) }
            assertFailsWith<IllegalArgumentException> { CallingSettings(callStepTimeoutMillis = invalid) }
        }
    }

    @Test fun theCallStepModeIsParallelUnlessTheBackendSaysSequential() {
        fun mode(settings: String) = ConnectRequest.fromJson("""{"settings":$settings,"providers":[]}""").settings.callStepMode
        assertEquals(CallStepMode.PARALLEL, CallingSettings().callStepMode)
        assertEquals(CallStepMode.PARALLEL, mode("{}"))
        assertEquals(CallStepMode.PARALLEL, mode("""{"call_step_mode":null}"""))
        assertEquals(CallStepMode.PARALLEL, mode("""{"call_step_mode":"parallel"}"""))
        assertEquals(CallStepMode.SEQUENTIAL, mode("""{"call_step_mode":"sequential"}"""))
        for (value in listOf("\"SEQUENTIAL\"", "\"serial\"", "1", "true")) {
            assertEquals("settings.call_step_mode must be \"parallel\" or \"sequential\"",
                assertFailsWith<InvalidBackendDataException> { mode("""{"call_step_mode":$value}""") }.message, value)
        }
    }

    @Test fun aPushWakesTheCalleeUnlessTheBackendSaysNot() {
        val base = """"call_id":"c","provider":"agora","provider_data":{}"""
        assertTrue(CallRequest.fromJson("{$base}").pushWakesCallee)
        assertFalse(CallRequest.fromJson("{$base,\"push_wakes_callee\":false}").pushWakesCallee)
        assertEquals("push_wakes_callee must be true or false",
            assertFailsWith<InvalidBackendDataException> { CallRequest.fromJson("{$base,\"push_wakes_callee\":\"no\"}") }.message)
    }

    @Test fun callDataSaysHowTheOtherPhoneShowsTheCaller() {
        val base = """"call_id":"c","provider":"agora","provider_data":{}"""
        assertEquals(Caller(), CallRequest.fromJson("{$base}").caller)
        assertEquals(Caller("Asha", "https://example.com/a.png"),
            CallRequest.fromJson("{$base,\"title\":\"Asha\",\"image_url\":\"https://example.com/a.png\"}").caller)
    }

    @Test fun anUnusableTitleOrPhotoIsLeftOutAndReportedAndTheCallGoesOn() {
        val base = """"call_id":"c","provider":"agora","provider_data":{}"""
        val log = RecordingLogger().also { Log.setLogger(it) }
        try {
            assertEquals(Caller("Asha", null), CallRequest.fromJson("{$base,\"title\":\"Asha\",\"image_url\":\"http://example.com/a.png\"}").caller)
            assertEquals(Caller(null, "https://example.com/a.png"), CallRequest.fromJson("{$base,\"title\":1,\"image_url\":\"https://example.com/a.png\"}").caller)
            assertEquals(Caller(), CallRequest.fromJson("{$base,\"title\":{},\"image_url\":5}").caller)
            val reports = log.entries.filter { it.level == RecordingLogger.Level.NON_FATAL }
            assertEquals(listOf("image_url", "title", "title", "image_url"), reports.map { it.extras["key"] })
            assertTrue(reports.all { it.extras["event"] == "ignored_caller_data" && it.extras["source"] == "call data" && it.extras["call_id"] == "c" })
            assertEquals("\"http://example.com/a.png\"", reports.first().extras["value"])
        } finally {
            Log.setLogger(null)
        }
    }

    @Test fun aCallIsAudioAndOtherTypesAreRefused() {
        val base = """"call_id":"c","provider":"agora","provider_data":{}"""
        assertEquals(CallType.AUDIO, CallRequest.fromJson("{$base}").callType)
        assertEquals(CallType.AUDIO, CallRequest.fromJson("{$base,\"call_type\":\"audio\"}").callType)
        assertEquals("call_type \"video\" isn't a type this SDK makes (it makes audio)",
            assertFailsWith<InvalidBackendDataException> { CallRequest.fromJson("{$base,\"call_type\":\"video\"}") }.message)
        assertEquals("call_type must be text",
            assertFailsWith<InvalidBackendDataException> { CallRequest.fromJson("{$base,\"call_type\":1}") }.message)
    }

    @Test fun credentialsAreAJsonObjectHandedOnAsTheBackendSentThem() {
        val text = """{"rtc_token":"r","rtm_token":"s","expires":{"at":1800000000000}}"""
        val answer = CredentialAnswer.fromJson(text)
        assertEquals(Json.parseToJsonElement(text), answer.data)
        assertEquals(answer, CredentialAnswer.fromJson(answer.data))
        assertEquals("the data must be a JSON object", assertFailsWith<InvalidBackendDataException> { CredentialAnswer.fromJson("[1]") }.message)
        assertTrue(assertFailsWith<InvalidBackendDataException> { CredentialAnswer.fromJson("{nope") }.message.orEmpty().startsWith("the data isn't valid JSON"))
    }

    @Test fun androidTelecomIsOnUnlessTheBackendTurnsItOff() {
        fun enabled(settings: String) = ConnectRequest.fromJson("""{"settings":$settings,"providers":[]}""").settings.androidTelecomEnabled
        assertTrue(CallingSettings().androidTelecomEnabled)
        assertTrue(enabled("{}"))
        assertTrue(enabled("""{"android_telecom_enabled":null}"""))
        assertTrue(enabled("""{"android_telecom_enabled":true}"""))
        assertFalse(enabled("""{"android_telecom_enabled":false}"""))
        for (value in listOf("0", "1", "\"false\"", "[]")) {
            assertEquals("settings.android_telecom_enabled must be true or false",
                assertFailsWith<InvalidBackendDataException> { enabled("""{"android_telecom_enabled":$value}""") }.message)
        }
    }

    @Test fun callSummaryMaxSamplesIsZeroUnlessTheBackendSetsIt() {
        fun max(settings: String) = ConnectRequest.fromJson("""{"settings":$settings,"providers":[]}""").settings.callSummaryMaxSamples
        assertEquals(0, CallingSettings().callSummaryMaxSamples)
        assertEquals(0, max("{}"))
        assertEquals(0, max("""{"call_summary_max_samples":null}"""))
        assertEquals(0, max("""{"call_summary_max_samples":0}"""))
        assertEquals(120, max("""{"call_summary_max_samples":120}"""))
        for (value in listOf("\"120\"", "-1", "1.5", "true", "{}")) {
            assertEquals("settings.call_summary_max_samples must be a whole number, 0 or above",
                assertFailsWith<InvalidBackendDataException> { max("""{"call_summary_max_samples":$value}""") }.message, value)
        }
    }

    @Test fun aTimelineIsThinnedEvenlyToTheMostItMayCarry() {
        val timeline = CallTimeline(samples = List(10) { CallSample(atMillis = it * 1_000L) })
        fun kept(max: Int) = timeline.withAtMost(max).samples.map { it.atMillis / 1_000 }
        assertEquals(emptyList(), kept(0)); assertFalse(timeline.withAtMost(0).samplesIncluded)
        assertEquals(listOf(0L), kept(1))
        assertEquals(listOf(0L, 9L), kept(2))
        assertEquals(listOf(0L, 3L, 6L, 9L), kept(4))
        assertEquals((0L..9L).toList(), kept(10)); assertEquals((0L..9L).toList(), kept(720))
        assertTrue(timeline.withAtMost(4).samplesIncluded)
    }
}
