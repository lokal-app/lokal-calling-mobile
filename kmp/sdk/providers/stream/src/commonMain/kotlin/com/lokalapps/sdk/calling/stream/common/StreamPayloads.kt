package com.lokalapps.sdk.calling.stream.common

import com.lokalapps.sdk.calling.CallType
import com.lokalapps.sdk.calling.Caller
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
// These shapes are provisional: the backend team hasn't agreed to them yet.

/** Backend connect data: what Stream needs to bring the user online. */
@Serializable
internal data class StreamConnectPayload(
    @SerialName("api_key") val apiKey: String,
    @SerialName("user_id") val userId: String,
    @SerialName("user_token") val userToken: String,
    /** The Stream user the backend sends its own messages as: it can end a call. Null: none. */
    @SerialName("server_id") val serverId: String? = null,
    /**
     * The caller's audio joins while its call rings, so the two phones hear each other sooner after the answer.
     * Stream then counts the caller as in the call from the ring on. Off unless the backend turns it on.
     */
    @SerialName("join_while_ringing") val joinWhileRinging: Boolean = false,
)

/** Backend call data: who to ring. The call's ID in Stream is the call's own ID. */
@Serializable
internal data class StreamCallPayload(
    @SerialName("peer_id") val peerId: String,
    /** Stream's call type, which holds the call's settings and permissions in Stream's dashboard. */
    @SerialName("stream_call_type") val streamCallType: String = DEFAULT_STREAM_CALL_TYPE,
)

/** An incoming call's provider data, built from Stream's ring event. */
@Serializable
internal data class StreamIncomingPayload(
    @SerialName("caller_id") val callerId: String,
    @SerialName("stream_call_type") val streamCallType: String = DEFAULT_STREAM_CALL_TYPE,
)

/** What the caller's phone stores on the Stream call, for the other phone to read with the ring. */
@Serializable
internal data class StreamCallCustom(
    val metadata: JsonObject? = null,
    @SerialName("call_type") val callType: String = CallType.AUDIO.code,
    val title: String? = null,
    @SerialName("image_url") val imageUrl: String? = null,
) {
    val caller: Caller get() = Caller(title, imageUrl)
}

/**
 * A message one phone sends the other during a call, as a custom event on the Stream call.
 * Its text is in [StreamCallMessageType]. Unknown keys and types are ignored, so newer phones can say more.
 */
@Serializable
internal data class StreamCallMessage(val type: String)

/**
 * The backend's message, the same as it sends with Agora: a call part and a part for the app, both optional.
 * It is the custom data of an event the backend's own user sends on the call.
 */
@Serializable
internal data class StreamBackendMessage(
    @SerialName("lokal_calling") val call: StreamBackendCall? = null,
    /** Passed on to the app unread. */
    val app: JsonObject? = null,
)

/** The call part. Only [action] "end" counts. Agora's other keys, such as `channel_name`, are ignored. */
@Serializable
internal data class StreamBackendCall(@SerialName("call_id") val callId: String, val action: String)

/** The one action the backend may send. */
internal const val STREAM_BACKEND_END = "end"

internal object StreamCallMessageType {
    /** The callee's phone is ringing. */
    const val RINGING = "ringing"
    /** The sender put the call on hold: no sound either way until it resumes. */
    const val HOLD = "hold"
    /** The sender took the call off hold. */
    const val RESUME = "resume"
    /** The backend ended the call on the sender's phone. The other phone may have missed the backend's own message. */
    const val ENDED_BY_SERVER = "ended_by_server"
}

/** What Stream asks the host for: a new login token for one user. Sent as {"user_id": ...}. */
@Serializable
internal data class StreamTokenAsk(@SerialName("user_id") val userId: String)

/** The host's answer to a [StreamTokenAsk]. Other keys are ignored. */
@Serializable
internal data class StreamTokenAnswer(@SerialName("user_token") val userToken: String? = null)

internal const val DEFAULT_STREAM_CALL_TYPE = "default"

/**
 * A ring push's provider data. The call's ID is the push's own, and Stream has the rest: who is calling and what
 * their phone stored on the call. So only the call's Stream type is here, and only when it isn't Stream's default.
 */
@Serializable
internal data class StreamPushPayload(@SerialName("stream_call_type") val callType: String = DEFAULT_STREAM_CALL_TYPE)

/** Reads the backend's provider data and the call's custom data, and writes what the SDK sends. */
internal object StreamPayloadReader {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    fun <T> read(serializer: KSerializer<T>, data: JsonObject): T = json.decodeFromJsonElement(serializer, data)

    fun <T> write(serializer: KSerializer<T>, value: T): JsonObject = json.encodeToJsonElement(serializer, value).jsonObject

    /** Why a payload couldn't be read, for the app. The full payload and exception go to the log. */
    @OptIn(ExperimentalSerializationApi::class)
    fun problem(e: Exception) = when (e) {
        is MissingFieldException -> "missing ${e.missingFields.joinToString()}"
        is SerializationException -> "a field has the wrong type"
        else -> e.message ?: "an invalid value"
    }
}
