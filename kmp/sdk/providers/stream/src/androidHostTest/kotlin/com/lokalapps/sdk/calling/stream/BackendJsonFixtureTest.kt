package com.lokalapps.sdk.calling.stream

import com.lokalapps.sdk.calling.CallingProvider
import com.lokalapps.sdk.calling.stream.common.StreamBackendCall
import com.lokalapps.sdk.calling.stream.common.StreamBackendMessage
import com.lokalapps.sdk.calling.stream.common.StreamCallPayload
import com.lokalapps.sdk.calling.stream.common.StreamConnectPayload
import com.lokalapps.sdk.calling.stream.common.StreamPayloadReader
import com.lokalapps.sdk.calling.stream.common.StreamPushPayload
import com.lokalapps.sdk.calling.stream.common.StreamTokenAnswer
import com.lokalapps.sdk.calling.stream.common.StreamTokenAsk
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Holds Stream's own part of the backend's JSON to the shared fixture's `stream` section: each `provider_data`, the
 * token request and answer, and the backend's message. Host test only: it reads files of the repository.
 */
class BackendJsonFixtureTest {
    private val fixture = Json.parseToJsonElement(repositoryFile(FIXTURE).readText()).jsonObject.getValue("stream").jsonObject
    private val receives = fixture.getValue("backend_receives").jsonObject
    private val sends = fixture.getValue("backend_sends").jsonObject

    @Test fun theTokenRequestIsTheFixturesCredentialRequestData() {
        val ask = StreamPayloadReader.write(StreamTokenAsk.serializer(), StreamTokenAsk("1001"))
        assertEquals(receives.getValue("credential_request").jsonObject.getValue("data"), ask)
    }

    @Test fun theFixturesConnectProviderDataIsRead() {
        val entry = sends.getValue("connect_provider").jsonObject
        assertEquals(CallingProvider.STREAM.code, entry.getValue("provider").jsonPrimitive.content)
        assertEquals(
            StreamConnectPayload("made-up-api-key", "1001", "made-up-user-token", "server", joinWhileRinging = true),
            StreamPayloadReader.read(StreamConnectPayload.serializer(), entry.getValue("provider_data").jsonObject),
        )
    }

    @Test fun theFixturesCallDataIsRead() {
        val call = sends.getValue("call_data").jsonObject
        assertEquals(CallingProvider.STREAM.code, call.getValue("provider").jsonPrimitive.content)
        assertEquals(StreamCallPayload("1002", "audio_call"), StreamPayloadReader.read(StreamCallPayload.serializer(), call.getValue("provider_data").jsonObject))
    }

    @Test fun theFixturesRingPushIsRead() {
        val push = sends.getValue("ring_push").jsonObject
        assertEquals(CallingProvider.STREAM.code, push.getValue("provider").jsonPrimitive.content)
        assertEquals(StreamPushPayload("audio_call"), StreamPayloadReader.read(StreamPushPayload.serializer(), push.getValue("provider_data").jsonObject))
    }

    @Test fun theFixturesCredentialAnswerIsRead() {
        val answer = StreamPayloadReader.read(StreamTokenAnswer.serializer(), sends.getValue("credential_answer").jsonObject)
        assertEquals(StreamTokenAnswer("made-up-user-token"), answer)
    }

    @Test fun theFixturesBackendMessageIsRead() {
        val data = sends.getValue("backend_message").jsonObject
        val message = StreamPayloadReader.read(StreamBackendMessage.serializer(), data)
        assertEquals(StreamBackendMessage(StreamBackendCall("call-1", "end"), data.getValue("app").jsonObject), message)
    }

    /** The guide's examples are copied from the fixture, so an edit to one and not the other fails here. */
    @Test fun theGuideShowsTheFixturesExamples() {
        val text = repositoryFile("kmp/sdk/docs/stream.md").readText()
        val examples = Regex("```json\\r?\\n(.*?)\\r?\\n```", RegexOption.DOT_MATCHES_ALL).findAll(text).map { Json.parseToJsonElement(it.groupValues[1]) }.toList()
        val shown = mapOf(
            "the connect data" to sends.getValue("connect_provider").jsonObject.getValue("provider_data"),
            "the backend's message" to sends.getValue("backend_message"),
            "the push data" to sends.getValue("ring_push").jsonObject.getValue("provider_data"),
        )
        for ((name, example) in shown) assertTrue(example in examples, "stream.md has no json example equal to the fixture's: $name")
    }

    /** A file of the repository by its path from the root, found from the folder the test runs in. */
    private fun repositoryFile(relative: String): File {
        val start = File(System.getProperty("user.dir") ?: error("user.dir isn't set")).absoluteFile
        return generateSequence(start) { it.parentFile }.map { File(it, relative) }.firstOrNull { it.isFile }
            ?: error("$relative not found above $start")
    }

    private companion object {
        const val FIXTURE = "react-native/lokal-calling-expo-sdk/test-fixtures/backend-json.json"
    }
}
