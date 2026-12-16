package com.lokalapps.sdk.calling

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Gives the SDK your backend's latest connect data, read with [ConnectRequest.fromJson]:
 *
 * ```kotlin
 * LokalCallingSdk.setConnectRequestProvider { providers ->
 *     myBackend.callingConnectData(providers.toJson())?.let { ConnectRequest.fromJson(it) }
 * }
 * ```
 *
 * [providers] lists the provider modules this app includes, with their versions. Send it with the request, so
 * the backend sends data only for providers this app can set up.
 *
 * The SDK asks on [LokalCallingSdk.connect], when a call push arrives, and when a connection drops for good, so it
 * also works with no screen open. Fetch fresh data from your backend each time. Return null if there's none, for
 * example when the user is logged out: the SDK then stops connecting by itself until the app connects again. Throw
 * if your backend failed: the SDK tries again later. If [ConnectRequest.fromJson] throws here, the app's connect
 * returns INVALID_CONFIGURATION, and the SDK's own connects try again later. Answer within 30 s: after that the
 * SDK stops waiting, the app's connect returns TIMEOUT, and the SDK's own connects try again later.
 */
public fun interface ConnectRequestProvider {
    public suspend fun connectRequest(providers: ConfigurableProviders): ConnectRequest?
}

/** What [LokalCallingSdk.connect] did. */
public sealed interface ConnectResult {
    /**
     * The connect request provider gave no usable data: none is set, it returned null, it threw (PROVIDER_FAILURE),
     * it didn't answer within 30 s (TIMEOUT), or [ConnectRequest.fromJson] couldn't read the data (INVALID_CONFIGURATION,
     * naming the key). Also when the app disconnected or shut down while the data was coming (INVALID_STATE): applying
     * it would undo a logout.
     * Nothing changed.
     */
    public data class NoData(val error: CallingError) : ConnectResult

    /**
     * The backend's data was applied. One entry for each provider it lists, and each connected one it no longer
     * lists. [unknownProviders] holds the codes this SDK doesn't know ([ConnectRequest.unknownProviders]); they were
     * skipped.
     */
    public data class Applied(
        val providers: Map<CallingProvider, ProviderOutcome>,
        val unknownProviders: List<String> = emptyList(),
    ) : ConnectResult
}

/** What [LokalCallingSdk.connect] did to one provider. */
public sealed interface ProviderOutcome {
    /** Online with its latest data: newly connected, unchanged, or updated. */
    public data object Online : ProviderOutcome

    /** The backend's data no longer lists it, so it was disconnected. */
    public data object Offline : ProviderOutcome

    /** It has a call in progress. Its change, new data or disconnecting, applies when the call ends. */
    public data object AfterCall : ProviderOutcome

    /** It couldn't connect or disconnect; [error] says why. */
    public data class Failed(val error: CallingError) : ProviderOutcome
}

/** Whether a provider can receive calls right now. */
public data class ProviderConnection(
    val state: ConnectionState = ConnectionState.DISCONNECTED,
    /**
     * Why the connection dropped or failed. Only set while not connected; a failed call never sets it.
     * CREDENTIAL_FAILURE means the login token was wrong or expired: connect again with fresh data.
     */
    val error: CallingError? = null,
)

public enum class ConnectionState { DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING, CLOSED }

/** A provider asking for fresh credentials. Send [toJson] to the backend as it is. */
@Serializable
public data class CredentialRequest(val provider: CallingProvider, val data: JsonObject) {
    /** Both fields as one JSON object, `{"provider": "agora", "data": {...}}`. */
    public fun toJson(): String = Json.encodeToString(this)
}

/**
 * Host callback that fetches credentials from the backend. Return the backend's provider-specific JSON, read with
 * [CredentialAnswer.fromJson]. Throwing tells the provider credentials are unavailable.
 */
public fun interface CallingCredentialProvider {
    public suspend fun credentials(request: CredentialRequest): CredentialAnswer
}
