package com.lokalapps.sdk.calling.demo.controller

import com.lokalapps.sdk.calling.CallSummaryUpload
import com.lokalapps.sdk.calling.CallSummaryUploader
import com.lokalapps.sdk.calling.LokalCallingSdk
import com.lokalapps.sdk.calling.demo.timeline.DemoTimeline
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** How the demo's backend answers a call summary. Throwing is an uploader that fails, which the SDK takes as try later. */
internal enum class UploadReply(val label: String) { SENT("sent"), TRY_LATER("try later"), GIVE_UP("give up"), THROW("throw") }

/**
 * The upload as the tester set it. [uploader]: whether the app has a call summary uploader at all. [samples] is the
 * backend's `call_summary_max_samples`, which the next connect sends.
 */
internal data class SummaryUploadChoice(val uploader: Boolean = true, val reply: UploadReply = UploadReply.SENT, val samples: Int = 0)

/** The sample limits the tester can pick: none, a few to see a call thinned, and all a call can have. */
internal val SAMPLE_LIMITS = listOf(0, 5, 60, 720)

/** One time the SDK gave the uploader a summary, and what the demo's backend answered. */
internal data class UploadTry(val callId: String, val userId: String?, val reply: UploadReply, val samples: Int? = null, val samplesIncluded: Boolean? = null)

/** What a try's summary carried: its samples, or that they were left out. */
internal fun UploadTry.samplesText(): String = when (samplesIncluded) {
    true -> "$samples ${if (samples == 1) "sample" else "samples"}"
    false -> "samples left out"
    null -> "samples unknown"
}

/** The demo backend's answer to an upload, as [reply] says. */
internal fun answerUpload(reply: UploadReply): CallSummaryUpload = when (reply) {
    UploadReply.SENT -> CallSummaryUpload.SENT
    UploadReply.TRY_LATER -> CallSummaryUpload.TRY_LATER
    UploadReply.GIVE_UP -> CallSummaryUpload.GIVE_UP
    UploadReply.THROW -> error("The backend failed to take the call summary (test switch).")
}

/** The call and the user a summary's JSON names. The call is "unknown" for text that can't be read. */
internal fun uploadTry(summaryJson: String, reply: UploadReply): UploadTry {
    val json = runCatching { Json.parseToJsonElement(summaryJson).jsonObject }.getOrNull()
    val timeline = json?.get("timeline") as? JsonObject
    return UploadTry(json?.get("call_id")?.jsonPrimitive?.contentOrNull ?: "unknown", json?.get("user_id")?.jsonPrimitive?.contentOrNull, reply,
        samples = (timeline?.get("samples") as? JsonArray)?.size, samplesIncluded = (timeline?.get("samples_included") as? JsonPrimitive)?.booleanOrNull)
}

/**
 * The app's call summary uploader, with the switches that test it. The demo has no backend, so the uploader sends
 * nothing: it answers as the tester chose, and shows each try in the timeline and on the Call options page.
 */
class SummaryUpload internal constructor(private val session: DemoSession) {
    private val chosen = MutableStateFlow(SummaryUploadChoice())
    internal val choice: StateFlow<SummaryUploadChoice> = chosen.asStateFlow()
    private val made = MutableStateFlow<List<UploadTry>>(emptyList())
    /** The latest tries, newest first. */
    internal val tries: StateFlow<List<UploadTry>> = made.asStateFlow()

    private val uploader = CallSummaryUploader { summaryJson ->
        val now = uploadTry(summaryJson, chosen.value.reply)
        made.update { (listOf(now) + it).take(KEPT_TRIES) }
        DemoTimeline.answer("call summary upload", JsonPrimitive("${now.reply.label}, user_id=${now.userId}, ${now.samplesText()}"), now.reply == UploadReply.SENT, callId = now.callId)
        answerUpload(now.reply)
    }

    // Set at startup, as an app does, so a summary that waited is handed over at once.
    init { LokalCallingSdk.setCallSummaryUploader(uploader) }

    internal fun set(choice: SummaryUploadChoice) {
        val before = chosen.value
        chosen.value = choice
        session.summarySamples.value = choice.samples
        if (choice.samples != before.samples) DemoTimeline.answer("backend's call_summary_max_samples", JsonPrimitive("${choice.samples}, from the next connect"), true)
        if (choice.uploader != before.uploader) {
            LokalCallingSdk.setCallSummaryUploader(uploader.takeIf { choice.uploader })
            DemoTimeline.command("setCallSummaryUploader(${if (choice.uploader) "uploader" else "null"})", null, JsonPrimitive(choice.uploader))
        }
    }

    private companion object { const val KEPT_TRIES = 8 }
}
