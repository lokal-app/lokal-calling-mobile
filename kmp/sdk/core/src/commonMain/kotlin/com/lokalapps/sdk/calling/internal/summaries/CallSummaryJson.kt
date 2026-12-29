package com.lokalapps.sdk.calling.internal.summaries

import com.lokalapps.sdk.calling.CallMeasure
import com.lokalapps.sdk.calling.CallQuality
import com.lokalapps.sdk.calling.CallSummary
import com.lokalapps.sdk.calling.CallTimelineEvent
import com.lokalapps.sdk.calling.CallTimelineEventType
import com.lokalapps.sdk.calling.metadata.m_core.SdkInfo
import kotlin.math.round
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

// A summary and a quality as JSON, for an app's analytics. In the summary and its quality every key is always there:
// null says "not measured". A sample leaves a null key out, as there are many of them. An event keeps
// what it carries beyond its time and type in `data`, whose keys depend on the type. Numbers with a
// fraction are rounded to two decimals.

/** The JSON's shape. It goes up when a key is removed or changes its meaning, not when one is added. */
internal const val SUMMARY_SCHEMA_VERSION = 1

internal fun CallSummary.json(): JsonObject = buildJsonObject {
    put("schema_version", SUMMARY_SCHEMA_VERSION); put("sdk_version", SdkInfo.version); put("platform", summaryPlatform)
    put("call_id", callId); put("provider", provider.code); put("user_id", userId); put("direction", direction.name)
    put("connected", connected); put("duration_seconds", durationSeconds)
    put("time_to_ring_millis", timeToRingMillis); put("time_to_connect_millis", timeToConnectMillis); put("ring_millis", ringMillis)
    put("end_reason", endReason?.name); put("ended_in", endedIn.name)
    put("error", error?.let { error ->
        buildJsonObject { put("code", error.code.name); put("message", error.message); put("provider_code", error.providerCode) }
    } ?: JsonNull)
    put("reconnect_count", reconnectCount); put("reconnect_millis", reconnectMillis); put("longest_reconnect_millis", longestReconnectMillis)
    put("mute_count", muteCount); put("muted_millis", mutedMillis); put("hold_count", holdCount); put("held_millis", heldMillis)
    put("audio_route", audioRoute.name); put("audio_route_changes", audioRouteChanges); put("from_push", fromPush)
    put("started_at_epoch_millis", startedAtEpochMillis); put("ended_at_epoch_millis", endedAtEpochMillis)
    put("quality", quality?.json(live = false) ?: JsonNull)
    put("provider_stats", providerStats?.rounded() ?: JsonNull)
    put("timeline", buildJsonObject {
        putJsonArray("events") {
            timeline.events.forEach { event ->
                addJsonObject {
                    put("at_millis", event.atMillis); put("type", event.type.name)
                    event.data()?.let { put("data", it) }
                }
            }
        }
        putJsonArray("samples") {
            timeline.samples.forEach { sample ->
                addJsonObject {
                    put("at_millis", sample.atMillis)
                    sample.networkQuality?.let { put("network_quality", it.name) }
                    measured("round_trip_millis", sample.roundTripMillis)
                    measured("uplink_loss_percent", sample.uplinkLossPercent); measured("downlink_loss_percent", sample.downlinkLossPercent)
                    measured("send_kbps", sample.sendKbps); measured("receive_kbps", sample.receiveKbps)
                    sample.localSpeaking?.let { put("local_speaking", it) }; sample.remoteSpeaking?.let { put("remote_speaking", it) }
                }
            }
        }
        put("sample_interval_millis", timeline.sampleIntervalMillis)
        put("samples_included", timeline.samplesIncluded)
    })
}

/** [live]: the call is in progress. Who is speaking now is left out of a finished call's quality, where it is always null. */
internal fun CallQuality.json(live: Boolean = true): JsonObject = buildJsonObject {
    put("local_talk_millis", localTalkMillis); put("remote_talk_millis", remoteTalkMillis)
    put("remote_audio_received", remoteAudioReceived)
    put("uplink_loss_percent", uplinkLossPercent.json()); put("downlink_loss_percent", downlinkLossPercent.json())
    put("round_trip_millis", roundTripMillis.json())
    number("send_kbps", sendKbps); number("receive_kbps", receiveKbps)
    put("bytes_sent", bytesSent); put("bytes_received", bytesReceived)
    put("worst_network_quality", worstNetworkQuality?.name); put("network_quality", networkQuality?.name)
    if (live) { put("local_speaking", localSpeaking); put("remote_speaking", remoteSpeaking) }
    putJsonArray("notes") { notes.sortedBy { it.ordinal }.forEach { add(JsonPrimitive(it.name)) } }
}

private fun CallMeasure?.json() = if (this == null) JsonNull else buildJsonObject {
    number("average", average); number("worst", worst); number("latest", latest)
}

/**
 * What an event carries beyond its time and type, with keys that depend on the type and name their unit. Null for a
 * type that carries nothing, which then has no `data` key.
 */
private fun CallTimelineEvent.data(): JsonObject? {
    val number = when (type) {
        CallTimelineEventType.HIGH_LOSS -> "percent"
        CallTimelineEventType.LOSS_NORMAL -> "worst_percent"
        CallTimelineEventType.HIGH_DELAY, CallTimelineEventType.SLOW_CONNECT -> "millis"
        CallTimelineEventType.DELAY_NORMAL -> "worst_millis"
        else -> "value"
    }
    val data = buildJsonObject {
        audioRoute?.let { put("audio_route", it.name) }
        measured(number, value)
        direction?.let { put("direction", it.name) }
    }
    return data.takeIf { it.isNotEmpty() }
}

/** JSON has no "not a number" and no infinity: such a value is written as null. */
private fun JsonObjectBuilder.number(key: String, value: Double?) = put(key, value?.takeIf { it.isFinite() }?.twoDecimals())

/** As [number], for an event or a sample: a value that isn't there leaves its key out. */
private fun JsonObjectBuilder.measured(key: String, value: Double?) { value?.takeIf { it.isFinite() }?.let { put(key, it.twoDecimals()) } }

private fun Double.twoDecimals(): Double = round(this * 100) / 100

/** The provider's own numbers, each with a fraction rounded as the SDK's are. */
private fun JsonObject.rounded(): JsonObject = JsonObject(mapValues { (_, value) -> value.rounded() })

private fun JsonElement.rounded(): JsonElement = when (this) {
    is JsonObject -> rounded()
    is JsonArray -> JsonArray(map { it.rounded() })
    // A number that isn't finite has no JSON form, so it becomes null, as everywhere else in the summary.
    is JsonPrimitive ->
        if (isString || longOrNull != null) this
        else doubleOrNull?.let { if (it.isFinite()) JsonPrimitive(it.twoDecimals()) else JsonNull } ?: this
}
