package com.lokalapps.sdk.calling.demo.presentation

import com.lokalapps.sdk.calling.CallMeasure
import com.lokalapps.sdk.calling.CallQuality
import com.lokalapps.sdk.calling.CallQualityNote
import com.lokalapps.sdk.calling.CallSummary
import com.lokalapps.sdk.calling.demo.sdk.logJson
import com.lokalapps.sdk.calling.demo.sdk.toJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.math.roundToLong

private val prettyJson = Json { prettyPrint = true }

/** The same JSON with each fraction cut to two places, to fit a phone's width. Copy still gives the full numbers. */
internal fun JsonElement.shortNumbers(): JsonElement = when (this) {
    is JsonObject -> JsonObject(mapValues { it.value.shortNumbers() })
    is JsonArray -> JsonArray(map { it.shortNumbers() })
    is JsonPrimitive -> doubleOrNull?.takeIf { !isString && longOrNull == null }?.let { JsonPrimitive((it * 100).roundToLong() / 100.0) } ?: this
    else -> this
}

/** How a finished call went, which picks the summary's colour. */
internal enum class SummaryOutcome { ENDED, NOT_CONNECTED, FAILED }

/** One number of a finished call, in words: "Time to ring", "471 ms". */
internal data class SummaryFact(val label: String, val value: String)

/** Why a call failed. [providerCode] is the provider's own code, if it gave one. */
internal data class SummaryError(val code: String, val message: String, val providerCode: String?)

/**
 * A finished call's summary as the demo shows it. [title] and [subtitle] are the bar under the pages. The page adds
 * the [facts] (the four main times first) and the [error], and then the [rows]: each field of the SDK's [CallSummary] under the name the SDK
 * gives it, so that part reads like the object an app gets. [raw] is that object as text, for copying.
 */
internal data class CallSummaryView(
    val outcome: SummaryOutcome,
    val title: String,
    val subtitle: String,
    val callId: String,
    val facts: List<SummaryFact>,
    val error: SummaryError?,
    val rows: List<Pair<String, String>>,
    val raw: String,
    /** The page's groups of values, each with its explanation. */
    val sections: List<SummarySection> = emptyList(),
    /** What happened and when, from the call's start to its end. */
    val timeline: List<TimelineStep> = emptyList(),
    /** The provider's own numbers, as JSON with a key on each line, or null when it gave none. */
    val providerStats: String? = null,
    /** Each key of the provider's own numbers with its meaning, or with null when the guides don't list it. */
    val providerKeys: List<Pair<String, String?>> = emptyList(),
    /** The summary as the JSON the demo logs, for copying. The comparing script reads this form. */
    val json: String = "",
    /** The summary as the SDK's own `toJson()` wrote it, for the "From the SDK" card. Null when it could not be read. */
    val sdkJson: JsonObject? = null,
)

/** This summary for the screen. [providerName] is the provider's name as the demo shows it. */
internal fun CallSummary.view(providerName: String): CallSummaryView = summaryView(
    providerName, direction.toString(), callId, timeToRingMillis, timeToConnectMillis, reconnectCount, reconnectMillis, durationSeconds,
    endReason?.toString(), error?.let { SummaryError(it.code.toString(), it.message, it.providerCode) },
    more = listOf(
        SummaryFact("Rang for", ringMillis?.let(::millisText) ?: "Never rang"),
        SummaryFact("Ended at step", endedIn.toString()),
        SummaryFact("Muted", countAndTime(muteCount, mutedMillis)),
        SummaryFact("On hold", countAndTime(holdCount, heldMillis)),
        SummaryFact("Sound at the end", audioRoute.toString().lowercase().replaceFirstChar { it.uppercase() } + if (audioRouteChanges == 0) "" else " · $audioRouteChanges ${if (audioRouteChanges == 1) "change" else "changes"}"),
        SummaryFact("Longest reconnect", if (reconnectCount == 0) "None" else millisText(longestReconnectMillis)),
    ) + listOfNotNull(SummaryFact("Woken by push", if (fromPush) "Yes" else "No").takeIf { direction == com.lokalapps.sdk.calling.CallDirection.INCOMING }) +
        qualityFacts(quality),
    rows = listOf(
        "callId" to callId,
        "provider" to provider.toString(),
        "direction" to direction.toString(),
        "timeToRingMillis" to timeToRingMillis.toString(),
        "timeToConnectMillis" to timeToConnectMillis.toString(),
        "connected" to connected.toString(),
        "reconnectCount" to reconnectCount.toString(),
        "reconnectMillis" to reconnectMillis.toString(),
        "durationSeconds" to durationSeconds.toString(),
        "endReason" to endReason.toString(),
        "error" to error.toString(),
        "ringMillis" to ringMillis.toString(),
        "endedIn" to endedIn.toString(),
        "muteCount" to muteCount.toString(),
        "mutedMillis" to mutedMillis.toString(),
        "holdCount" to holdCount.toString(),
        "heldMillis" to heldMillis.toString(),
        "audioRoute" to audioRoute.toString(),
        "audioRouteChanges" to audioRouteChanges.toString(),
        "longestReconnectMillis" to longestReconnectMillis.toString(),
        "fromPush" to fromPush.toString(),
        "startedAtEpochMillis" to startedAtEpochMillis.toString(),
        "endedAtEpochMillis" to endedAtEpochMillis.toString(),
        "quality" to quality.toString(),
        "providerStats" to providerStats.toString(),
    ),
    raw = toString(),
).copy(sections = sections(providerName), timeline = timelineSteps(), providerKeys = providerKeys(providerStats), providerStats = providerStats?.let { prettyJson.encodeToString(JsonElement.serializer(), it.shortNumbers()) }, json = logJson().toString(), sdkJson = runCatching { Json.parseToJsonElement(toJson()) as? JsonObject }.getOrNull())

