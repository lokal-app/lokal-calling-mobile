package com.lokalapps.sdk.calling.agora.common

import com.lokalapps.sdk.calling.agora.media.*
import com.lokalapps.sdk.calling.agora.signaling.*

import com.lokalapps.sdk.calling.*

/** Everything Agora reports to a session: Signaling's events, the audio's, and what concerns both. */
internal interface AgoraTransportEvents : SignalingEvents, MediaEvents {
    fun onFailure(error: CallingError, callId: String? = null)
    fun onCredentialsExpiring(scope: AgoraCredentialScope, callId: String? = null)
}

/** Agora as a session sees it: Signaling and the audio, signed in and out together. Each platform's bridge implements it. */
internal interface AgoraTransport : SignalingTransport, MediaTransport {
    fun connect(config: AgoraConnectionConfig, events: AgoraTransportEvents)
    suspend fun renewCredentials(credentials: AgoraCredentials, scope: AgoraCredentialScope): CallingError?
    fun disconnect()
}
