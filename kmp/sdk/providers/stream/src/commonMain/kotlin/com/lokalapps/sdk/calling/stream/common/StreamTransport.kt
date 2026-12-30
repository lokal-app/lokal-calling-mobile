package com.lokalapps.sdk.calling.stream.common

import com.lokalapps.sdk.calling.AudioDevice
import com.lokalapps.sdk.calling.AudioRoute
import com.lokalapps.sdk.calling.CallingError
import com.lokalapps.sdk.calling.CallingErrorCode
import com.lokalapps.sdk.calling.CommandResult
import kotlinx.serialization.json.JsonObject

/** One call as Stream names it: its call type and its ID. */
internal data class StreamCallRef(val type: String, val id: String)

/** A ring from another user. [custom] is what their phone stored on the call: see [StreamCallCustom]. */
internal data class StreamInvitation(val call: StreamCallRef, val callerId: String, val custom: JsonObject)

/** What Stream says about a call a push named. */
internal sealed interface StreamRingAnswer {
    /** Still ringing for this user. */
    data class Ringing(val invitation: StreamInvitation) : StreamRingAnswer
    /** Over, withdrawn, or already answered or declined by this user. */
    data object Over : StreamRingAnswer
    /** Stream couldn't be asked, or didn't answer. The call may still be ringing. */
    data object Unknown : StreamRingAnswer
}

/** Why a phone says no to a ringing call, in Stream's own words. */
internal object StreamRejectReason {
    /** The callee declined. */
    const val DECLINE = "decline"
    /** The callee is on another call. */
    const val BUSY = "busy"
    /** The caller gave up before an answer. */
    const val CANCEL = "cancel"
    /** Nobody answered in time. */
    const val TIMEOUT = "timeout"
    /** The backend ended the call on the caller's phone, which withdraws its ring. The SDK's own: Stream passes it on unread. */
    const val ENDED_BY_SERVER = "ended_by_server"
}

/** Everything Stream reports to the handler. Called on the handler's dispatcher. */
internal interface StreamTransportEvents {
    fun onConnected()
    /** The connection dropped and Stream is getting it back by itself. */
    fun onReconnecting()
    /** The connection closed for good, with [error] when it failed. */
    fun onDisconnected(error: CallingError? = null)
    /** Another user rings this one. */
    fun onRing(invitation: StreamInvitation)
    /** The other phone accepted the call this phone rang. */
    fun onAccepted(callId: String)
    /** The other phone said no to the call this phone rang: see [StreamRejectReason]. */
    fun onRejected(callId: String, reason: String?)
    /**
     * This user answered a ring on another of their devices: they accepted it there, or said no there.
     * Stream sends this to the device that answered too.
     */
    fun onAnsweredOnOtherDevice(callId: String, accepted: Boolean)
    /** The other phone ended the call: it hung up, or withdrew its ring, and then [reason] is the caller's, from [StreamRejectReason]. */
    fun onEnded(callId: String, reason: String? = null)
    /** The other phone's audio joined the call, for the first time or again after a drop. */
    fun onRemoteJoined(callId: String)
    /**
     * The other phone's audio left the call and nobody ended it. Stream says this when it gives up on a phone that
     * lost its connection, and also for a moment when that phone comes back by joining again.
     */
    fun onRemoteLeft(callId: String)
    /** A message for [callId] from user [senderId]: see [StreamTransport.send]. This user's own are left out. */
    fun onMessage(callId: String, senderId: String, message: JsonObject)
    /**
     * The custom data of any other custom event on [callId], from user [senderId], whole. The backend's messages
     * come this way: it sends plain JSON, not a phone's message.
     */
    fun onCustomData(callId: String, senderId: String, custom: JsonObject)
    /** This phone's audio dropped, and Stream is getting it back by itself. */
    fun onCallReconnecting(callId: String)
    /** This phone's audio is back. */
    fun onCallReconnected(callId: String)
    /** The call broke on this phone. */
    fun onCallFailed(callId: String, error: CallingError)
    /** A report on how the joined call is going, for the call's summary. Android only so far. */
    fun onCallStats(callId: String, stats: com.lokalapps.sdk.calling.stream.call.StreamStats) {}
    /**
     * Where the joined call's sound can play, and where it plays now. [selected] is null when Stream doesn't say.
     * Sent when either changes, as when earbuds connect. Android only so far.
     */
    /**
     * The call's sound flows both ways: this phone sends its microphone, or it is muted, and the other phone sends its own.
     * Sent by a transport whose [StreamTransport.saysWhenSoundFlows] is set.
     */
    fun onSoundFlowing(callId: String) {}
    fun onAudioDevices(callId: String, devices: List<AudioDevice>, selected: AudioRoute?) {}
    /** Stream needs a new login token. Returns null when the host has none. */
    suspend fun userToken(): String?
}

