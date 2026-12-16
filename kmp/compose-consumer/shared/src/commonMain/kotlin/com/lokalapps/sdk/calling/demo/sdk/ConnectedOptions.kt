package com.lokalapps.sdk.calling.demo.sdk

import com.lokalapps.sdk.calling.CallingSettings
import com.lokalapps.sdk.calling.ConnectRequest
import com.lokalapps.sdk.calling.ConnectionState
import com.lokalapps.sdk.calling.InvalidBackendDataException
import com.lokalapps.sdk.calling.ProviderConnection
import kotlinx.serialization.json.JsonObject

/** How long a call rings with the backend's [connectData]: its settings' ring time, else the default. */
internal fun ringMillisOf(connectData: JsonObject?): Long =
    connectData?.let { try { ConnectRequest.fromJson(it).settings } catch (_: InvalidBackendDataException) { null } }?.incomingCallRingTimeoutMillis
        ?: CallingSettings().incomingCallRingTimeoutMillis

/**
 * The invitation timeout of the connection that is up now, so the demo's ring push expires when that
 * connection's invitation does. [ringMillisOf] reads it from connect data, or gives the default for null.
 * Main thread only.
 *
 * The app's own connect counts once its result is Accepted. Data the SDK asked for by itself counts once the
 * connection becomes CONNECTED. A state change alone doesn't say which request connected, so anything newer
 * clears that pending data: the app's own connect, a disconnect, a shutdown, or newer data from the SDK.
 */
internal class ConnectedOptions(private val ringMillisOf: (JsonObject?) -> Long = ::ringMillisOf) {
    private var adopted: Long? = null
    private var pending: Long? = null

    /** The ring push's lifetime: the connected timeout, or the default before anything connected. */
    val invitationTimeoutMillis: Long get() = adopted ?: ringMillisOf(null)

    /** The app's own connect starts: data the SDK took earlier no longer counts. */
    fun appConnecting() { pending = null }

    /** The app's own connect finished. A rejected one leaves the connection, and its timeout, as they were. */
    fun appConnected(connectData: JsonObject, accepted: Boolean) { if (accepted) adopted = timeoutOf(connectData) }

    /** The SDK asked for connect data to connect by itself and got [connectData]. It counts once connected. */
    fun handedOver(connectData: JsonObject) { pending = timeoutOf(connectData) }

    fun connectionChanged(state: ConnectionState) {
        if (state != ConnectionState.CONNECTED) return
        pending?.let { adopted = it; pending = null }
    }

    /** The app disconnected or shut down. */
    fun cleared() { adopted = null; pending = null }

    private fun timeoutOf(connectData: JsonObject): Long = ringMillisOf(connectData)
}

internal val ProviderConnection.ready get() = state == ConnectionState.CONNECTED
internal val ProviderConnection.connecting get() = state == ConnectionState.CONNECTING || state == ConnectionState.RECONNECTING
