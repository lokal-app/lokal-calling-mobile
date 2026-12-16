package com.lokalapps.sdk.calling.agora

import com.lokalapps.sdk.calling.agora.common.*
import com.lokalapps.sdk.calling.agora.call.*
import com.lokalapps.sdk.calling.agora.signaling.*

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.calling.testkit.CallingProviderContract
import com.lokalapps.sdk.calling.testkit.ProviderTestDriver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Agora must pass the shared provider contract. */
class AgoraProviderContractTest : CallingProviderContract() {
    override fun TestScope.createDriver(): ProviderTestDriver = AgoraTestDriver(backgroundScope)
}

/** Plays the remote Agora peer "1002" against a handler for local user "1001". */
private class AgoraTestDriver(scope: CoroutineScope) : ProviderTestDriver {
    private val transport = ContractTransport()
    override val handler = AgoraCallingHandler({ transport }, scope)
    private var invitations = 0

    override val connectData: JsonObject = buildJsonObject {
        put("app_id", "a".repeat(32)); put("user_id", 1001); put("rtm_token", "rtm")
    }
    override val invalidConnectData: JsonObject = buildJsonObject { put("user_id", 1001) }
    override val validCallId = "backend-call"
    override val validProviderData: JsonObject = buildJsonObject { put("peer_id", 1002); put("channel_name", "room"); put("rtc_token", "rtc") }
    override val invalidProviderData: JsonObject = buildJsonObject { put("rtc_token", "private-token") }

    override fun remoteAnswers(call: ProviderCall) {
        val callId = call.context.callId
        // An invitation the local user accepted is answered by joining media; an outgoing one needs the peer's accept.
        if ((call.state.value as? ProviderCallState.Ongoing)?.phase == CallPhase.OUTGOING) signal(callId, SignalAction.ACCEPT)
        transport.events.onLocalJoined(callId)
        transport.events.onRemoteJoined(callId, "1002")
    }

    override fun remoteInvites(metadata: JsonObject?) =
        signal("remote-business-call-${++invitations}", SignalAction.INVITE, metadata = metadata)

    /** Sends the END a real peer sends: CANCELLED while we still ring, else its own LOCAL_HANGUP. */
    override fun remoteHangsUp(call: ProviderCall) {
        val ringing = (call.state.value as? ProviderCallState.Ongoing)?.phase == CallPhase.INCOMING
        signal(call.context.callId, SignalAction.END, endReason = if (ringing) CallEndReason.CANCELLED else CallEndReason.LOCAL_HANGUP)
    }

    private fun signal(callId: String, action: SignalAction, metadata: JsonObject? = null, endReason: CallEndReason? = null) {
        val signal = Signal(
            callId, action, "room", SystemCallClock().wallMillis() + 30_000,
            metadata = metadata, endReason = endReason?.name,
        )
        transport.events.onMessage("1002", Json.encodeToString(Signal.serializer(), signal))
    }
}

private class ContractTransport : AgoraTransport {
    lateinit var events: AgoraTransportEvents

    override fun connect(config: AgoraConnectionConfig, events: AgoraTransportEvents) {
        this.events = events
        events.onReady()
    }
    override fun publish(recipient: String, body: String, messageId: String) {}
    override fun joinAudio(callId: String, channel: String, uid: UInt, credentials: AgoraCredentials, onSpeaker: Boolean, disconnectDetectionTimeoutMillis: Long) {}
    override fun leaveAudio() {}
    override fun watchAudioDevices(callId: String) {}
    override fun stopWatchingAudioDevices() {}
    override fun setMicrophoneMuted(muted: Boolean) = CommandResult.Accepted
    override fun setOnHold(onHold: Boolean, microphoneMuted: Boolean) = CommandResult.Accepted
    override fun setMicrophoneOn(on: Boolean) = CommandResult.Accepted
    override fun setAudioRoute(route: AudioRoute) = CommandResult.Accepted
    override suspend fun renewCredentials(credentials: AgoraCredentials, scope: AgoraCredentialScope): CallingError? = null
    override fun disconnect() {}
}
