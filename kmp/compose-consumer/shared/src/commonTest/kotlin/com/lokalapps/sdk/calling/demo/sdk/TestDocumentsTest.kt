package com.lokalapps.sdk.calling.demo.sdk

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

    @Test fun anInvalidEditThrowsWithAReadableMessage() {
        documents.save(TestDocument.CALL, """{"provider_data": 1}""")
        val error = assertFailsWith<IllegalArgumentException> { documents.read(TestDocument.CALL, userA) }
        assertEquals("\"provider_data\" must be a JSON object.", error.message)
        documents.save(TestDocument.CONNECT, "not json")
        assertTrue(assertFailsWith<IllegalArgumentException> { documents.read(TestDocument.CONNECT, userA) }.message.orEmpty().startsWith("Not valid JSON"))
    }
}
