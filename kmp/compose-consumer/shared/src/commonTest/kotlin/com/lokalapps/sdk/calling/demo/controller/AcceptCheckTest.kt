package com.lokalapps.sdk.calling.demo.controller

import com.lokalapps.sdk.calling.CallStep
import com.lokalapps.sdk.calling.StepAnswer
import com.lokalapps.sdk.calling.demo.backend.withStepMode
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class AcceptCheckTest {
    @Test fun anAcceptIsAnsweredAsChosenAfterTheChosenWait() = runTest {
        val waits = mutableListOf<Long>()
        assertEquals(StepAnswer.GO, answerStep(CallStep.Kind.ACCEPT, AcceptCheckChoice(reply = StepReply.GO)) { waits += it })
        assertEquals(emptyList(), waits)
        assertEquals(StepAnswer.STOP, answerStep(CallStep.Kind.ACCEPT, AcceptCheckChoice(reply = StepReply.STOP, delaySeconds = 3)) { waits += it })
        assertEquals(listOf(3_000L), waits)
    }

    @Test fun aThrowComesAfterTheWaitAndNeverDoesNotAnswer() = runTest {
        val waits = mutableListOf<Long>()
        assertFailsWith<IllegalStateException> { answerStep(CallStep.Kind.ACCEPT, AcceptCheckChoice(reply = StepReply.THROW, delaySeconds = 8)) { waits += it } }
        assertEquals(listOf(8_000L), waits)
        assertNull(withTimeoutOrNull(60_000) { answerStep(CallStep.Kind.ACCEPT, AcceptCheckChoice(reply = StepReply.NEVER)) })
    }

    @Test fun aCallThatDidNotConnectIsOnlyNoted() = runTest {
        assertEquals(StepAnswer.GO, answerStep(CallStep.Kind.NOT_CONNECTED, AcceptCheckChoice(reply = StepReply.NEVER, delaySeconds = 15)) { error("no wait") })
    }

    @Test fun theConnectDataCarriesTheStepModeUnlessItNamesOne() {
        val plain = Json.parseToJsonElement("""{"settings":{"incoming_call_ring_timeout_millis":30000},"providers":[]}""").jsonObject
        val settings = withStepMode(plain, "sequential").getValue("settings").jsonObject
        assertEquals("sequential", settings.getValue("call_step_mode").jsonPrimitive.content)
        assertEquals("30000", settings.getValue("incoming_call_ring_timeout_millis").jsonPrimitive.content)
        // A document with no settings gets them. One that names a mode keeps it.
        assertEquals("parallel", withStepMode(Json.parseToJsonElement("{}").jsonObject, "parallel").getValue("settings").jsonObject.getValue("call_step_mode").jsonPrimitive.content)
        val edited = Json.parseToJsonElement("""{"settings":{"call_step_mode":"parallel"}}""").jsonObject
        assertEquals(edited, withStepMode(edited, "sequential"))
    }
}
