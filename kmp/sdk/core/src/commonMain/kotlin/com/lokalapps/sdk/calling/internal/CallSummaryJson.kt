package com.lokalapps.sdk.calling.internal

import com.lokalapps.sdk.calling.CallMeasure
import com.lokalapps.sdk.calling.CallQuality
import com.lokalapps.sdk.calling.CallSummary
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

// A summary and a quality as JSON, for an app's analytics. Every key is always there: null says "not measured".

internal fun CallSummary.json(): JsonObject = buildJsonObject {
    put("call_id", callId); put("provider", provider.code); put("direction", direction.name)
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
    put("quality", quality?.json() ?: JsonNull)
    put("provider_stats", providerStats ?: JsonNull)
    put("timeline", buildJsonObject {
        putJsonArray("events") {
            timeline.events.forEach { event ->
                addJsonObject { put("at_millis", event.atMillis); put("type", event.type.name); put("audio_route", event.audioRoute?.name); put("value", event.value?.takeIf { it.isFinite() }) }
            }
        }
        putJsonArray("samples") {
            timeline.samples.forEach { sample ->
                addJsonObject {
                    put("at_millis", sample.atMillis); put("network_quality", sample.networkQuality?.name)
                    number("round_trip_millis", sample.roundTripMillis)
                    number("uplink_loss_percent", sample.uplinkLossPercent); number("downlink_loss_percent", sample.downlinkLossPercent)
                    number("send_kbps", sample.sendKbps); number("receive_kbps", sample.receiveKbps)
                    put("local_speaking", sample.localSpeaking); put("remote_speaking", sample.remoteSpeaking)
                }
            }
        }
        put("sample_interval_millis", timeline.sampleIntervalMillis)
    })
}

internal fun CallQuality.json(): JsonObject = buildJsonObject {
    put("local_talk_millis", localTalkMillis); put("remote_talk_millis", remoteTalkMillis)
    put("remote_audio_received", remoteAudioReceived)
    put("uplink_loss_percent", uplinkLossPercent.json()); put("downlink_loss_percent", downlinkLossPercent.json())
    put("round_trip_millis", roundTripMillis.json())
    number("send_kbps", sendKbps); number("receive_kbps", receiveKbps)
    put("bytes_sent", bytesSent); put("bytes_received", bytesReceived)
    put("worst_network_quality", worstNetworkQuality?.name); put("network_quality", networkQuality?.name)
    put("local_speaking", localSpeaking); put("remote_speaking", remoteSpeaking)
    putJsonArray("notes") { notes.sortedBy { it.ordinal }.forEach { add(JsonPrimitive(it.name)) } }
}

private fun CallMeasure?.json() = if (this == null) JsonNull else buildJsonObject {
    number("average", average); number("worst", worst); number("latest", latest)
}

/** JSON has no "not a number" and no infinity: such a value is written as null. */
private fun JsonObjectBuilder.number(key: String, value: Double?) = put(key, value?.takeIf { it.isFinite() })
