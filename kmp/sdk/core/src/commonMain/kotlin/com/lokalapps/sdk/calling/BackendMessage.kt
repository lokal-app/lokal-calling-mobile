package com.lokalapps.sdk.calling

import kotlinx.serialization.json.JsonObject

/**
 * A message your backend sent the app over [provider]'s connection. [body] is the message's `app` part, passed on
 * unread: read it with your own types, for example `Json.decodeFromJsonElement(MyEvent.serializer(), body)`. Your
 * backend sends it from the connect data's `server_id`: over Signaling for Agora, on the call for Stream.
 */
public data class BackendMessage(val provider: CallingProvider, val body: JsonObject)
