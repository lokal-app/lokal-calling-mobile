package com.lokalapps.sdk.calling

import com.lokalapps.sdk.core.logging.Log
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull


/** The keys of the backend's connect and call data; a push's `call_id` too. The integration guide lists them for backend developers. */
internal object Keys {
    const val PROVIDERS = "providers"
    const val PROVIDER = "provider"
    const val PROVIDER_DATA = "provider_data"
    const val SETTINGS = "settings"
    const val RING_TIMEOUT = "incoming_call_ring_timeout_millis"
    const val RECONNECT_TIMEOUT = "call_reconnect_timeout_millis"
    const val DISCONNECT_DETECTION_TIMEOUT = "disconnect_detection_timeout_millis"
    const val PROVIDER_CONNECTION_TIMEOUT = "provider_connection_timeout_millis"
    const val MEDIA_CONNECTION_TIMEOUT = "call_media_connection_timeout_millis"
    const val CREDENTIAL_REQUEST_TIMEOUT = "credential_request_timeout_millis"
    const val CALL_STEP_TIMEOUT = "call_step_timeout_millis"
    const val CALL_STEP_MODE = "call_step_mode"
    const val CALL_SUMMARY_MAX_SAMPLES = "call_summary_max_samples"
    const val ANDROID_TELECOM_ENABLED = "android_telecom_enabled"
    const val CALL_ID = "call_id"
    const val METADATA = "metadata"
    const val PUSH_WAKES_CALLEE = "push_wakes_callee"
    const val CALL_TYPE = "call_type"
    const val TITLE = "title"
    const val IMAGE_URL = "image_url"
}

/**
 * Your backend's connect data: the full set of providers this user should be online on. The backend decides it,
 * so only [fromJson] makes one. A connected provider it doesn't list is disconnected.
 */
@ConsistentCopyVisibility
public data class ConnectRequest internal constructor(
    val providers: List<ProviderConnect>,
    /** Calling settings for every provider. */
    val settings: CallingSettings = CallingSettings(),
    /** Provider codes this SDK doesn't know, for example one added to the backend before the app was updated. They're skipped. */
    val unknownProviders: List<String> = emptyList(),
) {
    public companion object {
        /**
         * Reads the backend's connect data:
         *
         * ```json
         * { "settings": { "incoming_call_ring_timeout_millis": 30000, "call_reconnect_timeout_millis": 30000 },
         *   "providers": [ { "provider": "agora", "provider_data": { … } } ] }
         * ```
         *
         * Each `provider_data` is that provider's own connect data (see its guide). An empty list means no provider.
         * `settings` and each of its keys are optional: see [CallingSettings].
         * @throws InvalidBackendDataException when the data can't be read; the message names the key.
         */
        @Throws(InvalidBackendDataException::class)
        public fun fromJson(text: String): ConnectRequest = connect(parse(text))

        /** [fromJson] for data already parsed. */
        @Throws(InvalidBackendDataException::class)
        public fun fromJson(json: JsonElement): ConnectRequest = connect(objectOf(json))

        private fun settings(json: JsonObject): CallingSettings {
            val settings = json[Keys.SETTINGS]?.takeUnless { it is JsonNull }?.let { it as? JsonObject ?: bad(Keys.SETTINGS, "an object") }
                ?: return CallingSettings()
            val defaults = CallingSettings()
            val ring = settings.millis(Keys.RING_TIMEOUT, 1..CallingSettings.MAX_RING_TIMEOUT_MILLIS) ?: defaults.incomingCallRingTimeoutMillis
            val reconnect = settings.millis(Keys.RECONNECT_TIMEOUT, 1..Long.MAX_VALUE) ?: defaults.callReconnectTimeoutMillis
            return CallingSettings(
                incomingCallRingTimeoutMillis = ring,
                callReconnectTimeoutMillis = reconnect,
                disconnectDetectionTimeoutMillis = settings.millis(Keys.DISCONNECT_DETECTION_TIMEOUT, 1..Long.MAX_VALUE) ?: defaults.disconnectDetectionTimeoutMillis,
                providerConnectionTimeoutMillis = settings.millis(Keys.PROVIDER_CONNECTION_TIMEOUT, 1..Long.MAX_VALUE) ?: defaults.providerConnectionTimeoutMillis,
                callMediaConnectionTimeoutMillis = settings.millis(Keys.MEDIA_CONNECTION_TIMEOUT, 1..Long.MAX_VALUE) ?: defaults.callMediaConnectionTimeoutMillis,
                credentialRequestTimeoutMillis = settings.millis(Keys.CREDENTIAL_REQUEST_TIMEOUT, 1..Long.MAX_VALUE) ?: defaults.credentialRequestTimeoutMillis,
                callStepTimeoutMillis = settings.millis(Keys.CALL_STEP_TIMEOUT, 1..Long.MAX_VALUE) ?: defaults.callStepTimeoutMillis,
                callStepMode = settings.callStepMode() ?: defaults.callStepMode,
                callSummaryMaxSamples = settings.count(Keys.CALL_SUMMARY_MAX_SAMPLES) ?: defaults.callSummaryMaxSamples,
                androidTelecomEnabled = settings.flag(Keys.ANDROID_TELECOM_ENABLED) ?: defaults.androidTelecomEnabled,
            )
        }

        private fun connect(json: JsonObject): ConnectRequest {
            val entries = json[Keys.PROVIDERS] as? JsonArray ?: bad(Keys.PROVIDERS, "a list")
            val known = mutableListOf<ProviderConnect>()
            val unknown = mutableListOf<String>()
            entries.forEachIndexed { index, entry ->
                val at = "${Keys.PROVIDERS}[$index]"
                val item = entry as? JsonObject ?: bad(at, "an object")
                val code = item.text(Keys.PROVIDER) ?: bad("$at.${Keys.PROVIDER}", "a provider code")
                val data = item[Keys.PROVIDER_DATA] as? JsonObject ?: bad("$at.${Keys.PROVIDER_DATA}", "an object")
                val provider = CallingProvider.fromCode(code)
                if (provider == null) { unknown += code; return@forEachIndexed }
                if (known.any { it.provider == provider }) throw InvalidBackendDataException("$code is listed twice in ${Keys.PROVIDERS}")
                known += ProviderConnect(provider, data)
            }
            return ConnectRequest(known, settings(json), unknown)
        }
    }
}

