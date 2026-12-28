package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.calling.agora.media.CallStats
import kotlinx.serialization.json.*

internal data class AgoraActiveCall(
    /** The backend's call ID. The same value identifies this call on the other phone. */
    val callId: String, val peerId: String, val channel: String, val expiresAt: Long, val phase: CallPhase,
    val microphoneMuted: Boolean = false,
    /**
     * Whether the user chose the speaker. Kept here only: the call starts on it, and the sound goes back to it
     * when a headset leaves. Apps see [audioRoute].
     */
    val speakerphoneEnabled: Boolean = false,
    /** When the call first reached IN_CALL, in epoch milliseconds. */
    val connectedAtMillis: Long? = null,
    val localJoined: Boolean = false, val remoteJoined: Boolean = false,
    /** Our call: the other phone said it is ringing. */
    val peerRinging: Boolean = false,
    /** In a call: this phone's audio connection dropped and Agora is retrying. */
    val reconnecting: Boolean = false,
    /** In a call: the other phone dropped out of the audio, and the call waits for it to come back. */
    val peerReconnecting: Boolean = false,
    /** In a call: held while the user is on a phone call or the microphone is taken. No audio either way. */
    val onHold: Boolean = false,
    /** In a call: the other phone put the call on hold. */
    val peerOnHold: Boolean = false,
    /** Where the sound plays: the user's choice right after they pick, then Agora's report. Null before either. */
    val audioRoute: AudioRoute? = null,
    /** Where the sound can play now, once the phone has listed it. Listed from ringing on. */
    val audioDevices: List<AudioDevice> = emptyList(),
    /** Our call: the backend wakes the callee with a push, so an unreachable callee keeps it ringing. */
    val pushWakesCallee: Boolean = true,
    /** What the caller attached: sent with our invitation, or read from theirs. Never verified. */
    val metadata: JsonObject? = null,
    /** What the call carries: sent with our invitation, or read from theirs. */
    val callType: CallType = CallType.AUDIO,
    /** How the caller asks to be shown: sent with our invitation, or read from theirs. */
    val caller: Caller = Caller(),
    /**
     * The message format for every message of this call. Ours when we call (chosen by the backend);
     * the caller's when they call us, since the caller can surely read its own format.
     */
    val version: Int = 1,
) {
    /** Routes the user can pick: the listed ones, or the earpiece and the speaker while nothing is listed. */
    val selectable: List<AudioRoute> get() = audioDevices.map { it.route }.ifEmpty { BUILT_IN_ROUTES }
    /** Connected headsets, wired, Bluetooth or USB. */
    val headsets: List<AudioRoute> get() = audioDevices.map { it.route }.filter { it !in BUILT_IN_ROUTES }
    /** Where the sound goes with the speaker off: a connected headset, else the earpiece. */
    val headsetOrEarpiece: AudioRoute get() = headsets.firstOrNull() ?: AudioRoute.EARPIECE
}

/** The phone's own routes. */
internal val BUILT_IN_ROUTES = listOf(AudioRoute.EARPIECE, AudioRoute.SPEAKER)

