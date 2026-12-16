package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.agora.common.*
import com.lokalapps.sdk.calling.agora.signaling.*

import com.lokalapps.sdk.calling.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CallCoordinatorCredentialsTest : CallCoordinatorTestBase() {
    @Test fun mediaTokenComesFromTheCallThenTheHost() = runTest {
        val asked = mutableListOf<JsonObject>()
        var answer: JsonObject? = buildJsonObject { put("rtm_token", "host-rtm"); put("rtc_token", "host-token") }
        val (s, b) = ready(credentials = CredentialSource { asked += it; answer })
        suspend fun answered(request: AgoraCallRequest): String {
            assertIs<CommandResult.Accepted>(s.startCall(request)); val id = assertNotNull(s.state.value.active).callId
            b.events.onMessage("1002", message(SignalAction.ACCEPT, id)); runCurrent()
            return id
        }
        s.hangup(answered(AgoraCallRequest(nextCallId(), "1002", "first", rtcToken = "call-token"))); runCurrent()
        assertEquals("call-token", b.joinedTokens.last())
        assertTrue(asked.isEmpty())
        s.hangup(answered(AgoraCallRequest("business", "1002", "first"))); runCurrent()
        assertEquals("host-token", b.joinedTokens.last())
        // The same request renewed the Signaling token.
        assertEquals(Json.parseToJsonElement("""{"user_id":1001,"tokens":[{"scope":"signaling"},{"scope":"media","channel_name":"first","call_id":"business"}]}"""), asked.single())
        assertEquals(listOf("host-rtm"), b.renewedTokens)
        // Nothing else is tried: audio tokens belong to one channel, so there is no connect-time fallback.
        answer = null
        answered(AgoraCallRequest(nextCallId(), "1002", "first")); runCurrent()
        assertEquals(CallingErrorCode.CREDENTIAL_FAILURE, s.state.value.error?.code)
        assertEquals(2, b.joinedTokens.size)
    }

    @Test fun withoutAnyMediaTokenTheCallFailsWithACredentialError() = runTest {
        val (s, b) = ready(credentials = CredentialSource { null })
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first"))); val id = assertNotNull(s.state.value.active).callId
        b.events.onMessage("1002", message(SignalAction.ACCEPT, id)); runCurrent()
        assertEquals(CallingErrorCode.CREDENTIAL_FAILURE, s.state.value.error?.code)
        assertNull(s.state.value.active)
        assertTrue(b.joined.isEmpty())
        assertTrue(s.state.value.ready)
    }

    @Test fun expiringTokensAreRenewedFromTheHostWithoutDisconnecting() = runTest {
        val asked = mutableListOf<JsonObject>()
        val (s, b) = ready(credentials = CredentialSource { asked += it; buildJsonObject { put("rtm_token", "new-rtm"); put("rtc_token", "new-rtc") } })
        b.events.onCredentialsExpiring(AgoraCredentialScope.SIGNALING); runCurrent()
        assertEquals(listOf("new-rtm"), b.renewedTokens)
        assertEquals(Json.parseToJsonElement("""{"user_id":1001,"tokens":[{"scope":"signaling"}]}"""), asked.single())
        assertTrue(s.state.value.ready)
        b.events.onCredentialsExpiring(AgoraCredentialScope.MEDIA, "old-call"); runCurrent()
        // An audio token belongs to a call: with none, the host isn't asked.
        b.events.onCredentialsExpiring(AgoraCredentialScope.MEDIA); runCurrent()
        assertEquals(1, asked.size)
        assertEquals(1, b.renewals)
        val id = accepted(s, b)
        // Joining the call's audio renewed Signaling too, then the expiring audio token renews both.
        b.events.onCredentialsExpiring(AgoraCredentialScope.MEDIA, id); runCurrent()
        assertEquals(listOf("new-rtm", "new-rtm", "new-rtm", "new-rtc"), b.renewedTokens)
        assertEquals(both(id), asked.last())
    }

    @Test fun duringACallsAudioOneRequestRenewsBothTokens() = runTest {
        val asked = mutableListOf<JsonObject>()
        val (s, b) = ready(credentials = CredentialSource { asked += it; buildJsonObject { put("rtm_token", "new-rtm"); put("rtc_token", "new-rtc") } })
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first", rtcToken = "call-token")))
        val id = assertNotNull(s.state.value.active).callId
        // Still ringing: no audio to renew yet.
        b.events.onCredentialsExpiring(AgoraCredentialScope.SIGNALING); runCurrent()
        assertEquals(Json.parseToJsonElement("""{"user_id":1001,"tokens":[{"scope":"signaling"}]}"""), asked.last())
        b.events.onMessage("1002", message(SignalAction.ACCEPT, id)); runCurrent()
        b.events.onLocalJoined(id); runCurrent()
        b.events.onCredentialsExpiring(AgoraCredentialScope.SIGNALING); runCurrent()
        assertEquals(both(id), asked.last())
        // The call's own audio token meant no request when it joined.
        assertEquals(2, asked.size)
        assertEquals(listOf("new-rtm", "new-rtm", "new-rtc"), b.renewedTokens)
    }

    @Test fun aTokenMissingFromABothTokensAnswerFailsOnlyItsOwnRenewal() = runTest {
        val (s, b) = ready(credentials = CredentialSource { buildJsonObject { put("rtc_token", "new-rtc") } })
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first", rtcToken = "call-token")))
        val id = assertNotNull(s.state.value.active).callId
        b.events.onMessage("1002", message(SignalAction.ACCEPT, id)); runCurrent()
        b.events.onLocalJoined(id); runCurrent()
        b.events.onCredentialsExpiring(AgoraCredentialScope.SIGNALING); runCurrent()
        assertEquals(listOf("new-rtc"), b.renewedTokens)
        assertEquals(id, s.state.value.active?.callId)
    }

    @Test fun aHangUpDuringASlowRenewalEndsTheCallAtOnce() = runTest {
        val (s, b) = ready(credentials = CredentialSource { buildJsonObject { put("rtm_token", "new-rtm"); put("rtc_token", "new-rtc") } })
        val id = accepted(s, b)
        // Agora is slow to answer the Signaling renewal.
        val answer = CompletableDeferred<Unit>(); b.renewalWait = answer
        b.events.onCredentialsExpiring(AgoraCredentialScope.SIGNALING); runCurrent()
        assertEquals("new-rtm", b.renewedTokens.last())
        val before = currentTime
        assertIs<CommandResult.Accepted>(s.hangup(id)); runCurrent()
        assertEquals(before, currentTime)
        assertNull(s.state.value.active)
        answer.complete(Unit); runCurrent()
        assertTrue(s.state.value.ready)
    }

    @Test fun aRenewalAgoraNeverAnswersTimesOutAndKeepsTheSession() = runTest {
        val (s, b) = ready(credentials = CredentialSource { buildJsonObject { put("rtm_token", "new-rtm") } })
        b.renewalWait = CompletableDeferred()
        b.events.onCredentialsExpiring(AgoraCredentialScope.SIGNALING); runCurrent()
        advanceTimeBy(config.options.operationTimeoutMillis + 1); runCurrent()
        assertTrue(s.state.value.ready)
        assertNull(s.state.value.connectionError)
        // The next expiry renews again.
        b.renewalWait = null
        b.events.onCredentialsExpiring(AgoraCredentialScope.SIGNALING); runCurrent()
        assertEquals(listOf("new-rtm", "new-rtm"), b.renewedTokens)
    }

    private fun both(id: String) =
        Json.parseToJsonElement("""{"user_id":1001,"tokens":[{"scope":"signaling"},{"scope":"media","channel_name":"first","call_id":"$id"}]}""")

    @Test fun failedRefreshIsOnlyLoggedAndKeepsTheSessionAndTheCall() = runTest {
        val (s, b) = ready(credentials = CredentialSource { null })
        s.startCall(AgoraCallRequest(nextCallId(), "1002", "first", rtcToken = "rtc")); runCurrent()
        val ongoing = assertIs<SessionCallState.Ongoing>(s.callState.value)
        b.events.onCredentialsExpiring(AgoraCredentialScope.SIGNALING); runCurrent()
        // The connection still works, so it carries no error; the token hasn't really expired yet.
        assertNull(s.state.value.connectionError)
        assertNull(s.state.value.error)
        assertTrue(s.state.value.ready)
        assertEquals(0, b.renewals)
        assertEquals(ongoing, s.callState.value)
    }

    @Test fun slowHostTimesOutRefreshAndNeverBlocksHangup() = runTest {
        val slow = CredentialSource { delay(2_000); buildJsonObject { put("rtm_token", "late"); put("rtc_token", "late") } }
        val (s, b) = ready(config.copy(options = config.options.with(CallingSettings(credentialRequestTimeoutMillis = 100))), credentials = slow)
        b.events.onCredentialsExpiring(AgoraCredentialScope.SIGNALING); runCurrent()
        advanceTimeBy(101); runCurrent()
        assertNull(s.state.value.connectionError)
        assertTrue(s.state.value.ready)
        assertEquals(0, b.renewals)
        assertIs<CommandResult.Accepted>(s.startCall(AgoraCallRequest(nextCallId(), "1002", "first"))); val id = assertNotNull(s.state.value.active).callId
        b.events.onMessage("1002", message(SignalAction.ACCEPT, id)); runCurrent()
        s.hangup(id); advanceTimeBy(3_000); runCurrent()
        assertTrue(b.joined.isEmpty())
        assertNull(s.state.value.active)
    }

    @Test fun rejectedRenewalIsOnlyLoggedAndKeepsTheSession() = runTest {
        val (s, b) = ready(credentials = CredentialSource { buildJsonObject { put("rtm_token", "new") } })
        val error = CallingError(CallingErrorCode.CREDENTIAL_FAILURE, "Credential renewal failed.", "-123")
        b.renewalError = error
        b.events.onCredentialsExpiring(AgoraCredentialScope.SIGNALING); runCurrent()
        assertNull(s.state.value.connectionError)
        assertTrue(s.state.value.ready)
        assertEquals(1, b.renewals)
    }

    @Test fun aMediaRenewalThatEndsAfterItsCallIsNotUsedForTheNextCall() = runTest {
        var asked = 0
        val (s, b) = ready(credentials = CredentialSource { buildJsonObject { put("rtc_token", "rtc-${++asked}") } })
        val first = accepted(s, b)
        b.events.onLocalJoined(first); runCurrent()
        assertEquals("rtc-1", b.joinedTokens.last())
        // Agora is slow to answer the first call's renewal, and the call ends meanwhile.
        val answer = CompletableDeferred<Unit>(); b.renewalWait = answer
        b.events.onCredentialsExpiring(AgoraCredentialScope.MEDIA, first); runCurrent()
        assertEquals("rtc-2", b.renewedTokens.last())
        assertIs<CommandResult.Accepted>(s.hangup(first)); runCurrent()
        b.events.onMessage("1002", message(SignalAction.INVITE, "next")); runCurrent()
        answer.complete(Unit); runCurrent()
        b.renewalWait = null
        // The next call asks for its own token: the first call's is for another call.
        assertIs<CommandResult.Accepted>(s.accept("next")); runCurrent()
        assertEquals("rtc-3", b.joinedTokens.last())
    }
}