/** One provider's connect data, such as identity and login tokens. Only that provider reads [providerData]. */
@ConsistentCopyVisibility
public data class ProviderConnect internal constructor(val provider: CallingProvider, val providerData: JsonObject)

/** The backend's data for one call, as [LokalCallingSdk.call] reads it. */
internal data class CallRequest(
    /** Your backend's ID for this call, fresh for every attempt, including retries. */
    val callId: String,
    val provider: CallingProvider,
    /** The provider's own call data. Only that provider reads it. */
    val providerData: JsonObject,
    /**
     * Free-form data sent along with the invitation, so the other phone sees it too. It isn't verified, so never put
     * secrets in it and never let it grant trust. Keep it small: it rides inside the provider's invitation message.
     */
    val metadata: JsonObject? = null,
    /**
     * Whether your backend wakes the callee's app with a push for this call. True by default. Then, if the callee
     * can't be reached at first, the call keeps ringing while the push wakes their app. False, for example when the
     * callee has no push token: the call ends UNREACHABLE at once instead of ringing for nothing.
     */
    val pushWakesCallee: Boolean = true,
    /** What the call carries: audio, the only type this SDK makes. */
    val callType: CallType = CallType.AUDIO,
    /**
     * How the other phone shows you while it rings: the call data's `title` and `image_url` (https). Sent with the
     * invitation. The ring push's own `title` and `image_url`, when your backend sends them, come first.
     */
    val caller: Caller = Caller(),
) {
    companion object {
        /** Reads the call data; [LokalCallingSdk.call] describes it. Throws [InvalidBackendDataException]. */
        fun fromJson(text: String): CallRequest = call(parse(text))

        /** [fromJson] for data already parsed. */
        fun fromJson(json: JsonElement): CallRequest = call(objectOf(json))

        private fun call(json: JsonObject): CallRequest {
            val callId = json.text(Keys.CALL_ID) ?: bad(Keys.CALL_ID, "text")
            val code = json.text(Keys.PROVIDER) ?: bad(Keys.PROVIDER, "a provider code")
            val provider = CallingProvider.fromCode(code) ?: throw InvalidBackendDataException(
                "${Keys.PROVIDER} \"$code\" isn't known to this SDK (it knows ${CallingProvider.entries.joinToString { it.code }})")
            val data = json[Keys.PROVIDER_DATA] as? JsonObject ?: bad(Keys.PROVIDER_DATA, "an object")
            val metadata = json[Keys.METADATA]?.takeUnless { it is JsonNull }?.let { it as? JsonObject ?: bad(Keys.METADATA, "an object") }
            val push = json[Keys.PUSH_WAKES_CALLEE]?.takeUnless { it is JsonNull }?.let { value ->
                (value as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: bad(Keys.PUSH_WAKES_CALLEE, "true or false")
            } ?: true
            val type = json[Keys.CALL_TYPE]?.takeUnless { it is JsonNull }?.let { value ->
                val code = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: bad(Keys.CALL_TYPE, "text")
                CallType.fromCode(code) ?: throw InvalidBackendDataException(
                    "${Keys.CALL_TYPE} \"$code\" isn't a type this SDK makes (it makes ${CallType.entries.joinToString { it.code }})")
            } ?: CallType.AUDIO
            val shown = withUsableCaller(json, CallerSource.CALL_DATA, callId)
            return CallRequest(callId, provider, data, metadata, push, type, Caller(shown.text(Keys.TITLE), shown.text(Keys.IMAGE_URL)))
        }
    }
}

/**
 * Your backend's answer to a [CredentialRequest]: fresh credentials, such as tokens, for the provider that asked.
 * Only that provider reads [data], so only [fromJson] makes one.
 */
@ConsistentCopyVisibility
public data class CredentialAnswer internal constructor(val data: JsonObject) {
    public companion object {
        /**
         * Reads the backend's credentials: a JSON object, handed to the provider that asked as it is. Each provider's
         * guide describes it. Swift apps use this one: they can't build a nested JsonObject.
         * @throws InvalidBackendDataException when it isn't a JSON object.
         */
        @Throws(InvalidBackendDataException::class)
        public fun fromJson(text: String): CredentialAnswer = CredentialAnswer(parse(text))

        /** [fromJson] for data already parsed. */
        @Throws(InvalidBackendDataException::class)
        public fun fromJson(json: JsonElement): CredentialAnswer = CredentialAnswer(objectOf(json))
    }
}

/**
 * Calling settings from your backend's connect data, the same for every provider. Each has a default, used when the
 * backend leaves it out.
 */
public data class CallingSettings(
    /**
     * How long a call rings before it ends NO_ANSWER: 30 s by default, at most 60 s. A ring push's `expires_at`
     * should be the call's start plus this.
     */
    val incomingCallRingTimeoutMillis: Long = 30_000,
    /** How long a call waits, RECONNECTING, for a dropped connection to come back before it fails CONNECTION_LOST. 30 s by default. */
    val callReconnectTimeoutMillis: Long = 30_000,
    /** Requested interval for detecting a lost peer. Counts toward the reconnect window; applies to the next call. Detection timing depends on the provider. */
    val disconnectDetectionTimeoutMillis: Long = 10_000,
    /** Maximum wait for provider sign-in. */
    val providerConnectionTimeoutMillis: Long = 15_000,
    /** Maximum wait for audio to connect after the call is accepted. */
    val callMediaConnectionTimeoutMillis: Long = 20_000,
    /** Maximum wait for credentials to be fetched or renewed. */
    val credentialRequestTimeoutMillis: Long = 10_000,
    /** Maximum wait for the app's accept check ([CallStepHandler]) to answer. With no answer by then, the call fails. */
    val callStepTimeoutMillis: Long = 10_000,
    /** Whether an accepted call is answered at once, alongside the app's accept check, or after it. */
    val callStepMode: CallStepMode = CallStepMode.PARALLEL,
    /**
     * The most [CallTimeline.samples] a call's summary keeps when it is stored for the app's [CallSummaryUploader].
     * 0, the default, keeps none: the samples are most of a long call's summary, up to about 165 KB, and many
     * backends don't want them for every call. A call with more is thinned evenly, keeping its first and its last.
     * [LokalCallingSdk.callSummaries] gives them all either way.
     */
    val callSummaryMaxSamples: Int = 0,
    /**
     * Whether calls are registered with Android's Telecom, on Android 8 and newer: true by default. Telecom lets a
     * headset, a watch or a car answer and end a call, and holds it for a mobile call. With false, calls work as
     * they did before Telecom, for a phone or a release where Telecom misbehaves. iOS ignores it.
     */
    val androidTelecomEnabled: Boolean = true,
) {
    init {
        require(incomingCallRingTimeoutMillis in 1..MAX_RING_TIMEOUT_MILLIS) { "incomingCallRingTimeoutMillis must be 1 to $MAX_RING_TIMEOUT_MILLIS" }
        require(callReconnectTimeoutMillis > 0) { "callReconnectTimeoutMillis must be above 0" }
        require(disconnectDetectionTimeoutMillis > 0) { "disconnectDetectionTimeoutMillis must be above 0" }
        require(providerConnectionTimeoutMillis > 0) { "providerConnectionTimeoutMillis must be above 0" }
        require(callMediaConnectionTimeoutMillis > 0) { "callMediaConnectionTimeoutMillis must be above 0" }
        require(credentialRequestTimeoutMillis > 0) { "credentialRequestTimeoutMillis must be above 0" }
        require(callStepTimeoutMillis > 0) { "callStepTimeoutMillis must be above 0" }
        require(callSummaryMaxSamples >= 0) { "callSummaryMaxSamples must be 0 or above" }
    }

    public companion object {
        /** The longest ring: the other phone ignores invitations that claim to ring for longer. */
        public const val MAX_RING_TIMEOUT_MILLIS: Long = 60_000
    }
}

/** The backend's data doesn't have the shape the SDK reads. The message names the key. */
public class InvalidBackendDataException(message: String) : IllegalArgumentException(message)

/**
 * Marks [LokalCallingSdk.call], which throws [InvalidBackendDataException] when the backend's call data can't be
 * read. The data comes from outside the app, so the caller must be ready for that:
 *
 * ```kotlin
 * @OptIn(ThrowsInvalidBackendData::class)
 * fun startCall(callData: JsonElement) {
 *     try {
 *         LokalCallingSdk.call(callData)
 *     } catch (e: InvalidBackendDataException) {
 *         // No call started. e.message names the key.
 *     }
 * }
 * ```
 */
@RequiresOptIn(
    message = "This throws InvalidBackendDataException when the backend's call data can't be read. Wrap the call in " +
        "try/catch, then add @OptIn(ThrowsInvalidBackendData::class) to the calling function.",
    level = RequiresOptIn.Level.ERROR,
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION)
public annotation class ThrowsInvalidBackendData

private val json = Json { ignoreUnknownKeys = true }

private fun objectOf(element: JsonElement): JsonObject =
    element as? JsonObject ?: throw InvalidBackendDataException("the data must be a JSON object")

private fun parse(text: String): JsonObject = try {
    objectOf(json.parseToJsonElement(text))
} catch (e: InvalidBackendDataException) {
    throw e
} catch (e: IllegalArgumentException) {
    throw InvalidBackendDataException("the data isn't valid JSON: ${e.message}")
}

private fun JsonObject.millis(key: String, range: LongRange): Long? {
    val value = this[key]?.takeUnless { it is JsonNull } ?: return null
    val number = (value as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
    val limit = if (range.last == Long.MAX_VALUE) "above ${range.first - 1}" else "${range.first} to ${range.last}"
    if (number == null || number !in range) bad("${Keys.SETTINGS}.$key", "a whole number of milliseconds, $limit")
    return number
}

private fun JsonObject.count(key: String): Int? {
    val value = this[key]?.takeUnless { it is JsonNull } ?: return null
    return (value as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it >= 0 } ?: bad("${Keys.SETTINGS}.$key", "a whole number, 0 or above")
}

private fun JsonObject.flag(key: String): Boolean? {
    val value = this[key]?.takeUnless { it is JsonNull } ?: return null
    return (value as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: bad("${Keys.SETTINGS}.$key", "true or false")
}

private fun JsonObject.callStepMode(): CallStepMode? {
    val value = this[Keys.CALL_STEP_MODE]?.takeUnless { it is JsonNull } ?: return null
    val code = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
    return code?.let { CallStepMode.fromCode(it) }
        ?: bad("${Keys.SETTINGS}.${Keys.CALL_STEP_MODE}", CallStepMode.entries.joinToString(" or ") { "\"${it.code}\"" })
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** Where backend data that shows the caller came from, as reports name it. */
internal enum class CallerSource(val label: String) { CALL_DATA("call data"), RING_PUSH("ring push") }

/**
 * [data] without a `title` that isn't text or an `image_url` that isn't an https link. They only show the caller, so
 * a bad one never stops a call: it's left out, the caller's name and photo fall back, and it's reported.
 */
internal fun withUsableCaller(data: JsonObject, source: CallerSource, callId: String): JsonObject {
    val unusable = buildMap {
        data[Keys.TITLE]?.takeUnless { it is JsonNull || data.text(Keys.TITLE) != null }?.let { put(Keys.TITLE, it) }
        data[Keys.IMAGE_URL]?.takeUnless { it is JsonNull || data.text(Keys.IMAGE_URL)?.startsWith("https://") == true }?.let { put(Keys.IMAGE_URL, it) }
    }
    for ((key, value) in unusable) {
        val expected = if (key == Keys.TITLE) "text" else "an https link"
        Log.unexpected("ignored_caller_data", mapOf("source" to source.label, "key" to key, "value" to value.toString(), "call_id" to callId)) {
            "Ignored the ${source.label}'s $key: it must be $expected, value=$value, callId=$callId"
        }
    }
    return if (unusable.isEmpty()) data else JsonObject(data - unusable.keys)
}

private fun bad(key: String, expected: String): Nothing = throw InvalidBackendDataException("$key must be $expected")