/** The view of a summary, from its plain values. A call connected when it has a time to connect. */
internal fun summaryView(
    providerName: String, direction: String, callId: String, timeToRingMillis: Long?, timeToConnectMillis: Long?, reconnectCount: Int,
    reconnectMillis: Long, durationSeconds: Int, endReason: String?, error: SummaryError?, more: List<SummaryFact> = emptyList(),
    rows: List<Pair<String, String>> = emptyList(), raw: String = "",
): CallSummaryView {
    val outcome = when {
        error != null -> SummaryOutcome.FAILED
        timeToConnectMillis != null -> SummaryOutcome.ENDED
        else -> SummaryOutcome.NOT_CONNECTED
    }
    return CallSummaryView(
        outcome = outcome,
        title = when (outcome) {
            SummaryOutcome.FAILED -> "Call failed"
            SummaryOutcome.ENDED -> "Call ended · ${callLength(durationSeconds)}"
            SummaryOutcome.NOT_CONNECTED -> "Call not connected"
        },
        subtitle = listOf(providerName, direction.lowercase().replaceFirstChar { it.uppercase() }, error?.code ?: endReason ?: "No reason").joinToString(" · "),
        callId = callId,
        facts = listOf(
            SummaryFact("Time to ring", timeToRingMillis?.let(::millisText) ?: "None"),
            SummaryFact("Time to connect", timeToConnectMillis?.let(::millisText) ?: "Never connected"),
            SummaryFact("In call", callLength(durationSeconds)),
            SummaryFact("Reconnects", countAndTime(reconnectCount, reconnectMillis)),
        ) + more,
        error = error, rows = rows, raw = raw,
    )
}

/** The other person's talk time, in words that say how far to trust it. */
internal fun theirTalkText(millis: Long, notes: Set<CallQualityNote>) = when {
    CallQualityNote.REMOTE_TALK_BY_VOLUME in notes -> "About ${millisText(millis)}, by volume"
    CallQualityNote.SPEECH_BY_SERVER in notes -> "${millisText(millis)}, as the server heard it"
    else -> millisText(millis)
}

/** What the provider measured, in words. Only what it did measure; nothing for a call it measured nothing of. */
internal fun qualityFacts(quality: CallQuality?): List<SummaryFact> = if (quality == null) emptyList() else listOfNotNull(
    quality.localTalkMillis?.let { SummaryFact("You spoke", millisText(it) + if (CallQualityNote.SPEECH_BY_SERVER in quality.notes) ", as the server heard it" else "") },
    // The quality's own notes say how the provider measured: the labels follow them, not the provider's name.
    quality.remoteTalkMillis?.let { SummaryFact("They spoke", theirTalkText(it, quality.notes)) },
    quality.remoteAudioReceived?.let { SummaryFact("Their sound arrived", if (it) "Yes" else "No") },
    quality.uplinkLossPercent?.let { SummaryFact("Loss sending", percentText(it)) },
    quality.downlinkLossPercent?.let { SummaryFact(if (CallQualityNote.RECEIVE_LOSS_INCLUDES_SENDER in quality.notes) "Loss receiving, with their network" else "Loss receiving", percentText(it)) },
    quality.roundTripMillis?.let { SummaryFact("Network delay", "${it.average.rounded()} ms · worst ${it.worst.rounded()} ms") },
    quality.sendKbps?.let { sent -> quality.receiveKbps?.let { SummaryFact("Bitrate", "${sent.rounded()} kbps up · ${it.rounded()} down") } },
    quality.worstNetworkQuality?.let { SummaryFact("Network at worst", it.toString().lowercase().replaceFirstChar { c -> c.uppercase() }) },
)

/** A loss as "1.5% · worst 7%". */
internal fun percentText(measure: CallMeasure): String = "${measure.average.rounded()}% · worst ${measure.worst.rounded()}%"

/** A number to one decimal place, without a trailing ".0": 1.5, 7, 0.3. */
internal fun Double.rounded(): String {
    val tenths = kotlin.math.round(this * 10).toLong()
    return if (tenths % 10 == 0L) "${tenths / 10}" else "${tenths / 10}.${kotlin.math.abs(tenths % 10)}"
}

/** A count with its time in all, as "2 · 3.4 s in all", or "0" for none. */
internal fun countAndTime(count: Int, millis: Long): String = if (count == 0) "0" else "$count · ${millisText(millis)} in all"

/** Seconds as "45 s" or "2 min 5 s". */
internal fun callLength(seconds: Int): String = if (seconds < 60) "$seconds s" else "${seconds / 60} min ${seconds % 60} s"

/** Milliseconds as "471 ms" under a second, and as "13.2 s" from there. */
internal fun millisText(millis: Long): String {
    if (millis < 1000) return "$millis ms"
    val tenths = (millis + 50) / 100
    return "${tenths / 10}.${tenths % 10} s"
}
