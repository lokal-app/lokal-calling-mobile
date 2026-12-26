package com.lokalapps.sdk.calling.agora.common

import com.lokalapps.sdk.calling.RING_CLOCK_ALLOWANCE_MILLIS
import com.lokalapps.sdk.calling.CallingSettings

internal data class AgoraConnectionConfig(
    /** The user's ID: the number audio joins with. */
    val uid: UInt,
    val credentials: AgoraCredentials,
    val options: AgoraSessionOptions = AgoraSessionOptions(),
) {
    /** The user's ID as text: how Signaling names them. */
    val userId: String get() = uid.toString()

    /** The same user and App ID as [other]: a new login token and new settings can be applied without signing in again. */
    fun sameLoginAs(other: AgoraConnectionConfig): Boolean = userId == other.userId && credentials.appId == other.credentials.appId
}

/**
 * Tokens for one Agora project. The signaling token comes from connecting. The audio token belongs to one
 * call's channel: blank until the call supplies one or the host is asked for it. Agora validates them.
 */
internal data class AgoraCredentials(val appId: String, val rtmToken: String, val rtcToken: String = "")

internal enum class AgoraCredentialScope { SIGNALING, MEDIA }

internal data class AgoraSessionOptions(
    /** How long signing in to Signaling may take. */
    val connectionTimeoutMillis: Long = 15_000,
    /** How long a call rings: the backend's ring time. */
    val invitationTimeoutMillis: Long = 30_000,
    /** After answering, how long joining the audio may take. */
    val mediaTimeoutMillis: Long = 20_000,
    /** How long the host's token answer, or Agora's token renewal, may take. */
    val operationTimeoutMillis: Long = 10_000,
    /**
     * How wrong this phone's clock may be when checking an invitation's expiry. A minute: a clock set by hand can
     * be that far off, and a call that never rings is worse than one that rings a little late.
     */
    val clockSkewMillis: Long = RING_CLOCK_ALLOWANCE_MILLIS,
    /**
     * How long a call in progress waits for a dropped connection to come back, this phone's or the other's,
     * counted from the drop: the backend's reconnect wait. Meanwhile the call shows RECONNECTING; after it, the
     * call fails CONNECTION_LOST.
     */
    val reconnectTimeoutMillis: Long = 30_000,
    val disconnectDetectionTimeoutMillis: Long = 10_000,
    /** The backend's own Signaling user, from the connect data's `server_id`: it can end the current call. Null: none. */
    val serverId: String? = null,
) {
    /** These timers with the backend's [settings]. */
    fun with(settings: CallingSettings) =
        copy(
            invitationTimeoutMillis = settings.incomingCallRingTimeoutMillis,
            reconnectTimeoutMillis = settings.callReconnectTimeoutMillis,
            disconnectDetectionTimeoutMillis = settings.disconnectDetectionTimeoutMillis,
            connectionTimeoutMillis = settings.providerConnectionTimeoutMillis,
            mediaTimeoutMillis = settings.callMediaConnectionTimeoutMillis,
            operationTimeoutMillis = settings.credentialRequestTimeoutMillis,
        )
}
