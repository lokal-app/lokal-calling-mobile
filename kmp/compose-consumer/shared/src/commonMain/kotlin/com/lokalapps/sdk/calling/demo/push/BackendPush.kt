package com.lokalapps.sdk.calling.demo.push

import com.lokalapps.sdk.calling.CallPush
import com.lokalapps.sdk.calling.CallPushAction
import com.lokalapps.sdk.calling.CallType
import com.lokalapps.sdk.calling.CallingProvider
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A call push as the demo's stand-in backend builds it, in the format the SDK README gives backend developers.
 * The SDK only reads pushes, so the demo writes its own.
 */
internal data class BackendPush(
    val action: CallPushAction,
    val callId: String,
    val provider: CallingProvider,
    /** When the call stops ringing, in milliseconds since 1970 (UTC). Required to ring. */
    val expiresAt: Long? = null,
    val providerData: JsonObject? = null,
    val metadata: JsonObject? = null,
    /** A cancel's reason, such as `answered_elsewhere`. Null says nothing: the call ends CANCELLED. */
    val reason: String? = null,
    val callType: CallType = CallType.AUDIO,
    /** A ring's caller name, shown before the call metadata's. */
    val title: String? = null,
    /** A ring's caller photo, https only. */
    val imageUrl: String? = null,
) {
    /** The value for the SDK's key, [CallPush.DATA_KEY]: the push's JSON, as a string. */
    fun toJson(): String = buildJsonObject {
        put("action", if (action == CallPushAction.RING) "ring" else "cancel")
        put("call_id", callId)
        put("provider", provider.code)
        put("call_type", callType.code)
        expiresAt?.let { put("expires_at", it) }
        providerData?.let { put("provider_data", it) }
        metadata?.let { put("metadata", it) }
        reason?.let { put("reason", it) }
        title?.let { put("title", it) }
        imageUrl?.let { put("image_url", it) }
        put("version", CallPush.VERSION)
    }.toString()
}
