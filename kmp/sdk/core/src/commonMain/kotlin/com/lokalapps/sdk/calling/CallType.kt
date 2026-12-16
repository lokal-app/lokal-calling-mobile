package com.lokalapps.sdk.calling

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What a call carries, from the backend's `call_type`. This SDK makes audio calls only; video will be another type.
 * Call data or a push with a type this SDK doesn't make is refused, so a video call never rings as audio.
 */
@Serializable
public enum class CallType {
    @SerialName("audio") AUDIO;
    /** The backend's name for it, such as `"audio"`. */
    @OptIn(ExperimentalSerializationApi::class)
    public val code: String get() = serializer().descriptor.getElementName(ordinal)
    public companion object {
        public fun fromCode(code: String): CallType? = entries.firstOrNull { it.code == code }
    }
}
