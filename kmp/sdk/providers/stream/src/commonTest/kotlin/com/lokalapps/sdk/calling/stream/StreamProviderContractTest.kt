package com.lokalapps.sdk.calling.stream

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.calling.stream.call.StreamCallingHandler
import com.lokalapps.sdk.calling.stream.common.*
import com.lokalapps.sdk.calling.testkit.CallingProviderContract
import com.lokalapps.sdk.calling.testkit.ProviderTestDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Stream must pass the shared provider contract. */
class StreamProviderContractTest : CallingProviderContract() {
    override fun TestScope.createDriver(): ProviderTestDriver = StreamTestDriver(backgroundScope)
}

/** Plays Stream and the remote user "1002" against a handler for local user "1001". */
private class StreamTestDriver(scope: CoroutineScope) : ProviderTestDriver {
    private val transport = ContractTransport()
    override val handler = StreamCallingHandler({ transport }, scope)
    private var invitations = 0

    override val connectData: JsonObject = buildJsonObject {
        put("api_key", "made-up-key"); put("user_id", "1001"); put("user_token", "made-up-token")
    }
    override val invalidConnectData: JsonObject = buildJsonObject { put("user_id", "1001") }
    override val validCallId = "backend-call"
    override val validProviderData: JsonObject = buildJsonObject { put("peer_id", "1002") }
    override val invalidProviderData: JsonObject = buildJsonObject { put("stream_call_type", "default") }

    override fun holdSetup() { transport.ringGate = CompletableDeferred() }
    override fun releaseSetup() { transport.ringGate?.complete(Unit); transport.ringGate = null }

    override fun remoteAnswers(call: ProviderCall) {
        val callId = call.context.callId
        // An outgoing call needs the other phone's accept; an invitation was accepted here already.
        if ((call.state.value as? ProviderCallState.Ongoing)?.phase == CallPhase.OUTGOING) transport.events.onAccepted(callId)
        transport.events.onRemoteJoined(callId)
    }

    override fun remoteInvites(metadata: JsonObject?) {
        val custom = StreamPayloadReader.write(StreamCallCustom.serializer(), StreamCallCustom(metadata))
        transport.events.onRing(StreamInvitation(StreamCallRef("default", "remote-business-call-${++invitations}"), "1002", custom))
    }

    override fun remoteHangsUp(call: ProviderCall) = transport.events.onEnded(call.context.callId)
}

private class ContractTransport : StreamTransport {
    lateinit var events: StreamTransportEvents
    /** While set, a ring waits for it, as a slow request would. */
    var ringGate: CompletableDeferred<Unit>? = null

    override fun connect(config: StreamConnectPayload, events: StreamTransportEvents) {
        this.events = events
        events.onConnected()
    }
    override suspend fun ring(call: StreamCallRef, peerId: String, custom: JsonObject, ringMillis: Long): CallingError? { ringGate?.await(); return null }
    override suspend fun ringing(call: StreamCallRef): StreamRingAnswer = StreamRingAnswer.Over
    override suspend fun accept(call: StreamCallRef): CallingError? = null
    override suspend fun reject(call: StreamCallRef, reason: String): CallingError? = null
    override fun setOnHold(onHold: Boolean, microphoneMuted: Boolean) = CommandResult.Accepted
    override suspend fun send(call: StreamCallRef, message: JsonObject): CallingError? = null
    override suspend fun join(call: StreamCallRef, microphoneMuted: Boolean, route: AudioRoute): CallingError? = null
    override fun leave(call: StreamCallRef) {}
    override fun setMicrophoneMuted(muted: Boolean) = CommandResult.Accepted
    override fun setAudioRoute(route: AudioRoute) = CommandResult.Accepted
    override fun disconnect() {}
}
