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
    val documents = TestDocuments { provider }
    /** The backend jobs for the user being set up, and each user's status with the provider. */
    val backendSteps = BackendSteps()
    /** The last connected user's config, which the SDK's credential and connect callbacks use. */
    var callConfig: DemoSetup? = null
    /** The status line under the screens. */
    val message = MutableStateFlow("Connect both devices to start.")

    /** Runs one SDK command and records it in the timeline. A rejection also shows as the status line. */
    fun command(name: String, input: JsonElement? = null, callId: String? = null, action: suspend () -> CommandResult) {
        if (disposed) return
        scope.launch {
            val result = try { action() } catch (e: CancellationException) { throw e }
                catch (e: Exception) { DemoTimeline.threw(name, input, e, callId); message.value = "$name threw ${e::class.simpleName}"; return@launch }
            DemoTimeline.command(name, input, result, callId)
            if (result is CommandResult.Rejected) message.value = result.error.message
        }
    }

    /** Reads a test document to send. If it's invalid, nothing is sent; the timeline and status line say why. */
    fun readOrReport(document: TestDocument, config: DemoSetup, call: String): JsonObject? = try {
        documents.read(document, config)
    } catch (e: IllegalArgumentException) {
        DemoTimeline.notSent(call, document.title, e.message.orEmpty())
        message.value = "${document.title} is invalid, so $call wasn't sent: ${e.message}"
        null
    }

    /** [selection] with new credentials from the backend, unless typed by hand. Null if the backend failed; the status line says why. */
    suspend fun freshConfig(selection: DemoSetup): DemoSetup? {
        if (selection.manualCredentials) return selection
        return issue(selection) { message.value = provider.configurationError ?: "Couldn't get ${provider.name} credentials: $it" }
    }

    /** One backend credentials job for [setup], recorded in the timeline. Null if it failed; [onFailure] gets why. */
    suspend fun issue(setup: DemoSetup, onFailure: (String) -> Unit): DemoSetup? =
        backendSteps.run("issue credentials", setup.toJson(), onFailure, job = { backend.issueCredentials(setup) }, output = { it.toJson() })
}

internal fun DemoSetup.toJson() = buildJsonObject {
    put("user_id", userId); put("peer_id", peerId); put("manual_credentials", manualCredentials)
    putJsonObject("values") { values.forEach { (key, value) -> put(key, value) } }
}
