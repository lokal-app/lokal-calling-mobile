package com.lokalapps.sdk.calling.demo.providers.agora

import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.providers.*

import com.lokalapps.sdk.calling.CallingProvider
import kotlinx.serialization.json.*

/** Agora: a channel to set, and an App ID and one combined RTC and RTM token, which [AgoraBackend] makes. */
internal class AgoraDemoProvider(private val source: TokenSource) : DemoProvider {
    override val id = "agora"
    override val provider = CallingProvider.AGORA
    override val name = "Agora"
    override val backend = AgoraBackend(source)

    override val fields = listOf(
        SetupField(CHANNEL, "RTC channel", SetupField.Kind.SETTING),
        SetupField(APP_ID, "Agora App ID", SetupField.Kind.CREDENTIAL),
        // The demo's token is one combined token, so only one is shown while the demo makes it.
        SetupField(RTM_TOKEN, "RTM token", SetupField.Kind.CREDENTIAL, multiline = true, generatedLabel = "RTC + RTM token"),
        SetupField(RTC_TOKEN, "RTC token", SetupField.Kind.CREDENTIAL, multiline = true),
    )
    override val defaultSettings = mapOf(CHANNEL to DEFAULT_CHANNEL)
    override val setupNote = "Generate tokens here or enter your own for this user and channel."
    override fun manualNote(userId: String) = "Use tokens for user $userId and the channel above. A combined RTC + RTM token can go in both " +
        "fields. Manual tokens are used as entered; replace them when they expire."
    override fun summary(setup: DemoSetup) = "channel ${setup[CHANNEL]}"

    override fun problem(setup: DemoSetup): String? = when {
        setup[APP_ID].let { it.length != 32 || !it.all { c -> c.isDigit() || c.lowercaseChar() in 'a'..'f' } } -> "Enter a valid 32-character Agora App ID."
        setup[RTM_TOKEN].isBlank() || setup[RTC_TOKEN].isBlank() -> "Enter both RTM and RTC tokens, or tap Refresh token to generate them."
        setup[CHANNEL].isBlank() || setup[CHANNEL].encodeToByteArray().size > 64 -> "Enter a channel of 1–64 UTF-8 bytes."
        else -> null
    }

    // No audio token here: it belongs to one call's channel, so it comes with the call or from the token answer.
    override fun connectData(setup: DemoSetup) = buildJsonObject {
        put("app_id", setup[APP_ID]); put("user_id", agoraUserId(setup.userId)); put("rtm_token", setup[RTM_TOKEN])
    }

    override fun callData(setup: DemoSetup) = buildJsonObject {
        put("peer_id", agoraUserId(setup.peerId)); put("channel_name", setup[CHANNEL]); put("rtc_token", setup[RTC_TOKEN])
    }

    /**
     * With the channel the screen starts with, each call gets a room of its own, named by its call ID, and a token for
     * it: two calls at once in one room would hear each other. A channel the tester typed is kept, and so is anything
     * entered by hand or edited in the call document, as those tokens are for the channel they name.
     */
    override fun forCall(providerData: JsonObject, callId: String, setup: DemoSetup): JsonObject {
        val untouched = setup[CHANNEL] == DEFAULT_CHANNEL && providerData["channel_name"] == JsonPrimitive(DEFAULT_CHANNEL) &&
            providerData["rtc_token"] == JsonPrimitive(setup[RTC_TOKEN])
        if (setup.manualCredentials || !untouched) return providerData
        return JsonObject(providerData + ("channel_name" to JsonPrimitive(callId)) + ("rtc_token" to JsonPrimitive(source.issue(setup.userId, callId).token)))
    }

    override fun tokenAnswer(setup: DemoSetup) = buildJsonObject { put("rtm_token", setup[RTM_TOKEN]); put("rtc_token", setup[RTC_TOKEN]) }

    override val invalidTokenAnswer = buildJsonObject { put("rtm_token", "invalid"); put("rtc_token", "invalid") }


    override fun ringPushData(providerData: JsonObject, callerId: String) = buildJsonObject {
        put("caller_id", agoraUserId(callerId)); put("channel_name", (providerData["channel_name"] as? JsonPrimitive)?.content.orEmpty())
    }

    override fun peerOf(providerData: JsonObject): String? = (providerData["peer_id"] as? JsonPrimitive)?.content

    /** The SDK's Agora data carries a user ID as a number, so the same rule as [agoraUserId], and Agora's own range. */
    override fun newUserProblem(id: String): String? =
        if (id.toLongOrNull()?.takeIf { it.toString() == id && it in 1L..4294967295L } == null)
            "Agora needs a number from 1 to 4294967295 as the ID, with no leading zeros." else null

    override val newUserNote = "Use a number from 1 to 4294967295 as the ID: Agora knows users by number. Agora needs no setup, and the demo makes its tokens."

    companion object {
        // Field keys.
        const val CHANNEL = "channel"
        const val APP_ID = "app_id"
        const val RTM_TOKEN = "rtm_token"
        const val RTC_TOKEN = "rtc_token"

        /** The channel the credentials screen starts with. Left as it is, each call gets a room of its own. */
        const val DEFAULT_CHANNEL = "cmp-audio-poc"
        /** Agora's ring time when the connect data doesn't set `invitationTimeoutMillis`. */

        /** Made from the workspace-root local.properties at build time. */
        fun local() = AgoraDemoProvider(LocalTokenSource(LocalAgoraBuildConfig.appId, LocalAgoraBuildConfig.certificate))
    }
}

