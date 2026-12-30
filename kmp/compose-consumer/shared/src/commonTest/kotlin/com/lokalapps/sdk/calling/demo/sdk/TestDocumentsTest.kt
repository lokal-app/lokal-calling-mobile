package com.lokalapps.sdk.calling.demo.sdk

import com.lokalapps.sdk.calling.CallStepMode
import com.lokalapps.sdk.calling.CallingSettings
import com.lokalapps.sdk.calling.ConnectRequest
import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.providers.agora.*
import kotlinx.serialization.json.*
import kotlin.test.*

/** Edited test documents, read for the config given. */
class TestDocumentsTest {
    private val userA = DemoSetup("1001", values = mapOf("rtm_token" to "rtm-a", "rtc_token" to "rtc-a", "channel" to "channel"))
    private val userB = DemoSetup("1002", values = mapOf("rtm_token" to "rtm-b", "rtc_token" to "rtc-b", "channel" to "channel"))
    private val documents = TestDocuments { agora }
    private val agora = AgoraDemoProvider(LocalTokenSource("a".repeat(32), "b".repeat(32)))

    @Test fun anUneditedDocumentReadsAsTheDefaultForTheConfigGiven() {
        assertEquals("rtm-a", documents.read(TestDocument.TOKENS, userA)["rtm_token"]?.jsonPrimitive?.content)
        assertEquals("rtm-b", documents.read(TestDocument.TOKENS, userB)["rtm_token"]?.jsonPrimitive?.content)
    }

    @Test fun anEditReplacesTheDefaultForEveryConfigUntilItIsReset() {
        documents.save(TestDocument.TOKENS, """{"rtm_token":"typed"}""")
        assertEquals(mapOf(TestDocument.TOKENS to """{"rtm_token":"typed"}"""), documents.edits.value)
        assertEquals(JsonPrimitive("typed"), documents.read(TestDocument.TOKENS, userB)["rtm_token"])
        documents.reset(TestDocument.TOKENS)
        assertEquals(emptyMap(), documents.edits.value)
        assertEquals("rtm-b", documents.read(TestDocument.TOKENS, userB)["rtm_token"]?.jsonPrimitive?.content)
    }

    @Test fun resettingOneDocumentKeepsTheOthersAndResettingAllClearsThem() {
        documents.save(TestDocument.TOKENS, "{}")
        documents.save(TestDocument.CONNECT, "{}")
        documents.reset(TestDocument.TOKENS)
        assertEquals(setOf(TestDocument.CONNECT), documents.edits.value.keys)
        documents.resetAll()
        assertEquals(emptyMap(), documents.edits.value)
    }

    @Test fun theConnectDocumentListsEverySettingWithTheSdksDefault() {
        val settings = documents.read(TestDocument.CONNECT, userA).getValue("settings").jsonObject
        assertEquals(buildJsonObject {
            put("incoming_call_ring_timeout_millis", 30_000); put("call_reconnect_timeout_millis", 30_000)
            put("disconnect_detection_timeout_millis", 10_000); put("provider_connection_timeout_millis", 15_000)
            put("call_media_connection_timeout_millis", 20_000); put("credential_request_timeout_millis", 10_000)
            put("call_step_timeout_millis", 10_000); put("call_step_mode", "parallel"); put("android_telecom_enabled", true)
        }, settings)
        // The SDK reads them as its own defaults.
        assertEquals(CallingSettings(), ConnectRequest.fromJson(documents.read(TestDocument.CONNECT, userA)).settings)
    }

    @Test fun theConnectDocumentsDefaultCarriesTheChosenStepMode() {
        var mode = "parallel"
        val following = TestDocuments({ mode }) { agora }
        fun modeOf(document: JsonObject) = document.getValue("settings").jsonObject["call_step_mode"]?.jsonPrimitive?.content
        assertEquals("parallel", modeOf(following.read(TestDocument.CONNECT, userA)))
        mode = "sequential"
        assertEquals("sequential", modeOf(following.read(TestDocument.CONNECT, userA)))
        assertEquals(CallStepMode.SEQUENTIAL, ConnectRequest.fromJson(following.read(TestDocument.CONNECT, userA)).settings.callStepMode)
    }

    @Test fun anEditedConnectDocumentGetsTheNewStepModeAndKeepsItsOtherEdits() {
        documents.save(TestDocument.CONNECT, """{"settings":{"call_step_timeout_millis":4000,"call_step_mode":"parallel"},"providers":[]}""")
        documents.stepModeChanged("sequential")
        val settings = documents.read(TestDocument.CONNECT, userA).getValue("settings").jsonObject
        assertEquals(JsonPrimitive("sequential"), settings["call_step_mode"])
        assertEquals(JsonPrimitive(4000), settings["call_step_timeout_millis"])
    }

    @Test fun aStepModeChangeLeavesOtherEditsAsTyped() {
        // No mode named: the demo adds it when the document is sent.
        documents.save(TestDocument.CONNECT, """{"providers":[]}""")
        // Not a document: left for the tester to fix.
        documents.save(TestDocument.TOKENS, "not json")
        documents.stepModeChanged("sequential")
        assertEquals("""{"providers":[]}""", documents.edits.value[TestDocument.CONNECT])
        assertEquals("not json", documents.edits.value[TestDocument.TOKENS])
        documents.save(TestDocument.CONNECT, "not json")
        documents.stepModeChanged("parallel")
        assertEquals("not json", documents.edits.value[TestDocument.CONNECT])
    }

    @Test fun anInvalidEditThrowsWithAReadableMessage() {
        documents.save(TestDocument.CALL, """{"provider_data": 1}""")
        val error = assertFailsWith<IllegalArgumentException> { documents.read(TestDocument.CALL, userA) }
        assertEquals("\"provider_data\" must be a JSON object.", error.message)
        documents.save(TestDocument.CONNECT, "not json")
        assertTrue(assertFailsWith<IllegalArgumentException> { documents.read(TestDocument.CONNECT, userA) }.message.orEmpty().startsWith("Not valid JSON"))
    }
}
