package com.lokalapps.sdk.calling.demo.backend

import kotlinx.serialization.json.JsonObject
import com.lokalapps.sdk.calling.demo.data.*

import com.lokalapps.sdk.calling.CredentialRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What a host's backend does for one provider, played by the demo itself: the demo has no backend of its own. Each
 * provider's part runs in the app, signing tokens locally or calling the provider's own server API. Every job may
 * take time and fail; a failure throws [BackendException] (or [IllegalArgumentException]) with a message the screens
 * show. The demo shows each job, so it also shows what a real backend has to do for this provider.
 */
internal interface DemoBackend {
    val capabilities: BackendCapabilities
    /** Why this build can't do the backend's jobs, for example missing keys in local.properties, or null. */
    val configurationError: String?
    /** How to set this provider up, shown while [configurationError] says it isn't. */
    val setupGuide: SetupGuide
    /** How long new tokens last, in seconds. Used only with [BackendCapabilities.tokenLifetime]. */
    var lifetimeSeconds: Int

    /** Whether [userId] can use the provider now. Asked only when the provider [creates users][BackendCapabilities.createsUsers]. */
    suspend fun userReady(userId: String): Boolean = true
    /** Creates [user] with the provider. Called only when the provider creates users. */
    suspend fun createUser(user: DemoUser) {}
    /** [setup] with new credentials, unless they were entered by hand. */
    suspend fun issueCredentials(setup: DemoSetup, lifetimeSeconds: Int = this.lifetimeSeconds): DemoSetup
    /** The setup that answers the SDK's [request], made from the [current] one. */
    suspend fun answer(request: CredentialRequest, current: DemoSetup, lifetimeSeconds: Int = this.lifetimeSeconds): DemoSetup
    /** Gets [setup] ready for a call, for example by creating a room, and returns it with the call's values. */
    suspend fun prepareCall(setup: DemoSetup): DemoSetup = setup
    /**
     * Ends the call [callId] as the backend does, with a message to the phones, and returns what it sent.
     * Only with [BackendCapabilities.endsCalls].
     */
    suspend fun endCall(callId: String, providerData: JsonObject): JsonObject = JsonObject(emptyMap())

    /** Test switches this backend offers, such as making a job fail. The State tab shows them. */
    val switches: StateFlow<List<BackendSwitch>> get() = NO_SWITCHES
    fun setSwitch(key: String, on: Boolean) {}
}

/** A test switch of a backend, such as "Creating users fails". */
data class BackendSwitch(val key: String, val label: String, val on: Boolean)

private val NO_SWITCHES: StateFlow<List<BackendSwitch>> = MutableStateFlow(emptyList())

/**
 * How to set a provider up for this demo: the [steps] in order, and the [snippet] to add to [file]. Keys are read
 * at build time, so the last step is always a rebuild.
 */
data class SetupGuide(val steps: List<String>, val file: String, val snippet: String)

/** A provider this build can't use yet: its name, why, and how to set it up. */
data class MissingSetup(val providerName: String, val problem: String, val guide: SetupGuide)

/** A backend job failed, with a message the screens show. */
internal class BackendException(message: String) : Exception(message)

/** What a provider's backend needs and lets the tester do. It decides what the screens offer. */
data class BackendCapabilities(
    /** Users must be created with the provider before they can connect. */
    val createsUsers: Boolean = false,
    /** Tokens can be made to last a chosen time. */
    val tokenLifetime: Boolean = true,
    /** Credentials can be typed in by hand. */
    val manualCredentials: Boolean = true,
    /** A refused token can be given on purpose, to test that failure. */
    val invalidTokens: Boolean = true,
    /** A call needs something made first, such as a room. */
    val preparesCalls: Boolean = false,
    /** The backend can end a call with a message to the phones. The call screen then offers it. */
    val endsCalls: Boolean = false,
)
