package com.lokalapps.sdk.calling.agora.signaling

import com.lokalapps.sdk.calling.*
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

@Serializable
internal enum class SignalAction {
    @SerialName("invite") INVITE, @SerialName("accept") ACCEPT,
    @SerialName("reject") REJECT, @SerialName("busy") BUSY, @SerialName("end") END,
    /** The callee tells the caller its phone is ringing. An older app ignores it as unreadable. */
    @SerialName("ringing") RINGING,
    /** The sender put the call on hold (it took a phone call), or took it off. An older app ignores both. */
    @SerialName("hold") HOLD, @SerialName("resume") RESUME,
    /**
     * The sender is back after losing its connection during the call, and asks whether the call goes on. A phone
     * that has ended the call answers END, because its first END couldn't reach the sender. An older app ignores it.
     */
    @SerialName("check") CHECK,
}
/** One call message between two devices. Agora supplies the sender and delivers it only to the recipient. */
@Serializable
internal data class Signal(
    /** The backend's call ID. It identifies the call on both phones, so every message carries it. */
    @SerialName("call_id") val callId: String, val action: SignalAction,
    @SerialName("channel_name") val channel: String, @SerialName("expires_at") val expiresAt: Long, val version: Int = 1,
    /** Caller-supplied and unverified; sent with the invitation only. */
    val metadata: JsonObject? = null,
    /** Absent or unknown values remain UNKNOWN. */
    @SerialName("end_reason") val endReason: String? = null,
    /** The call's type, sent with the invitation only. Absent means audio, as from an older app. */
    @SerialName("call_type") val callType: String? = null,
    /** How the caller asks to be shown, from its call data: sent with the invitation only. */
    val title: String? = null,
    @SerialName("image_url") val imageUrl: String? = null,
) {
    fun remoteEndReason(): CallEndReason = when (val reason = CallEndReason.entries.firstOrNull { it.name == endReason }) {
        // The peer hung up, or their app shut the SDK down: to us, they hung up.
        CallEndReason.LOCAL_HANGUP, CallEndReason.DISPOSED -> CallEndReason.REMOTE_HANGUP
        // A sender cannot establish that we hung up by reporting its own REMOTE_HANGUP.
        CallEndReason.REMOTE_HANGUP, null -> CallEndReason.UNKNOWN
        else -> reason
    }
}

/**
 * A message from the backend's own Signaling user. Both parts are optional: [call] is a call message in the
 * phone-to-phone format, and [app] is for the app.
 */
@Serializable
internal data class ServerMessage(@SerialName("lokal_calling") val call: JsonObject? = null, val app: JsonObject? = null)

internal class CallProtocol {
    private val json = Json { ignoreUnknownKeys = true }
    fun encode(signal: Signal): String = json.encodeToString(signal)
    /** Reads a message in a format this build understands; anything else is ignored. */
    fun decode(body: String): Signal? {
        val signal = runCatching { json.decodeFromString<Signal>(body) }.getOrNull() ?: return null
        return signal.takeIf { it.version in SUPPORTED_VERSIONS && it.callId.isNotEmpty() }
    }
    /** Reads the backend's message; null if it isn't a JSON object of that shape. */
    fun decodeServer(body: String): ServerMessage? = runCatching { json.decodeFromString<ServerMessage>(body) }.getOrNull()

    companion object {
        /** The message format this build sends. A new format will need a way for the backend to pick it, once both apps read it. */
        const val VERSION = 1
        /** Message formats this build can read. */
        val SUPPORTED_VERSIONS = setOf(VERSION)
    }
}

/** The ID sent with each published message, so the publish result can be matched to its call and action. */
internal object PublishMessageId {
    fun of(callId: String, action: SignalAction): String = "$callId:${action.name.lowercase()}"

    /** Compares whole IDs and never splits on ':', because a backend call ID may contain one. */
    fun matches(messageId: String, callId: String, action: SignalAction): Boolean = messageId == of(callId, action)
}
