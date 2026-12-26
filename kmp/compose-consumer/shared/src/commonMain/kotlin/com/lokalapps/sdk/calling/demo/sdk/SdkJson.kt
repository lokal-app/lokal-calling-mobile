package com.lokalapps.sdk.calling.demo.sdk

import com.lokalapps.sdk.calling.*
import kotlinx.serialization.json.*

// SDK values as JSON, exactly as the SDK gave them, for the timeline and raw panels.

internal fun CallingError.toJson() = buildJsonObject {
    put("code", code.name); put("message", message); put("provider_code", providerCode)
}

internal fun CommandResult.toJson() = when (this) {
    CommandResult.Accepted -> buildJsonObject { put("result", "Accepted") }
    is CommandResult.Rejected -> buildJsonObject { put("result", "Rejected"); put("error", error.toJson()) }
}

internal fun ProviderOutcome.toJson() = when (this) {
    is ProviderOutcome.Failed -> buildJsonObject { put("outcome", "Failed"); put("error", error.toJson()) }
    else -> buildJsonObject { put("outcome", this@toJson.toString()) }
}

internal fun ConnectResult.toJson() = when (this) {
    is ConnectResult.NoData -> buildJsonObject { put("result", "NoData"); put("error", error.toJson()) }
    is ConnectResult.Applied -> buildJsonObject {
        put("result", "Applied")
        putJsonObject("providers") { providers.forEach { (provider, outcome) -> put(provider.code, outcome.toJson()) } }
    }
}

/** Why [this] connect didn't fully work: no data, or the first provider that failed. Null if it did. */
internal val ConnectResult.error: CallingError? get() = when (this) {
    is ConnectResult.NoData -> error
    is ConnectResult.Applied -> providers.values.filterIsInstance<ProviderOutcome.Failed>().firstOrNull()?.error
}

/** What the demo's backend sends for a call. The app passes it to `LokalCallingSdk.call`. */
internal fun backendCall(callId: String, provider: CallingProvider, data: JsonObject, metadata: JsonObject? = null) = buildJsonObject {
    put("call_id", callId); put("provider", provider.code); put("call_type", CallType.AUDIO.code); put("provider_data", data); metadata?.let { put("metadata", it) }
}

internal fun ConnectRequest.toJson() = buildJsonObject {
    putJsonArray("providers") {
        providers.forEach { add(buildJsonObject { put("provider", it.provider.code); put("provider_data", it.providerData) }) }
    }
}

/** The SDK's own [CredentialRequest.toJson], as an object for the panels. */
internal fun CredentialRequest.toJsonObject() = Json.parseToJsonElement(toJson()).jsonObject

/** The event's type, written out: a release build renames classes, so a class's own name can't be shown. */
internal val CallingEvent.typeName: String get() = when (this) {
    is CallingEvent.IncomingCall -> "IncomingCall"
    is CallingEvent.OutgoingCall -> "OutgoingCall"
    is CallingEvent.CallConnected -> "CallConnected"
    is CallingEvent.CallEnded -> "CallEnded"
    is CallingEvent.CallFailed -> "CallFailed"
}

internal fun CallingEvent.toJson() = buildJsonObject {
    put("type", typeName)
    put("call_id", callId); put("provider", call.provider.code); put("call_type", context.callType.code)
    put("provider_data", call.providerData); put("metadata", metadata ?: JsonNull)
    if (this@toJson is CallingEvent.IncomingCall) put("caller", caller.toJson())
    when (val event = this@toJson) {
        is CallingEvent.CallEnded -> { put("reason", event.reason.name); put("duration_seconds", event.durationSeconds) }
        is CallingEvent.CallFailed -> { put("error", event.error.toJson()); put("duration_seconds", event.durationSeconds) }
        else -> Unit
    }
}

internal fun CallContext.toJson() = buildJsonObject {
    put("call_id", callId); put("provider", call.provider.code); put("call_type", callType.code)
    put("provider_data", call.providerData); put("metadata", metadata ?: JsonNull)
}

