package com.lokalapps.sdk.calling.demo.providers.agora

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * An Agora token request, as a backend reads it: `{"user_id": ..., "tokens": [{"scope": "signaling"},
 * {"scope": "media", "channel_name": ..., "call_id": ...}]}`. Throws for a request it can't answer.
 */
internal class DemoTokenRequest(data: JsonObject) {
    /** The user, a JSON number as the SDK sends it; null for anything else. */
    val userId: String? = (data["user_id"] as? JsonPrimitive)?.takeUnless { it.isString }?.contentOrNull
    private val items = (data["tokens"] as? JsonArray).orEmpty().map {
        it as? JsonObject ?: throw IllegalArgumentException("Each token request must be an object.")
    }

    init {
        require(items.isNotEmpty()) { "The token request lists no tokens." }
        require(items.all { it.text("scope") in SCOPES }) { "Unknown Agora credential scope." }
    }

    /** The media token's channel, or null when only a Signaling token is asked for. */
    val mediaChannel: String? = items.firstOrNull { it.text("scope") == "media" }?.let {
        requireNotNull(it.text("channel_name")) { "The media token request needs its call channel_name." }
    }

    private companion object {
        val SCOPES = setOf("signaling", "media")
        fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}
