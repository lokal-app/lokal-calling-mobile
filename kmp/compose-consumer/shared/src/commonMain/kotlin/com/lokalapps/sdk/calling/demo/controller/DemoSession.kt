package com.lokalapps.sdk.calling.demo.controller

import com.lokalapps.sdk.calling.demo.backend.*
import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.presentation.*
import com.lokalapps.sdk.calling.demo.providers.*
import com.lokalapps.sdk.calling.demo.sdk.*
import com.lokalapps.sdk.calling.demo.timeline.*

import com.lokalapps.sdk.calling.CommandResult
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** What the demo's controllers share: the scope, the selected provider, the setup form and test data, and the status line. */
internal class DemoSession {
    val scope = MainScope()
    var disposed = false
    /** The provider the demo tests now: its fields, the data it sends and its defaults. */
    val provider get() = DemoProviders.selected
    /** Its backend, which the demo plays: users, tokens and calls. */
    val backend get() = provider.backend
    /** What the selected provider's backend needs and lets the tester do. */
    val capabilities: BackendCapabilities get() = backend.capabilities
    val form = SetupForm { provider }
    val documents = TestDocuments({ stepMode.value.code }) { provider }
    /** The backend jobs for the user being set up, and each user's status with the provider. */
    val backendSteps = BackendSteps()
    /** The last connected user's config, which the SDK's credential and connect callbacks use. */
    var callConfig: DemoSetup? = null
    /**
     * The last connected user's setups for the other picked providers, by the demo provider's ID. The demo connects
     * every provider picked on the home screen, so a call on any of them can ring. They have no form: their settings
     * are the defaults.
     */
    val otherConfigs = mutableMapOf<String, DemoSetup>()
    /**
     * The demo providers, by ID, that get a refused token on purpose: in the connect data, in a call's data and in
     * token answers. Tests one provider failing while the other works.
     */
    val badTokens = MutableStateFlow<Set<String>>(emptySet())
    /** The backend's `call_step_mode`, which the connect data carries from the next connect. */
    val stepMode = MutableStateFlow(com.lokalapps.sdk.calling.CallStepMode.PARALLEL)
    /** The backend's `call_summary_max_samples`, which the connect data carries from the next connect. */
    val summarySamples = MutableStateFlow(0)
    /** [document] with a refused token for each provider set to get one. */
    fun spoiled(document: JsonObject): JsonObject =
        DemoProviders.all.filter { it.id in badTokens.value }.fold(document) { spoiled, each -> withBadTokensFor(spoiled, each.provider.code, each.invalidTokenAnswer) }
    /** The part of the backend that picks each call's provider, and makes a failed call's backup. */
    val router = CallRouter(CallRouting.Only(provider.provider))
    /** The status line under the screens. */
    val message = MutableStateFlow(DemoStatus("Connect both devices to start."))

    /** Runs one SDK command and records it in the timeline. A rejection also shows as the status line. */
    fun command(name: String, input: JsonElement? = null, callId: String? = null, action: suspend () -> CommandResult) {
        if (disposed) return
        scope.launch {
            val result = try { action() } catch (e: CancellationException) { throw e }
                catch (e: Exception) { DemoTimeline.threw(name, input, e, callId); message.value = DemoStatus(failureText(name, e), isError = true); return@launch }
            DemoTimeline.command(name, input, result, callId)
            if (result is CommandResult.Rejected) message.value = DemoStatus(result.error.message, isError = true)
        }
    }

    /** Reads a test document to send. If it's invalid, nothing is sent; the timeline and status line say why. */
    fun readOrReport(document: TestDocument, config: DemoSetup, call: String): JsonObject? = try {
        documents.read(document, config)
    } catch (e: IllegalArgumentException) {
        DemoTimeline.notSent(call, document.title, e.message.orEmpty())
        message.value = DemoStatus("${document.title} is invalid, so $call wasn't sent: ${e.message}", isError = true)
        null
    }

    /** [selection] with new credentials from the backend, unless typed by hand. Null if the backend failed; the status line says why. */
    suspend fun freshConfig(selection: DemoSetup): DemoSetup? {
        if (selection.manualCredentials) return selection
        return issue(selection) { message.value = DemoStatus(provider.configurationError ?: "Couldn't get ${provider.name} credentials: $it", isError = true) }
    }

    /** The setup [user] connects to [other] with, kept in [otherConfigs]. */
    fun configFor(other: DemoProvider, user: DemoSetup): DemoSetup =
        if (other === provider) user
        else (otherConfigs[other.id]?.takeIf { it.userId == user.userId } ?: other.newSetup(user.userId)).copy(peerId = user.peerId)

    /**
     * The connect document for [config], as the backend answers it: the selected provider's document, edits included,
     * then every other picked provider this build can use, with new credentials for the same user. A provider the document
     * already lists is left as written. One whose credentials fail is left out; the timeline says why.
     */
    suspend fun connectDocument(config: DemoSetup, call: String): JsonObject? {
        val document = readOrReport(TestDocument.CONNECT, config, call) ?: return null
        val listed = listedProviders(document)
        val others = DemoProviders.picked.value.filter { it !== provider && it.provider != provider.provider && it.provider.code !in listed && it.configurationError == null }
        val added = others.mapNotNull { other ->
            val fresh = issueFor(other, config) {} ?: return@mapNotNull null
            buildJsonObject { put("provider", other.provider.code); put("provider_data", other.connectData(fresh)) }
        }
        return withSummarySamples(withStepMode(spoiled(withProviders(document, added)), stepMode.value.code), summarySamples.value)
    }

    /** New credentials for [user] on [other], a provider that isn't the selected one. Null if its backend failed; [onFailure] gets why. */
    suspend fun issueFor(other: DemoProvider, user: DemoSetup, onFailure: (String) -> Unit): DemoSetup? {
        val setup = configFor(other, user)
        return backendSteps.run("issue credentials (${other.name})", setup.toJson(), onFailure, job = { other.backend.issueCredentials(setup) }, output = { it.toJson() })
            ?.also { otherConfigs[other.id] = it }
    }

    /** One backend credentials job for [setup], recorded in the timeline. Null if it failed; [onFailure] gets why. */
    suspend fun issue(setup: DemoSetup, onFailure: (String) -> Unit): DemoSetup? =
        backendSteps.run("issue credentials", setup.toJson(), onFailure, job = { backend.issueCredentials(setup) }, output = { it.toJson() })
}

internal fun DemoSetup.toJson() = buildJsonObject {
    put("user_id", userId); put("peer_id", peerId); put("manual_credentials", manualCredentials)
    putJsonObject("values") { values.forEach { (key, value) -> put(key, value) } }
}