internal data class AgoraCallState(
    val connection: ConnectionState = ConnectionState.DISCONNECTED,
    val active: AgoraActiveCall? = null,
    val lastEndReason: CallEndReason? = null,
    /** Why the last call failed, if it did. */
    val error: CallingError? = null,
    /** Why the connection dropped or failed. Only set while not connected; a failed call never sets it. */
    val connectionError: CallingError? = null,
) {
    fun start(call: AgoraActiveCall): AgoraCallState = copy(active = call, error = null, lastEndReason = null)

    /** Answered: the other phone stops ringing. */
    fun joining(): AgoraCallState = copy(active = active?.copy(phase = CallPhase.CONNECTING, peerRinging = false))

    fun media(callId: String, local: Boolean = false, remote: Boolean = false): AgoraCallState {
        val call = active?.takeIf { it.callId == callId && it.phase in listOf(CallPhase.CONNECTING, CallPhase.IN_CALL) }
            ?: return this
        val next = call.copy(
            localJoined = call.localJoined || local,
            remoteJoined = call.remoteJoined || remote,
        )
        return copy(active = next.copy(
            phase = if (next.localJoined && next.remoteJoined) CallPhase.IN_CALL else CallPhase.CONNECTING,
        ))
    }

    /**
     * A call in progress shows RECONNECTING while either phone's audio connection is down: this one's
     * ([reconnecting]) or the other's ([peerReconnecting]). IN_CALL again once both are back.
     */
    fun reconnecting(callId: String, reconnecting: Boolean? = null, peerReconnecting: Boolean? = null): AgoraCallState {
        val call = active?.takeIf { it.callId == callId && it.phase in IN_PROGRESS } ?: return this
        val next = call.copy(reconnecting = reconnecting ?: call.reconnecting, peerReconnecting = peerReconnecting ?: call.peerReconnecting)
        return copy(active = next.copy(phase = if (next.reconnecting || next.peerReconnecting) CallPhase.RECONNECTING else CallPhase.IN_CALL))
    }

    fun finish(reason: CallEndReason?, error: CallingError?): AgoraCallState =
        copy(active = null, lastEndReason = if (error == null) reason ?: CallEndReason.UNKNOWN else null, error = error)

    val ready: Boolean get() = connection == ConnectionState.CONNECTED

    companion object {
        /** Connected, or reconnecting after having been connected. */
        val IN_PROGRESS = setOf(CallPhase.IN_CALL, CallPhase.RECONNECTING)
    }
    val connecting: Boolean get() = connection == ConnectionState.CONNECTING || connection == ConnectionState.RECONNECTING
}

/** Snapshot of the session's current call; the handler routes it to the matching call object. */
internal sealed interface SessionCallState {
    val context: ProviderCallContext?
    /** A finished call's numbers, when Agora reported any. */
    val stats: CallStats? get() = null

    data object Idle : SessionCallState {
        override val context: ProviderCallContext? get() = null
    }

    data class Ongoing(
        override val context: ProviderCallContext,
        val phase: CallPhase,
        val microphoneMuted: Boolean = false,
        val connectedAtMillis: Long? = null,
        val peer: PeerStatus = PeerStatus.NONE,
        val onHold: Boolean = false,
        val audioRoute: AudioRoute = AudioRoute.EARPIECE,
        val audioDevices: List<AudioDevice> = emptyList(),
    ) : SessionCallState

    data class Ended(
        override val context: ProviderCallContext,
        val reason: CallEndReason = CallEndReason.UNKNOWN,
        val durationSeconds: Int = 0,
        override val stats: CallStats? = null,
    ) : SessionCallState

    data class Failed(
        override val context: ProviderCallContext,
        val error: CallingError,
        val durationSeconds: Int = 0,
        override val stats: CallStats? = null,
    ) : SessionCallState
}

internal fun AgoraActiveCall.toProviderContext() = ProviderCallContext(
    callId = callId,
    providerData = buildJsonObject {
        put("call_id", callId)
        put("peer_id", peerId.toLongOrNull())
        put("channel_name", channel)
    },
    metadata = metadata,
    callType = callType,
    caller = caller,
)

internal fun AgoraActiveCall.toProviderState(context: ProviderCallContext) =
    SessionCallState.Ongoing(context, phase, microphoneMuted, connectedAtMillis, peer, onHold = onHold,
        // Before the audio starts, the route the call will start on: a connected headset takes it from the earpiece.
        audioRoute = audioRoute ?: if (speakerphoneEnabled) AudioRoute.SPEAKER else headsetOrEarpiece, audioDevices = audioDevices)

/** One line for the other phone. Its lost connection wins over its hold, which shows again once it's back. */
internal val AgoraActiveCall.peer: PeerStatus get() = when {
    phase == CallPhase.RECONNECTING && peerReconnecting && !reconnecting -> PeerStatus.RECONNECTING
    peerOnHold -> PeerStatus.ON_HOLD
    peerRinging -> PeerStatus.RINGING
    else -> PeerStatus.NONE
}

/** One outgoing call. Without [rtcToken], the media token is fetched from the host when the call is answered. */
internal data class AgoraCallRequest(
    val callId: String,
    val peerId: String,
    val channel: String,
    val rtcToken: String? = null,
    /** Sent with the invitation, unchanged. */
    val metadata: JsonObject? = null,
    /** The backend wakes the callee's app with a push: if they can't be reached at first, keep ringing. */
    val pushWakesCallee: Boolean = true,
    /** Sent with the invitation. */
    val callType: CallType = CallType.AUDIO,
    /** How the other phone shows this caller. Sent with the invitation. */
    val caller: Caller = Caller(),
)
