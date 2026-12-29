package com.lokalapps.sdk.calling.demo.backend

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The provider codes a connect [document] lists, in order. An entry that names none is skipped. */
internal fun listedProviders(document: JsonObject): List<String> =
    (document["providers"] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("provider") as? JsonPrimitive)?.content }

/**
 * The connect [document] with [entries] added to its providers, each `{ "provider", "provider_data" }`. An entry for
 * a provider the document already lists is dropped: what the document says, edits included, comes first.
 */
internal fun withProviders(document: JsonObject, entries: List<JsonObject>): JsonObject {
    val listed = listedProviders(document)
    val added = entries.filter { (it["provider"] as? JsonPrimitive)?.content !in listed }
    if (added.isEmpty()) return document
    return JsonObject(document + ("providers" to JsonArray((document["providers"] as? JsonArray).orEmpty() + added)))
}

/**
 * [providerData] with its tokens replaced by the [invalid] ones, which the provider refuses. Only the tokens the data
 * already carries change: Agora's connect data has no audio token, so it gets none.
 */
internal fun withBadTokens(providerData: JsonObject, invalid: JsonObject): JsonObject =
    JsonObject(providerData + invalid.filterKeys { it in providerData })

/** The connect [document] with a refused token for the provider with [code], and every other entry as it was. */
internal fun withBadTokensFor(document: JsonObject, code: String, invalid: JsonObject): JsonObject {
    val providers = document["providers"] as? JsonArray ?: return document
    return JsonObject(document + ("providers" to JsonArray(providers.map { entry ->
        val data = (entry as? JsonObject)?.get("provider_data") as? JsonObject
        if (entry !is JsonObject || data == null || (entry["provider"] as? JsonPrimitive)?.content != code) entry
        else JsonObject(entry + ("provider_data" to withBadTokens(data, invalid)))
    })))
}

/**
 * The connect [document] with the backend's `call_step_mode` in its settings. A mode the document already names is
 * left as written: what the document says, edits included, comes first. So are settings that aren't an object:
 * the SDK refuses those.
 */
internal fun withStepMode(document: JsonObject, mode: String): JsonObject {
    val written = document["settings"]
    if (written != null && written !is JsonNull && written !is JsonObject) return document
    val settings = written as? JsonObject ?: JsonObject(emptyMap())
    if ("call_step_mode" in settings) return document
    return JsonObject(document + ("settings" to JsonObject(settings + ("call_step_mode" to JsonPrimitive(mode)))))
}

/**
 * The connect [document] with the backend's `call_summary_max_samples` in its settings. 0 is the SDK's default, so
 * nothing is added then. A value the document already names is left as written, as for the step mode.
 */
internal fun withSummarySamples(document: JsonObject, max: Int): JsonObject {
    if (max <= 0) return document
    val written = document["settings"]
    if (written != null && written !is JsonNull && written !is JsonObject) return document
    val settings = written as? JsonObject ?: JsonObject(emptyMap())
    if ("call_summary_max_samples" in settings) return document
    return JsonObject(document + ("settings" to JsonObject(settings + ("call_summary_max_samples" to JsonPrimitive(max)))))
}

/**
 * The connect [document] with the `call_step_mode` it names changed to [mode]. A document that names none is
 * returned as it is: [withStepMode] adds the mode to that one when it is sent.
 */
internal fun withStepModeChanged(document: JsonObject, mode: String): JsonObject {
    val settings = document["settings"] as? JsonObject ?: return document
    if ("call_step_mode" !in settings || settings["call_step_mode"] == JsonPrimitive(mode)) return document
    return JsonObject(document + ("settings" to JsonObject(settings + ("call_step_mode" to JsonPrimitive(mode)))))
}
