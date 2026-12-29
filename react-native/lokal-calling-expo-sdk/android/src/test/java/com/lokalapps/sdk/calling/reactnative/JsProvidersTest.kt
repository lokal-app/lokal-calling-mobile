package com.lokalapps.sdk.calling.reactnative

import com.lokalapps.sdk.calling.CallingProvider
import com.lokalapps.sdk.calling.InvalidBackendDataException
import com.lokalapps.sdk.calling.CallSummaryUpload
import com.lokalapps.sdk.calling.StepAnswer
import com.lokalapps.sdk.core.reactnative.questions.JsAnswerException
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** What JS answers, read for the SDK. Expo hands Kotlin every JS number as a Double. */
class JsProvidersTest {
    @Test fun aStepAnswerIsExactlyGoOrStop() {
        assertEquals(StepAnswer.GO, stepAnswer(mapOf("answer" to "go"), "ACCEPT"))
        assertEquals(StepAnswer.STOP, stepAnswer(mapOf("answer" to "stop"), "ACCEPT"))
        for (data in listOf(null, emptyMap(), mapOf("answer" to "GO"), mapOf("answer" to 1.0), mapOf("answer" to null))) {
            val error = assertThrows(JsAnswerException::class.java) { stepAnswer(data, "ACCEPT") }
            assertTrue(error.message, error.message.orEmpty().startsWith("JS answered the ACCEPT step with "))
        }
        assertEquals("JS answered the ACCEPT step with GO, not 'go' or 'stop'.",
            assertThrows(JsAnswerException::class.java) { stepAnswer(mapOf("answer" to "GO"), "ACCEPT") }.message)
    }

    @Test fun anUploadAnswerIsExactlyOneOfTheThree() {
        assertEquals(CallSummaryUpload.SENT, summaryUpload(mapOf("answer" to "sent")))
        assertEquals(CallSummaryUpload.TRY_LATER, summaryUpload(mapOf("answer" to "try_later")))
        assertEquals(CallSummaryUpload.GIVE_UP, summaryUpload(mapOf("answer" to "give_up")))
        for (data in listOf(null, emptyMap(), mapOf("answer" to "SENT"), mapOf("answer" to true))) {
            assertThrows(JsAnswerException::class.java) { summaryUpload(data) }
        }
        assertEquals("JS answered a call summary upload with SENT, not 'sent', 'try_later' or 'give_up'.",
            assertThrows(JsAnswerException::class.java) { summaryUpload(mapOf("answer" to "SENT")) }.message)
    }

    @Test fun credentialsAreTheJsObjectAndNoAnswerThrows() {
        val answer = credentialAnswer(mapOf("rtm_token" to "rtm", "expires_in" to 60.0), "agora")
        assertEquals(buildJsonObject { put("rtm_token", "rtm"); put("expires_in", 60) }, answer.data)
        assertEquals("JS gave no credentials for agora.",
            assertThrows(JsAnswerException::class.java) { credentialAnswer(null, "agora") }.message)
    }

    @Test fun connectDataIsReadAndNoneMeansNone() {
        assertNull(connectRequest(null))
        val request = connectRequest(mapOf("providers" to listOf(
            mapOf("provider" to "agora", "provider_data" to mapOf("user_id" to 1001.0, "rtm_token" to "rtm")))))
        val agora = request?.providers?.single()
        assertEquals(CallingProvider.AGORA, agora?.provider)
        assertEquals(JsonPrimitive(1001), agora?.providerData?.get("user_id"))
        assertThrows(InvalidBackendDataException::class.java) { connectRequest(mapOf("providers" to "agora")) }
    }

    /** Stream's data crosses as Agora's does. Its user ID is text, and stays text. */
    @Test fun streamDataIsReadAsItIs() {
        val answer = credentialAnswer(mapOf("user_token" to "made-up-user-token"), "stream")
        assertEquals(buildJsonObject { put("user_token", "made-up-user-token") }, answer.data)
        val request = connectRequest(mapOf("providers" to listOf(
            mapOf("provider" to "agora", "provider_data" to mapOf("user_id" to 1001.0)),
            mapOf("provider" to "stream", "provider_data" to mapOf("api_key" to "made-up-api-key", "user_id" to "1001")))))
        assertEquals(listOf(CallingProvider.AGORA, CallingProvider.STREAM), request?.providers?.map { it.provider })
        assertEquals(JsonPrimitive("1001"), request?.providers?.last()?.providerData?.get("user_id"))
    }
}
