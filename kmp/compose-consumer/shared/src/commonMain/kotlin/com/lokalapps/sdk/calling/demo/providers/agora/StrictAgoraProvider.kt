package com.lokalapps.sdk.calling.demo.providers.agora

import com.lokalapps.sdk.calling.demo.backend.*
import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.providers.*

import com.lokalapps.sdk.calling.CallingProvider
import com.lokalapps.sdk.calling.CredentialRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.*
import kotlin.random.Random

/**
 * Agora's SDK provider with a strict backend, as some providers have: users must be created first, every job takes
 * about a second, each call gets its own room, and the tester can make any job fail. Its fields differ from Agora's
 * too: one session token, no channel to set, nothing typed by hand. It proves the demo copes with a provider unlike
 * Agora, while calls still go through Agora between two real phones.
 */
internal class StrictAgoraProvider(source: TokenSource) : DemoProvider {
    override val id = "agora-strict"
    override val provider = CallingProvider.AGORA
    override val name = "Agora · strict backend"
    override val backend = StrictBackend(source)

    override val fields = listOf(
        // Made by the backend only: this provider takes no typed credentials, so the App ID never shows.
        SetupField(APP_ID, "App ID", SetupField.Kind.CREDENTIAL),
        SetupField(SESSION_TOKEN, "Session token", SetupField.Kind.CREDENTIAL, multiline = true, generatedLabel = "Session token"),
    )
    override val defaultSettings = emptyMap<String, String>()
    override val setupNote = "This backend creates each user, then issues a session token. Each call gets its own room."
    override fun manualNote(userId: String) = ""
    override fun summary(setup: DemoSetup) = "a new room per call"
    override fun problem(setup: DemoSetup): String? = when {
        setup[APP_ID].isBlank() || setup[SESSION_TOKEN].isBlank() -> "Wait for the backend's session token, or tap Refresh token."
        else -> null
    }

    override fun connectData(setup: DemoSetup) = buildJsonObject {
        put("app_id", setup[APP_ID]); put("user_id", agoraUserId(setup.userId)); put("rtm_token", setup[SESSION_TOKEN])
    }

    // The room and its token come from prepareCall.
    override fun callData(setup: DemoSetup) = buildJsonObject {
        put("peer_id", agoraUserId(setup.peerId)); put("channel_name", setup[ROOM]); put("rtc_token", setup[ROOM_TOKEN])
    }

    override fun tokenAnswer(setup: DemoSetup) = buildJsonObject { put("rtm_token", setup[SESSION_TOKEN]); put("rtc_token", setup[SESSION_TOKEN]) }
    override val invalidTokenAnswer = buildJsonObject { put("rtm_token", "invalid"); put("rtc_token", "invalid") }
    override fun ringPushData(providerData: JsonObject, callerId: String) = buildJsonObject {
        put("caller_id", agoraUserId(callerId)); put("channel_name", (providerData["channel_name"] as? JsonPrimitive)?.content.orEmpty())
    }
    override fun peerOf(providerData: JsonObject): String? = (providerData["peer_id"] as? JsonPrimitive)?.content
    override val newUserNote = "Use a number from 1 to 4294967295 as the ID. This backend creates users itself, on each phone separately: it keeps them in memory until the app restarts."

    companion object {
        const val APP_ID = "app_id"
        const val SESSION_TOKEN = "session_token"
        /** A call's room and its token, set by prepareCall. */
        const val ROOM = "room"
        const val ROOM_TOKEN = "room_token"
        /** The channel a session token's audio part is for, before any room. */
        const val LOBBY = "strict-lobby"

        fun local() = StrictAgoraProvider(LocalTokenSource(LocalAgoraBuildConfig.appId, LocalAgoraBuildConfig.certificate))
    }
}

/**
 * The strict backend: users live in memory and must be created, tokens are Agora's but issued after a delay, and
 * each call's room is a fresh channel with its own token. Each job can be switched to fail.
 */
internal class StrictBackend(private val source: TokenSource, private val jobMillis: Long = 1_000) : DemoBackend {
    override val capabilities = BackendCapabilities(createsUsers = true, tokenLifetime = false, manualCredentials = false, preparesCalls = true)
    override val configurationError: String? get() = source.configurationError
    override val setupGuide = AgoraBackend(source).setupGuide
    override var lifetimeSeconds: Int
        get() = source.lifetimeSeconds
        set(value) { source.lifetimeSeconds = value }

    private val created = mutableSetOf<String>()
    private val failing = MutableStateFlow(SWITCHES.map { (key, label) -> BackendSwitch(key, label, false) })
    override val switches: StateFlow<List<BackendSwitch>> = failing.asStateFlow()
    override fun setSwitch(key: String, on: Boolean) = failing.update { list -> list.map { if (it.key == key) it.copy(on = on) else it } }
    private fun failIf(key: String, message: String) { if (failing.value.any { it.key == key && it.on }) throw BackendException(message) }

    override suspend fun userReady(userId: String): Boolean { delay(jobMillis / 4); return userId in created }

    override suspend fun createUser(user: DemoUser) {
        delay(jobMillis)
        failIf(FAIL_USERS, "The backend refused to create ${user.id} (test switch).")
        created += user.id
    }

    override suspend fun issueCredentials(setup: DemoSetup, lifetimeSeconds: Int): DemoSetup = issue(setup, LOBBY, lifetimeSeconds)

    private suspend fun issue(setup: DemoSetup, channel: String, lifetimeSeconds: Int): DemoSetup {
        delay(jobMillis)
        if (setup.userId !in created) throw BackendException("${setup.userId} doesn't exist on this backend. Create them first.")
        failIf(FAIL_TOKENS, "The backend refused to issue a token (test switch).")
        val token = source.issue(setup.userId, channel, lifetimeSeconds).token
        return setup.copy(values = setup.values + mapOf(StrictAgoraProvider.APP_ID to source.appId, StrictAgoraProvider.SESSION_TOKEN to token))
    }

    /** One combined token answers every item: for the call's room when a media token is asked for, else a new session token. */
    override suspend fun answer(request: CredentialRequest, current: DemoSetup, lifetimeSeconds: Int): DemoSetup {
        val ask = DemoTokenRequest(request.data)
        require(ask.userId == current.userId) { "The token request must belong to the connected user." }
        val room = ask.mediaChannel ?: return issue(current, LOBBY, lifetimeSeconds)
        return issue(current, room, lifetimeSeconds).with(StrictAgoraProvider.ROOM, room)
    }

    /** A fresh room for each call, with the caller's token for it. */
    override suspend fun prepareCall(setup: DemoSetup): DemoSetup {
        delay(jobMillis)
        failIf(FAIL_ROOMS, "The backend couldn't make a room (test switch).")
        val room = "room-${Random.nextInt(100_000, 999_999)}"
        val token = source.issue(setup.userId, room, lifetimeSeconds).token
        return setup.with(StrictAgoraProvider.ROOM, room).with(StrictAgoraProvider.ROOM_TOKEN, token)
    }

    private companion object {
        const val LOBBY = StrictAgoraProvider.LOBBY
        const val FAIL_USERS = "fail-users"
        const val FAIL_TOKENS = "fail-tokens"
        const val FAIL_ROOMS = "fail-rooms"
        val SWITCHES = listOf(FAIL_USERS to "Creating users fails", FAIL_TOKENS to "Issuing tokens fails", FAIL_ROOMS to "Making rooms fails")
    }
}