internal fun CallState.toJson() = buildJsonObject {
    when (val status = status) {
        CallStatus.Idle -> put("status", "Idle")
        is CallStatus.Ongoing -> { put("status", "Ongoing"); put("phase", status.phase.name) }
        is CallStatus.Ended -> { put("status", "Ended"); put("reason", status.reason.name) }
        is CallStatus.Failed -> { put("status", "Failed"); put("error", status.error.toJson()) }
    }
    put("microphone_muted", microphoneMuted); put("connected_at_millis", connectedAtMillis)
    put("peer", peer.name)
    put("audio_route", audioRoute.name)
    put("audio_devices", buildJsonArray { audioDevices.forEach { add(it.name?.let { name -> "${it.route.name} ($name)" } ?: it.route.name) } })
}

internal fun Caller.toJson() = buildJsonObject { put("name", name); put("image_url", imageUrl) }

internal fun ProviderConnection.toJson() = buildJsonObject {
    put("state", state.name); put("error", error?.toJson() ?: JsonNull)
}

private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

/** JSON indented for reading in a code block. */
internal fun JsonElement.pretty(): String = prettyJson.encodeToString(JsonElement.serializer(), this)

/**
 * A finished call's summary as JSON, for `tools/compare_call.py`, which reads it from both phones' logs. The
 * samples are left out: a long call's would not fit a log line. Their count is kept. The SDK's own
 * `CallSummary.toJson()` has every sample, so this one has another name.
 */
internal fun CallSummary.logJson() = buildJsonObject {
    put("call_id", callId); put("provider", provider.toString()); put("direction", direction.name)
    put("connected", connected); put("duration_seconds", durationSeconds)
    put("time_to_ring_millis", timeToRingMillis); put("time_to_connect_millis", timeToConnectMillis); put("ring_millis", ringMillis)
    put("end_reason", endReason?.name); put("error", error?.code?.name); put("ended_in", endedIn.name)
    put("reconnect_count", reconnectCount); put("reconnect_millis", reconnectMillis); put("longest_reconnect_millis", longestReconnectMillis)
    put("mute_count", muteCount); put("muted_millis", mutedMillis); put("hold_count", holdCount); put("held_millis", heldMillis)
    put("audio_route", audioRoute.name); put("audio_route_changes", audioRouteChanges); put("from_push", fromPush)
    put("started_at_epoch_millis", startedAtEpochMillis); put("ended_at_epoch_millis", endedAtEpochMillis)
    quality?.let { q ->
        putJsonObject("quality") {
            put("local_talk_millis", q.localTalkMillis); put("remote_talk_millis", q.remoteTalkMillis)
            put("remote_audio_received", q.remoteAudioReceived)
            q.uplinkLossPercent?.let { put("uplink_loss_percent", it.toJson()) }
            q.downlinkLossPercent?.let { put("downlink_loss_percent", it.toJson()) }
            q.roundTripMillis?.let { put("round_trip_millis", it.toJson()) }
            put("send_kbps", q.sendKbps); put("receive_kbps", q.receiveKbps)
            put("bytes_sent", q.bytesSent); put("bytes_received", q.bytesReceived)
            put("worst_network_quality", q.worstNetworkQuality?.name)
            putJsonArray("notes") { q.notes.forEach { add(it.name) } }
        }
    }
    providerStats?.let { put("provider_stats", it) }
    putJsonArray("events") {
        timeline.events.forEach { event -> addJsonObject { put("at_millis", event.atMillis); put("type", event.type.name); event.audioRoute?.let { put("audio_route", it.name) }; event.value?.let { put("value", it) } } }
    }
    put("sample_count", timeline.samples.size); put("sample_interval_millis", timeline.sampleIntervalMillis)
}

private fun CallMeasure.toJson() = buildJsonObject { put("average", average); put("worst", worst) }
