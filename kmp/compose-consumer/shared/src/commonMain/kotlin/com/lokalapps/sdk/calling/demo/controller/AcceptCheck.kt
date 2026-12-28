package com.lokalapps.sdk.calling.demo.controller

import com.lokalapps.sdk.calling.CallStep
import com.lokalapps.sdk.calling.CallStepHandler
import com.lokalapps.sdk.calling.CallStepMode
import com.lokalapps.sdk.calling.LokalCallingSdk
import com.lokalapps.sdk.calling.StepAnswer
import com.lokalapps.sdk.calling.demo.timeline.DemoTimeline
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonPrimitive

/** How the demo's step handler answers an accept. Never answering lets the SDK's timeout fail the call. */
internal enum class StepReply(val label: String) { GO("go"), STOP("stop"), NEVER("never"), THROW("throw") }

/** Seconds the step handler waits before it answers. 15 s is past the SDK's 10 s default timeout. */
internal val STEP_DELAYS = listOf(0, 3, 8, 15)

/**
 * The accept check as the tester set it. [handler]: whether the app has a call step handler at all. [mode] is the
 * backend's `call_step_mode`, which the next connect sends. [reply] and [delaySeconds] are the handler's answer.
 */
internal data class AcceptCheckChoice(
    val handler: Boolean = false, val mode: CallStepMode = CallStepMode.PARALLEL, val reply: StepReply = StepReply.GO, val delaySeconds: Int = 0,
)

/**
 * The demo backend's answer to a call step, as [choice] says. An accept waits the chosen delay, then says go or
 * stop, or throws. "Never" doesn't answer, so the SDK's timeout fails the call. A call that did not connect is only
 * noted: go.
 */
internal suspend fun answerStep(kind: CallStep.Kind, choice: AcceptCheckChoice, wait: suspend (Long) -> Unit = { delay(it) }): StepAnswer {
    if (kind == CallStep.Kind.NOT_CONNECTED) return StepAnswer.GO
    if (choice.reply == StepReply.NEVER) awaitCancellation()
    if (choice.delaySeconds > 0) wait(choice.delaySeconds * 1_000L)
    return when (choice.reply) {
        StepReply.STOP -> StepAnswer.STOP
        StepReply.THROW -> error("The backend failed to check the accept (test switch).")
        else -> StepAnswer.GO
    }
}

/** The app's call step handler and the backend's `call_step_mode`, with the switches that test them. */
class AcceptCheck internal constructor(private val session: DemoSession) {
    private val chosen = MutableStateFlow(AcceptCheckChoice())
    internal val choice: StateFlow<AcceptCheckChoice> = chosen.asStateFlow()

    private val handler = CallStepHandler { step ->
        val now = chosen.value
        val plan = if (step.kind == CallStep.Kind.ACCEPT) "${now.reply.label} after ${now.delaySeconds} s" else "noted"
        DemoTimeline.answer("call step ${step.kind}", JsonPrimitive(plan), true, step.call.callId)
        answerStep(step.kind, now)
    }

    internal fun set(choice: AcceptCheckChoice) {
        val before = chosen.value
        chosen.value = choice
        session.stepMode.value = choice.mode
        if (choice.mode != before.mode) session.documents.stepModeChanged(choice.mode.code)
        if (choice.handler != before.handler) {
            LokalCallingSdk.setCallStepHandler(handler.takeIf { choice.handler })
            DemoTimeline.command("setCallStepHandler(${if (choice.handler) "handler" else "null"})", null, JsonPrimitive(choice.handler))
        }
        if (choice.mode != before.mode) DemoTimeline.answer("backend's call_step_mode", JsonPrimitive("${choice.mode.code}, from the next connect"), true)
    }
}