/**
 * Stream as the handler sees it: the login, ringing and the call's audio. Each platform implements it on Stream's
 * SDK. A suspend command returns null when it worked.
 */
internal interface StreamTransport {
    /** The microphone keeps recording while a call is held: see [setOnHold]. Core needs to know. */
    val recordsWhileOnHold: Boolean get() = false
    /**
     * Whether the caller's audio can join while its call still rings, which the backend's connect data asks for. It then joins with the microphone off, and joins
     * again once the other phone answers. That second [join] of the same call is quick: only the microphone is
     * left to start. Such audio is left with [leave] when the ring ends unanswered.
     */
    val joinsWhileRinging: Boolean get() = false
    /**
     * Whether [StreamTransportEvents.onSoundFlowing] is sent. A call then shows as connected once its sound flows,
     * not when the two phones have only joined.
     */
    val saysWhenSoundFlows: Boolean get() = false
    /** Logs in. Answers with [StreamTransportEvents.onConnected] or [StreamTransportEvents.onDisconnected]. */
    fun connect(config: StreamConnectPayload, events: StreamTransportEvents)
    /**
     * Creates [call] and rings [peerId]. [custom] is stored on the call for the other phone.
     * [ringMillis] is how long Stream itself may keep the call ringing, on both phones. Stream's own ring timer
     * leaves a call even while it joins, so the handler asks for its own ring and connect times plus the time this request may take.
     * Android sends it with the call. iOS can't, and relies on the call type's ring times in Stream.
     */
    suspend fun ring(call: StreamCallRef, peerId: String, custom: JsonObject, ringMillis: Long): CallingError?
    /** Tells the caller this phone accepts. */
    /**
     * Asks Stream about a call a push named, which also makes Stream send this phone the call's events. A request
     * that fails is [StreamRingAnswer.Unknown], never [StreamRingAnswer.Over]: the call may still be ringing.
     */
    suspend fun ringing(call: StreamCallRef): StreamRingAnswer
    suspend fun accept(call: StreamCallRef): CallingError?
    /** Says no to a ringing call, or withdraws this phone's own ring: see [StreamRejectReason]. */
    suspend fun reject(call: StreamCallRef, reason: String): CallingError?
    /** Sends [message] to the call's other members: see [StreamCallMessage]. It needs no audio, so a ringing phone can send. */
    suspend fun send(call: StreamCallRef, message: JsonObject): CallingError?
    /** Joins the call's audio, with the microphone and the route as chosen so far. */
    suspend fun join(call: StreamCallRef, microphoneMuted: Boolean, route: AudioRoute): CallingError?
    /**
     * Ends the call for both phones, then leaves its audio. Ending tells the other phone that this was meant:
     * a phone that only leaves looks like one that lost its connection.
     */
    fun leave(call: StreamCallRef)
    fun setMicrophoneMuted(muted: Boolean): CommandResult
    /** Moves the joined call's sound to [route]. Refused when no such device is connected. */
    fun setAudioRoute(route: AudioRoute): CommandResult
    /**
     * Holds the joined call or takes it off hold. Held: the microphone is off and the other phone isn't heard.
     * Off hold: the other phone is heard again, and the microphone is on unless [microphoneMuted].
     */
    fun setOnHold(onHold: Boolean, microphoneMuted: Boolean): CommandResult
    /** Logs out and releases Stream's client. */
    fun disconnect()
}

/**
 * Stream's error codes for a login token it refuses: no valid login, expired, not valid yet, a wrong date, a wrong
 * signature. Stream's own clients use the same list to decide that a new token is needed.
 */
internal val STREAM_TOKEN_ERROR_CODES = setOf(5, 40, 41, 42, 43)

/** The login token was wrong or expired, and no new one worked: the app connects again with fresh data. */
internal fun streamTokenRefused(detail: String?, providerCode: String? = null) =
    CallingError(CallingErrorCode.CREDENTIAL_FAILURE, "Stream refused the login token" + (detail?.let { ": $it" } ?: "."), providerCode)
