package com.lokalapps.sdk.calling.demo.providers.stream

import com.lokalapps.sdk.calling.demo.backend.*
import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.providers.stream.StreamDemoProvider.Companion.API_KEY
import com.lokalapps.sdk.calling.demo.providers.stream.StreamDemoProvider.Companion.USER_TOKEN

import com.lokalapps.sdk.calling.CallingProvider
import com.lokalapps.sdk.calling.CredentialRequest
import com.lokalapps.sdk.core.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.contentOrNull

/**
 * Stream's backend, played by the demo: user tokens are signed here with the API key and secret. Stream creates a
 * user when they first connect, so both users must have signed in once before one can ring the other.
 */
internal class StreamBackend(private val tokens: StreamTokens) : DemoBackend {
    // Ending a call needs the secret, for the server's token. Tokens typed by hand can still make calls without it.
    override val capabilities get() = BackendCapabilities(endsCalls = tokens.configurationError == null)
    override val configurationError: String? get() = tokens.configurationError
    override val setupGuide = SetupGuide(
        steps = listOf(
            "In Stream's dashboard, open your Video app and copy its API key and secret.",
            "Add them to local.properties at the workspace root, next to kmp and react-native.",
            "Rebuild and reinstall the demo on both phones: the keys are read at build time.",
        ),
        file = "local.properties (workspace root)",
        snippet = "STREAM_API_KEY=<API key>\nSTREAM_API_SECRET=<API secret>",
    )
    override var lifetimeSeconds: Int
        get() = tokens.lifetimeSeconds
        set(value) { tokens.lifetimeSeconds = value }

    override suspend fun issueCredentials(setup: DemoSetup, lifetimeSeconds: Int): DemoSetup {
        if (setup.manualCredentials) return setup
        return setup.copy(values = setup.values + mapOf(API_KEY to tokens.apiKey, USER_TOKEN to tokens.issue(setup.userId, lifetimeSeconds)))
    }

    /** Sends the call a custom event from the backend's own user: the SDK's "end", and a message for the app. */
    override suspend fun endCall(callId: String, providerData: JsonObject): JsonObject {
        val type = (providerData["stream_call_type"] as? JsonPrimitive)?.contentOrNull ?: StreamDemoProvider.CALL_TYPE
        val server = StreamDemoProvider.SERVER_ID
        // Stream refuses an event from a user it doesn't know. Creating one that exists changes nothing.
        post("users", buildJsonObject { put("users", buildJsonObject { put(server, buildJsonObject { put("id", server) }) }) })
        val event = buildJsonObject {
            put("user_id", server)
            put("custom", buildJsonObject {
                put("lokal_calling", buildJsonObject { put("call_id", callId); put("action", "end") })
                put("app", buildJsonObject { put("type", "CALL_ENDED"); put("reason", "demo") })
            })
        }
        post("video/call/$type/$callId/event", event)
        return event
    }

    /** Calls Stream's server API as the backend. A request that can't reach Stream is an ordinary failure, such as no network. */
    private suspend fun post(path: String, body: JsonObject) {
        val answer = try {
            postJson(
                "https://video.stream-io-api.com/api/v2/$path?api_key=${tokens.apiKey}",
                mapOf("Authorization" to tokens.server(), "stream-auth-type" to "jwt"), body.toString(),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(throwable = e) { "The demo's request to Stream failed: $path" }
            throw BackendException("Stream couldn't be reached" + (e.message?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "."))
        }
        if (answer.status !in 200..299) throw BackendException("Stream answered ${answer.status} to $path: ${answer.body}")
    }

    override suspend fun answer(request: CredentialRequest, current: DemoSetup, lifetimeSeconds: Int): DemoSetup {
        require(request.provider == CallingProvider.STREAM) { "This token request is for ${request.provider.code}, not Stream." }
        require((request.data["user_id"] as? JsonPrimitive)?.contentOrNull == current.userId) { "The token request must belong to the connected user." }
        return issueCredentials(current, lifetimeSeconds)
    }
}
