package com.lokalapps.sdk.calling.agora.signaling

import com.lokalapps.sdk.calling.*

/** What Agora Signaling reports: the login, and the call messages between phones. */
internal interface SignalingEvents {
    /** Signed in, either for the first time or again after the link came back. */
    fun onReady()
    /** The signaling link dropped and Agora is reconnecting by itself. A call in progress keeps going. */
    fun onSignalingReconnecting()
    fun onMessage(publisherId: String, body: String)
    fun onPublished(messageId: String, error: CallingError?)
}

/** Agora Signaling's part of the transport: sending a call message to another user. */
internal interface SignalingTransport {
    fun publish(recipient: String, body: String, messageId: String)
}
