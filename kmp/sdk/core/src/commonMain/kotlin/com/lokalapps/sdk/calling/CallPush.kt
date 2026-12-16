package com.lokalapps.sdk.calling

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * A push that wakes the callee's app for a call, for example an FCM data message from your backend.
 * The whole push is one data entry: the key [DATA_KEY] and, as a string, the push's JSON (see the receiving-calls guide).
 * Pass the data of every push your app receives to [LokalCallingSdk.handlePush]; it takes the ones with this key.
 * Only the backend makes pushes, so the SDK reads them and providers get them; apps never build one.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@ConsistentCopyVisibility
public data class CallPush internal constructor(
    val action: CallPushAction,
    /** The call's ID: the caller's `call_id`. */
    @SerialName("call_id") val callId: String,
    val provider: CallingProvider,
    /** When the call stops ringing, in milliseconds since 1970 (UTC). Required to ring; a later ring is ignored. */
    @SerialName("expires_at") val expiresAt: Long? = null,
    /** Provider-owned data the provider needs to ring the call. Each provider's guide describes its own. */
    @SerialName("provider_data") val providerData: JsonObject = JsonObject(emptyMap()),
    /** The caller's free-form data, the call data's `metadata`. Keep it small: a push carries 4 KB in all. */
    val metadata: JsonObject? = null,
    /** The format's version. A push with a newer version than this SDK reads is ignored. */
    @EncodeDefault val version: Int = VERSION,
    /** A cancel's reason, as the backend sent it: see [cancelReason]. */
    @SerialName("reason") internal val reasonCode: String? = null,
    /** The call's type, as the backend sent it: see [callType]. */
    @SerialName("call_type") internal val callTypeCode: String? = null,
    /** A ring's caller name, as the backend wants it shown. It comes first: see [Caller]. */
    internal val title: String? = null,
    /** A ring's caller photo, https only. See [Caller]. */
    @SerialName("image_url") internal val imageUrl: String? = null,
) {
    /** What the call carries. A push with a type this SDK doesn't make is ignored before any provider gets it. */
    public val callType: CallType get() = callTypeCode?.let { CallType.fromCode(it) } ?: CallType.AUDIO

    /**
     * How a call stopped by this cancel push ends: [CallEndReason.ANSWERED_ELSEWHERE] for `"answered_elsewhere"`
     * (your backend rang several people and another one answered), [CallEndReason.NO_ANSWER] for `"no_answer"`, and
     * [CallEndReason.CANCELLED] otherwise, including a reason this SDK doesn't know.
     */
    public val cancelReason: CallEndReason get() = when (reasonCode) {
        ANSWERED_ELSEWHERE -> CallEndReason.ANSWERED_ELSEWHERE
        NO_ANSWER -> CallEndReason.NO_ANSWER
        else -> CallEndReason.CANCELLED
    }

    /** The push's JSON, as the backend sent it under [DATA_KEY]. For logs. */
    public fun toJson(): String = json.encodeToString(serializer(), this)

    public companion object {
        /** The data key that marks a push as the SDK's. */
        public const val DATA_KEY: String = "lokal_calling"
        /** The newest format version this SDK reads. */
        public const val VERSION: Int = 1
        private const val ANSWERED_ELSEWHERE = "answered_elsewhere"
        private const val NO_ANSWER = "no_answer"
        /** The cancel reasons this SDK knows. Another one still cancels, as `"cancelled"` does. */
        internal val KNOWN_REASONS = setOf("cancelled", ANSWERED_ELSEWHERE, NO_ANSWER)
        internal val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    }
}

/** What a [CallPush] asks for. */
@Serializable
public enum class CallPushAction {
    /** Ring the call: the caller is waiting. */
    @SerialName("ring") RING,
    /** Stop ringing it: the caller gave up before an answer. */
    @SerialName("cancel") CANCEL,
}
