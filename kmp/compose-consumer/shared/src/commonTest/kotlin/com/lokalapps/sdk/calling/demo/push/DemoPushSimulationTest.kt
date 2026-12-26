package com.lokalapps.sdk.calling.demo.push

import com.lokalapps.sdk.calling.demo.sdk.backendCall
import com.lokalapps.sdk.calling.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.*
import kotlin.test.*

/** The backend's pushes, as the demo simulates them: a ring once the call rings, a cancel if it then ends unanswered. */
class DemoPushSimulationTest {
    private val sent = mutableListOf<BackendPush>()
    private var ringMillis = 30_000L
    // The provider's own push data; this test only checks that it's carried.
    private val pushes = DemoPushSimulation(ringMillis = { ringMillis }, pushData = { _, data, callerId -> buildJsonObject { put("caller_id", callerId); put("for", data.getValue("channel_name")) } },
        send = { sent += it }, wallMillis = { 1_000L })

    private fun request(id: String) = backendCall(id, CallingProvider.AGORA,
        buildJsonObject { put("peer_id", 1002); put("channel_name", "room") }, buildJsonObject { put("caller_name", "User A") })

    private fun handle(id: String): CallHandle = object : CallHandle {
        override val context = CallContext(id, Call(CallingProvider.AGORA, JsonObject(emptyMap())), CallDirection.OUTGOING)
        override val state: StateFlow<CallState> = MutableStateFlow(CallState())
        override val microphone get() = error("unused")
        override val audio get() = error("unused")
        override suspend fun accept() = error("unused")
        override suspend fun reject() = error("unused")
        override suspend fun hangup() = error("unused")
    }

    private val ring = BackendPush(
        CallPushAction.RING, "c1", CallingProvider.AGORA, expiresAt = 31_000L,
        providerData = buildJsonObject { put("caller_id", "1001"); put("for", "room") },
        metadata = buildJsonObject { put("caller_name", "User A") },
    )
    private val cancel = BackendPush(CallPushAction.CANCEL, "c1", CallingProvider.AGORA)

    @Test fun theCancelCarriesTheChosenReason() {
        var reason: String? = "answered_elsewhere"
        val withReason = DemoPushSimulation(ringMillis = { ringMillis }, pushData = { _, _, _ -> JsonObject(emptyMap()) }, send = { sent += it },
            cancelReason = { reason }, wallMillis = { 1_000L })
        withReason.callMade(request("c2"), callerId = "1001")
        withReason.onEvent(CallingEvent.OutgoingCall(handle("c2")))
        withReason.onEvent(CallingEvent.CallEnded(handle("c2"), CallEndReason.LOCAL_HANGUP, 0))
        val cancel = sent.last()
        assertEquals("answered_elsewhere", cancel.reason)
        assertEquals(CallEndReason.ANSWERED_ELSEWHERE, Json.decodeFromString(CallPush.serializer(), cancel.toJson()).cancelReason)
    }

    @Test fun thePushIsInTheFormatTheSdkReads() {
        val read = Json.decodeFromString(CallPush.serializer(), ring.toJson())
        assertEquals(CallPushAction.RING, read.action); assertEquals("c1", read.callId); assertEquals(CallingProvider.AGORA, read.provider)
        assertEquals(31_000L, read.expiresAt); assertEquals(ring.providerData, read.providerData); assertEquals(ring.metadata, read.metadata)
        assertEquals("""{"action":"cancel","call_id":"c1","provider":"agora","call_type":"audio","version":1}""", cancel.toJson())
    }

    @Test fun theRingGoesOutOnlyOnceTheCallRingsAndExpiresWithTheConnectedTimeout() {
        pushes.callMade(request("c1"), callerId = "1001")
        assertTrue(sent.isEmpty())
        pushes.onEvent(CallingEvent.OutgoingCall(handle("c1")))
        assertEquals(listOf(ring), sent)
        // Only once, however often the event comes.
        pushes.onEvent(CallingEvent.OutgoingCall(handle("c1")))
        assertEquals(listOf(ring), sent)
    }

    @Test fun theRingExpiryUsesTheTimeoutWhenTheCallRingsNotWhenItWasMade() {
        pushes.callMade(request("c1"), callerId = "1001")
        ringMillis = 45_000L
        pushes.onEvent(CallingEvent.OutgoingCall(handle("c1")))
        assertEquals(46_000L, sent.single().expiresAt)
    }

    @Test fun aCallThatEndsUnansweredAfterRingingIsCancelledOnce() {
        pushes.callMade(request("c1"), callerId = "1001")
        pushes.onEvent(CallingEvent.OutgoingCall(handle("c1")))
        pushes.onEvent(CallingEvent.CallEnded(handle("c1"), CallEndReason.CANCELLED))
        pushes.onEvent(CallingEvent.CallEnded(handle("c1"), CallEndReason.CANCELLED))
        assertEquals(listOf(ring, cancel), sent)
    }

    @Test fun aCallThatFailsUnansweredAfterRingingIsCancelled() {
        pushes.callMade(request("c1"), callerId = "1001")
        pushes.onEvent(CallingEvent.OutgoingCall(handle("c1")))
        pushes.onEvent(CallingEvent.CallFailed(handle("c1"), CallingError(CallingErrorCode.PROVIDER_FAILURE, "failed")))
        assertEquals(listOf(ring, cancel), sent)
    }

    @Test fun anAnsweredCallIsNotCancelledWhenItEnds() {
        pushes.callMade(request("c1"), callerId = "1001")
        pushes.onEvent(CallingEvent.OutgoingCall(handle("c1")))
        pushes.onEvent(CallingEvent.CallConnected(handle("c1")))
        pushes.onEvent(CallingEvent.CallEnded(handle("c1"), CallEndReason.LOCAL_HANGUP))
        assertEquals(listOf(ring), sent)
    }

    @Test fun aCallThatEndsBeforeRingingSendsNothingEvenIfItRingsLater() {
        pushes.callMade(request("c1"), callerId = "1001")
        pushes.onEvent(CallingEvent.CallFailed(handle("c1"), CallingError(CallingErrorCode.PERMISSION_REQUIRED, "no microphone")))
        pushes.onEvent(CallingEvent.OutgoingCall(handle("c1")))
        assertTrue(sent.isEmpty())
    }

    @Test fun callsThisPhoneDidNotMakeSendNothing() {
        pushes.onEvent(CallingEvent.IncomingCall(handle("in")))
        pushes.onEvent(CallingEvent.OutgoingCall(handle("in")))
        pushes.onEvent(CallingEvent.CallEnded(handle("in"), CallEndReason.DECLINED))
        assertTrue(sent.isEmpty())
    }
}
