package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.agora.common.*
import com.lokalapps.sdk.calling.agora.signaling.*

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.core.testkit.RecordingLogger
import com.lokalapps.sdk.core.testkit.runSdkTest
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

/** Messages from the backend's own Signaling user: the connect data's `server_id`. */
@OptIn(ExperimentalCoroutinesApi::class)
class CallCoordinatorServerTest : CallCoordinatorTestBase() {
    private val withServer get() = config.copy(options = config.options.copy(serverId = "server"))

    /** The backend's message: [call] in the phone-to-phone format, with an app part beside it. */
    private fun fromBackend(call: String) = buildJsonObject {
        put("lokal_calling", Json.parseToJsonElement(call).jsonObject)
        put("app", buildJsonObject { put("type", "CALL_ENDED") })
    }.toString()

    @Test fun theConnectDataNamesTheBackendsSender() {
        val data = buildJsonObject { put("app_id", "a".repeat(32)); put("user_id", 1001); put("rtm_token", "rtm"); put("server_id", "server") }
        assertEquals("server", Json.decodeFromJsonElement(AgoraConnectPayload.serializer(), data).configuration(CallingSettings()).options.serverId)
        val without = buildJsonObject { put("app_id", "a".repeat(32)); put("user_id", 1001); put("rtm_token", "rtm") }
        assertNull(Json.decodeFromJsonElement(AgoraConnectPayload.serializer(), without).configuration(CallingSettings()).options.serverId)
    }

    @Test fun theBackendsEndEndsTheCurrentCallAndTellsTheOtherPhone() = runTest {
        val (s, b) = ready(withServer)
        val id = accepted(s, b)
        b.events.onMessage("server", fromBackend(message(SignalAction.END, id))); runCurrent()
        assertNull(s.state.value.active)
        assertEquals(CallEndReason.ENDED_BY_SERVER, s.state.value.lastEndReason)
        assertFalse(b.engine)
        assertEquals(SignalAction.END, b.sent.last().action)
        assertEquals("ENDED_BY_SERVER", b.sent.last().endReason)
        assertEquals("1002", b.sentTo.last())
    }

    @Test fun theBackendCanOnlyEndTheCurrentCall() = runTest {
        val (s, b) = ready(withServer)
        val id = accepted(s, b)
        for (body in listOf(
            fromBackend(message(SignalAction.END, "another-call")),
            fromBackend(message(SignalAction.END, id, channel = "another-room")),
            fromBackend(message(SignalAction.REJECT, id)),
            // A bare call message, without the backend's envelope.
            message(SignalAction.END, id),
            "garbage",
        )) {
            b.events.onMessage("server", body); runCurrent()
            assertEquals(id, s.state.value.active?.callId, body)
        }
    }

    @Test fun theBackendsMessagesTheSdkCannotUseAreReported() = runSdkTest { log ->
        val (s, b) = ready(withServer)
        val forApp = mutableListOf<JsonObject>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { s.backendMessages.collect { forApp += it } }
        val id = accepted(s, b)
        val noCallId = buildJsonObject {
            put("lokal_calling", buildJsonObject { put("action", "end") })
            put("app", buildJsonObject { put("type", "GAME_SWITCHED") })
        }.toString()
        for (body in listOf("garbage", noCallId, fromBackend(message(SignalAction.REJECT, id)))) {
            b.events.onMessage("server", body); runCurrent()
        }
        // An end for another call is normal: both phones get the backend's end, and each tells the other.
        b.events.onMessage("server", fromBackend(message(SignalAction.END, "another-call"))); runCurrent()

        // The test call's setup reports its own non-fatal (a token answer without a token), so look only at these.
        val reports = log.entries.filter { it.level == RecordingLogger.Level.NON_FATAL && it.extras["event"].orEmpty().endsWith("_server_message") }
        assertEquals(listOf("unreadable_server_message", "unreadable_server_message", "ignored_server_message"), reports.map { it.extras["event"] })
        assertEquals("garbage", reports[0].extras["body"])
        assertEquals(noCallId, reports[1].extras["body"])
        assertEquals(id, reports[2].extras["call_id"])
        assertEquals("reject", reports[2].extras["action"])
        assertTrue(reports.all { it.extras["provider"] == "agora" })
        // The app part still reaches the app when the call part can't be read.
        assertEquals("GAME_SWITCHED", forApp.first()["type"]?.jsonPrimitive?.content)
        assertEquals(id, s.state.value.active?.callId)
    }

    @Test fun theBackendCannotStartACall() = runTest {
        val (s, b) = ready(withServer)
        b.events.onMessage("server", fromBackend(message(SignalAction.INVITE, "from-the-backend"))); runCurrent()
        assertNull(s.state.value.active)
        assertTrue(b.sent.isEmpty())
    }

    @Test fun withoutServerIdTheBackendsSenderIsAStranger() = runTest {
        val (s, b) = ready()
        val forApp = mutableListOf<JsonObject>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { s.backendMessages.collect { forApp += it } }
        val id = accepted(s, b)
        b.events.onMessage("server", fromBackend(message(SignalAction.END, id))); runCurrent()
        b.events.onMessage("server", message(SignalAction.END, id)); runCurrent()
        assertEquals(id, s.state.value.active?.callId)
        assertTrue(forApp.isEmpty())
    }

    @Test fun theAppPartOfEachBackendMessageReachesTheAppOnce() = runTest {
        val (s, b) = ready(withServer)
        val forApp = mutableListOf<JsonObject>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { s.backendMessages.collect { forApp += it } }
        val recharge = buildJsonObject { put("type", "IN_CALL_RECHARGE"); put("balance", 1015) }
        b.events.onMessage("server", buildJsonObject { put("app", recharge) }.toString()); runCurrent()
        assertEquals(listOf(recharge), forApp)

        // With an end beside it: both parts count, even when the end is for no call here.
        b.events.onMessage("server", fromBackend(message(SignalAction.END, "no-such-call"))); runCurrent()
        assertEquals(2, forApp.size)
        assertEquals("CALL_ENDED", forApp.last()["type"]?.jsonPrimitive?.content)

        // The other phone's messages carry nothing for the app.
        b.events.onMessage("1002", buildJsonObject { put("app", recharge) }.toString()); runCurrent()
        assertEquals(2, forApp.size)
    }
}
