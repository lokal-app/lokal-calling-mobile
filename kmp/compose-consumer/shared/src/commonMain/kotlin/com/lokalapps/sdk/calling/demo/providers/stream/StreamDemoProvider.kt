package com.lokalapps.sdk.calling.demo.providers.stream

import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.providers.*

import com.lokalapps.sdk.calling.CallingProvider
import kotlinx.serialization.json.*

/** Stream: an API key and one user token, which [StreamBackend] makes. A call needs nothing made first. */
internal class StreamDemoProvider(tokens: StreamTokens) : DemoProvider {
    override val id = "stream"
    override val provider = CallingProvider.STREAM
    override val name = "Stream"
    override val backend = StreamBackend(tokens)

    override val fields = listOf(
        SetupField(API_KEY, "Stream API key", SetupField.Kind.CREDENTIAL, generatedLabel = "Stream API key"),
        SetupField(USER_TOKEN, "User token", SetupField.Kind.CREDENTIAL, multiline = true, generatedLabel = "User token"),
    )
    override val defaultSettings = emptyMap<String, String>()
    override val setupNote = "Generate a user token here or enter your own for this user."
    override fun manualNote(userId: String) = "Use a token for user $userId. A manual token is used as entered; replace it when it expires."
    override fun summary(setup: DemoSetup) = "call type $CALL_TYPE"

    override fun problem(setup: DemoSetup): String? = when {
        setup[API_KEY].isBlank() -> "Enter a Stream API key."
        setup[USER_TOKEN].isBlank() -> "Enter a user token, or tap Refresh token to generate one."
        else -> null
    }

    override fun connectData(setup: DemoSetup) = buildJsonObject {
        put("api_key", setup[API_KEY]); put("user_id", setup.userId); put("user_token", setup[USER_TOKEN])
        put("server_id", SERVER_ID)
        // The caller's audio joins while the call rings, so the demo shows the shorter wait after the answer.
        put("join_while_ringing", true)
    }

    override fun callData(setup: DemoSetup) = buildJsonObject { put("peer_id", setup.peerId); put("stream_call_type", CALL_TYPE) }

    override fun tokenAnswer(setup: DemoSetup) = buildJsonObject { put("user_token", setup[USER_TOKEN]) }

    override val invalidTokenAnswer = buildJsonObject { put("user_token", "invalid") }

    override fun ringPushData(providerData: JsonObject, callerId: String) = buildJsonObject {
        put("stream_call_type", (providerData["stream_call_type"] as? JsonPrimitive)?.content ?: CALL_TYPE)
    }

    /** An outgoing call's data names the peer, an incoming call's names the caller. */
    override fun peerOf(providerData: JsonObject): String? =
        ((providerData["peer_id"] ?: providerData["caller_id"]) as? JsonPrimitive)?.content

    override val newUserNote = "Stream creates a user when they first sign in. Sign both users in once before one calls the other."

    companion object {
        // Field keys.
        const val API_KEY = "api_key"
        const val USER_TOKEN = "user_token"

        /** Stream's call type for the demo's calls. */
        const val CALL_TYPE = "default"
        /** The Stream user the demo's backend sends its messages as. */
        const val SERVER_ID = "lokal-demo-server"

        /** Made from the workspace-root local.properties at build time. */
        fun local() = StreamDemoProvider(StreamTokens(LocalStreamBuildConfig.apiKey, LocalStreamBuildConfig.secret))
    }
}
