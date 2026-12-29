package com.lokalapps.sdk.calling.demo.providers

import com.lokalapps.sdk.calling.demo.backend.*
import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.providers.agora.*
import com.lokalapps.sdk.calling.demo.providers.stream.StreamDemoProvider

import com.lokalapps.sdk.calling.CallingProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject

/**
 * Everything the demo needs from one calling provider: its setup fields, the data it sends the SDK, its defaults,
 * and its [backend], which the demo plays. The rest of the demo is the same for every provider and reaches a
 * provider only through this interface. Main thread only.
 */
internal interface DemoProvider {
    /** The demo's own ID for it: two demo providers may use the same SDK provider, with different backends. Saved across restarts. */
    val id: String
    val provider: CallingProvider
    /** The provider's name, as the demo's screens show it. */
    val name: String
    /** What the host's backend does for this provider: users, tokens and calls. */
    val backend: DemoBackend

    /** The setup's fields, in the order the credentials screen shows them. */
    val fields: List<SetupField>
    /** Each setting's starting value, by field key. */
    val defaultSettings: Map<String, String>
    /** The line at the top of the credentials screen. */
    val setupNote: String
    /** The line under the fields while [userId]'s credentials are entered by hand. */
    fun manualNote(userId: String): String
    /** A short description of [setup] for the lobby's header, such as Agora's channel. */
    fun summary(setup: DemoSetup): String
    /** Why the provider can't use [setup]'s fields, or null if it can. */
    fun problem(setup: DemoSetup): String?

    /** What `connect()` sends for [setup]: the default of the Inspector's connect document. */
    fun connectData(setup: DemoSetup): JsonObject
    /** The `providerData` that `call()` sends for [setup]. */
    fun callData(setup: DemoSetup): JsonObject
    /**
     * [providerData] as it goes out for the call [callId], made with [setup]. A provider whose calls would share a room
     * gives each call its own here. Most change nothing.
     */
    fun forCall(providerData: JsonObject, callId: String, setup: DemoSetup): JsonObject = providerData
    /** What the demo answers the SDK's token requests with, for [setup]. */
    fun tokenAnswer(setup: DemoSetup): JsonObject
    /** A token answer the provider refuses, to test that failure. */
    val invalidTokenAnswer: JsonObject

    /** The `providerData` of the ring push that wakes the other phone for a call with [providerData], made by [callerId]. */
    fun ringPushData(providerData: JsonObject, callerId: String): JsonObject
    /** Who a call is with, read from its `providerData`, or null if it doesn't say. */
    fun peerOf(providerData: JsonObject): String?

    /** What a new test user needs from this provider, shown when adding one. */
    val newUserNote: String
    /** Why a new test user can't have [id] with this provider, or null if they can. Most take any ID. */
    fun newUserProblem(id: String): String? = null
}

/** A new setup for [userId], with this provider's default settings and no credentials yet. */
internal fun DemoProvider.newSetup(userId: String) = DemoSetup(userId, values = defaultSettings)

/** Whether [a] and [b] have the same settings, such as the same Agora channel. */
internal fun DemoProvider.sameSettings(a: DemoSetup, b: DemoSetup) =
    fields.filter { it.kind == SetupField.Kind.SETTING }.all { a[it.key] == b[it.key] }

/** The providers this demo can test, and the one it tests now. Main thread only. */
internal object DemoProviders {
    val all: List<DemoProvider> by lazy { listOf(AgoraDemoProvider.local(), StreamDemoProvider.local()) }
    private val chosen by lazy { MutableStateFlow(all.first()) }
    /** The provider on screen: its form, its test data and the header's connection. The first of [picked], when any is. */
    val selection: StateFlow<DemoProvider> get() = chosen
    private val pickedOnes by lazy { MutableStateFlow(all) }
    /** The providers this phone signs in to, in the order they were picked. A call can use any of them. */
    val picked: StateFlow<List<DemoProvider>> get() = pickedOnes
    /** Signs in to the providers with [ids] from the next connect on. IDs the demo doesn't have are left out. */
    fun pick(ids: List<String>) { pickedOnes.value = ids.mapNotNull(::byId) }
    val selected: DemoProvider get() = chosen.value
    fun byId(id: String): DemoProvider? = all.firstOrNull { it.id == id }
    /** The demo provider for a call of the SDK's [provider]: the selected one if it uses it, else the first that does. */
    fun of(provider: CallingProvider): DemoProvider? = selected.takeIf { it.provider == provider } ?: all.firstOrNull { it.provider == provider }

    /** Picks the provider with [id]; returns false if the demo doesn't have it or it's already picked. */
    fun select(id: String): Boolean {
        val next = byId(id) ?: return false
        if (next == chosen.value) return false
        chosen.value = next
        return true
    }
}

/** One provider in the picker: its name, and why it can't be used in this build, if it can't. */
data class ProviderChoice(val id: String, val name: String, val problem: String?)

/** One picked provider in the lobby: its login, whether its setup is the one on screen, why this build can't use it, if it can't, and the SDK's provider a call on it uses. */
data class ProviderStatus(val name: String, val connection: com.lokalapps.sdk.calling.ProviderConnection, val selected: Boolean, val problem: String?, val provider: CallingProvider)

/** Why this build can't use the provider, for example missing keys, or null. */
internal val DemoProvider.configurationError: String? get() = backend.configurationError
