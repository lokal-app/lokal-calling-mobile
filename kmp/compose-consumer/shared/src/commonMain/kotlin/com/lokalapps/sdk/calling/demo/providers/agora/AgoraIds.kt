package com.lokalapps.sdk.calling.demo.providers.agora

import kotlinx.serialization.json.JsonPrimitive

/**
 * A user ID as the SDK's Agora data carries it: a JSON number, such as 1001. An ID that isn't a number goes as text,
 * so the SDK's own error shows what's wrong. So does one a number can't carry unchanged, such as 007: as the number 7
 * it would be another user than the one its token is for.
 */
internal fun agoraUserId(id: String): JsonPrimitive =
    id.toLongOrNull()?.takeIf { it.toString() == id }?.let(::JsonPrimitive) ?: JsonPrimitive(id)
