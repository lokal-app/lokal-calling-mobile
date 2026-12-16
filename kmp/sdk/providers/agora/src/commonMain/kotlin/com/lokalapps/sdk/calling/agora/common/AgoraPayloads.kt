package com.lokalapps.sdk.calling.agora.common

import com.lokalapps.sdk.calling.CallingSettings
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.MissingFieldException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

// Everything the backend sends or receives uses snake_case keys.

/** Backend connect data: what Agora needs to bring the user online. */
@Serializable
internal data class AgoraConnectPayload(
    @SerialName("app_id") val appId: String,
    /** The user's ID: the number Agora knows them by. Agora's servers (webhooks, the REST API) know users only by number. */
    @SerialName("user_id") val userId: UInt,
    @SerialName("rtm_token") val rtmToken: String,
    /** The Signaling user the backend sends from, such as "server". Optional: without it, the SDK hears only phones. */
    @SerialName("server_id") val serverId: String? = null,
) {
    fun configuration(settings: CallingSettings) =
        AgoraConnectionConfig(userId, AgoraCredentials(appId, rtmToken), AgoraSessionOptions(serverId = serverId).with(settings))
}

/** Backend call data. Without rtcToken, the media token is asked from the host when the call is answered. */
@Serializable
internal data class AgoraCallPayload(
    @SerialName("peer_id") val peer: UInt,
    @SerialName("channel_name") val channel: String,
    @SerialName("rtc_token") val rtcToken: String? = null,
) {
    /** The other user's ID, as text: how Signaling and the audio's callbacks name them. */
    val peerId: String get() = peer.toString()
}

/**
 * A call push's provider data: who is calling, the call's audio channel, and optionally the callee's audio token for
 * it. With the token, answering joins at once; without it, the app asks the host for one after the user answers.
 */
@Serializable
internal data class AgoraPushPayload(
    @SerialName("caller_id") val caller: UInt,
    @SerialName("channel_name") val channel: String,
    @SerialName("rtc_token") val rtcToken: String? = null,
) {
    init { require(channel.isNotBlank()) { "channel_name must not be blank" } }

    /** The caller's ID, as text: how Signaling names them. */
    val callerId: String get() = caller.toString()
}

/**
 * What Agora asks the host for: tokens for one user, one item each. Sent as
 * {"user_id": ..., "tokens": [{"scope": "signaling"}, {"scope": "media", "channel_name": ..., "call_id": ...}]}.
 */
@Serializable
internal data class AgoraTokenAsk(@SerialName("user_id") val userId: Long, val tokens: List<AgoraTokenRequest>)

/** One token in an [AgoraTokenAsk]. */
@Serializable
internal sealed interface AgoraTokenRequest {
    /** A new Signaling (RTM) token, answered with rtm_token. */
    @Serializable @SerialName("signaling")
    data object Signaling : AgoraTokenRequest

    /** An audio (RTC) token for one call's channel, answered with rtc_token. */
    @Serializable @SerialName("media")
    data class Media(@SerialName("channel_name") val channel: String, @SerialName("call_id") val callId: String) : AgoraTokenRequest
}

/** The host's answer to an [AgoraTokenRequest]. Each request reads only its own token; other keys are ignored. */
@Serializable
internal data class AgoraTokenAnswer(
    @SerialName("rtm_token") val rtmToken: String? = null,
    @SerialName("rtc_token") val rtcToken: String? = null,
) {
    fun tokenFor(request: AgoraTokenRequest): String? = when (request) {
        is AgoraTokenRequest.Signaling -> rtmToken
        is AgoraTokenRequest.Media -> rtcToken
    }?.takeIf { it.isNotBlank() }
}

/** Reads the backend's provider data for connect, call, push and token answers, and writes token requests. */
internal object AgoraPayloadReader {
    private val json = Json { ignoreUnknownKeys = true; classDiscriminator = "scope" }

    fun <T> read(serializer: KSerializer<T>, data: JsonObject): T = json.decodeFromJsonElement(serializer, data)

    fun write(ask: AgoraTokenAsk): JsonObject = json.encodeToJsonElement(ask).jsonObject

    /** Why a payload couldn't be read, for the app. The full payload and exception go to the log. */
    @OptIn(ExperimentalSerializationApi::class)
    fun problem(e: Exception) = when (e) {
        is MissingFieldException -> "missing ${e.missingFields.joinToString()}"
        is SerializationException -> "a field has the wrong type"
        // Our own checks, such as a blank caller_id.
        else -> e.message ?: "an invalid value"
    }
}
