package com.lokalapps.sdk.calling.demo.sdk

import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.providers.*
import com.lokalapps.sdk.calling.demo.push.CALL_DATA_PHOTO
import com.lokalapps.sdk.calling.demo.push.avatarUrl
import com.lokalapps.sdk.calling.CallStepMode
import com.lokalapps.sdk.calling.CallType
import com.lokalapps.sdk.calling.demo.backend.withStepModeChanged

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.*

/**
 * The JSON documents the demo sends to the SDK. They stand in for what a host's backend would return.
 * Each has a default built from the chosen user's config; an edit replaces it until it's reset.
 */
internal enum class TestDocument(val title: String, val about: String) {
    CONNECT("Connect data", "What the backend answers for a connect: calling settings, and each provider with its data for this user, such as the login token."),
    CALL("Call data", "What the backend answers for a call: the provider's data, whether a push wakes the callee, and metadata for the other phone. A fresh call ID and the provider are added each time."),
    TOKENS("Token answer", "What the demo answers when the SDK asks for fresh tokens.");

    /**
     * This document's default for [provider] and [config], as indented JSON. [stepMode] is the backend's
     * `call_step_mode`, which the Accept check's switch chooses.
     */
    fun defaultFor(provider: DemoProvider, config: DemoSetup, stepMode: String = CallStepMode.PARALLEL.code): String = when (this) {
        CONNECT -> buildJsonObject {
            // Every setting the SDK reads, with its default, written out so each can be edited.
            putJsonObject("settings") {
                put("incoming_call_ring_timeout_millis", 30_000)
                put("call_reconnect_timeout_millis", 30_000)
                put("disconnect_detection_timeout_millis", 10_000)
                put("provider_connection_timeout_millis", 15_000)
                put("call_media_connection_timeout_millis", 20_000)
                put("credential_request_timeout_millis", 10_000)
                put("call_step_timeout_millis", 10_000)
                put("call_step_mode", stepMode)
                put("android_telecom_enabled", true)
            }
            putJsonArray("providers") {
                addJsonObject { put("provider", provider.provider.code); put("provider_data", provider.connectData(config)) }
            }
        }
        CALL -> buildJsonObject {
            // What the call carries. Audio is the only type the SDK makes; written out so it can be edited.
            put("call_type", CallType.AUDIO.code)
            put("provider_data", provider.callData(config))
            // How the other phone shows this caller, sent with the invitation. The ring push's own come first.
            put("title", "${userName(config.userId)} · from the call data")
            put("image_url", avatarUrl(userName(config.userId), CALL_DATA_PHOTO))
            // The demo stands in for a backend that pushes every call (tools/simulate_push.py relays it), so a call
            // to a phone that can't be reached keeps ringing while the push wakes it. False: UNREACHABLE at once.
            put("push_wakes_callee", true)
            // Travels with the invitation, so the other phone can fill its ringing screen at once.
            // Nobody verifies it: a real app confirms the caller with its backend, using the call ID.
            putJsonObject("metadata") { put("caller_name", userName(config.userId)) }
        }
        TOKENS -> provider.tokenAnswer(config)
    }.let { pretty.encodeToString(JsonElement.serializer(), it) }

    /** Reads [text] as this document. Throws with a readable message if it isn't one. */
    fun read(text: String): JsonObject {
        val root = try { Json.parseToJsonElement(text) } catch (e: Exception) { throw IllegalArgumentException("Not valid JSON: ${e.message}") }
        require(root is JsonObject) { "The top level must be a JSON object." }
        if (this == CALL) {
            require(root["provider_data"] is JsonObject) { "\"provider_data\" must be a JSON object." }
            val metadata = root["metadata"]
            require(metadata == null || metadata is JsonNull || metadata is JsonObject) { "\"metadata\" must be a JSON object or null." }
        }
        // The demo adds the other picked providers to this list, so it must be one.
        if (this == CONNECT) root["providers"].let { require(it == null || it is JsonArray) { "\"providers\" must be a JSON array." } }
        return root
    }

    /** Why [text] can't be used, or null if it can. */
    fun problem(text: String): String? = try { read(text); null } catch (e: IllegalArgumentException) { e.message }

    private companion object {
        val pretty = Json { prettyPrint = true; prettyPrintIndent = "  " }
    }
}

/**
 * The test documents as edited. A document that wasn't edited reads as its default for the config it's read with;
 * this class keeps no user of its own. Main thread only.
 */
internal class TestDocuments(
    /** The backend's `call_step_mode` now, which the connect document's default carries. */
    private val stepMode: () -> String = { CallStepMode.PARALLEL.code },
    private val currentProvider: () -> DemoProvider,
) {
    private val provider get() = currentProvider()
    private val edited = MutableStateFlow<Map<TestDocument, String>>(emptyMap())

    /** The test documents that were edited, as typed. Others use their defaults. */
    val edits: StateFlow<Map<TestDocument, String>> = edited.asStateFlow()

    fun save(document: TestDocument, text: String) { edited.update { it + (document to text) } }

    fun reset(document: TestDocument) { edited.update { it - document } }

    fun resetAll() { edited.value = emptyMap() }

    /** Reads [document] for [config]. Throws [IllegalArgumentException] with a readable message if it's invalid. */
    fun read(document: TestDocument, config: DemoSetup): JsonObject = document.read(textOf(document, config))

    /** [document]'s default for [config], with the step mode chosen now. */
    fun defaultFor(document: TestDocument, config: DemoSetup): String = document.defaultFor(provider, config, stepMode())

    /**
     * The Accept check's switch chose [mode]. An edited connect document that names a mode gets the new one, so the
     * switch still applies to it. An unedited one follows by its default; one that can't be read is left as typed.
     */
    fun stepModeChanged(mode: String) {
        val text = edited.value[TestDocument.CONNECT] ?: return
        val document = try { TestDocument.CONNECT.read(text) } catch (_: IllegalArgumentException) { return }
        val changed = withStepModeChanged(document, mode)
        if (changed !== document) save(TestDocument.CONNECT, changed.pretty())
    }

    private fun textOf(document: TestDocument, config: DemoSetup) = edited.value[document] ?: defaultFor(document, config)
}
