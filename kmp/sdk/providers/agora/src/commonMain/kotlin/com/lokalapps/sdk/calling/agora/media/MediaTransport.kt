package com.lokalapps.sdk.calling.agora.media

import com.lokalapps.sdk.calling.agora.common.*

import com.lokalapps.sdk.calling.*

/** What the call's audio reports. Native media callbacks carry the call that created the engine, never just a peer identity. */
internal interface MediaEvents {
    fun onLocalJoined(callId: String)
    /** Another user joined the call's audio. [userId] is their user ID: the number they joined with, as text. */
    fun onRemoteJoined(callId: String, userId: String)
    /** Another user left the call's audio. [dropped]: Agora stopped hearing from them, rather than them leaving. */
    fun onRemoteLeft(callId: String, userId: String, dropped: Boolean = false)
    /** Agora lost the audio connection and is retrying by itself. */
    fun onAudioReconnecting(callId: String)
    /** The audio connection is up, either for the first time or again after reconnecting. */
    fun onAudioConnected(callId: String)
    /**
     * The microphone stopped recording. [reason] is Agora's local audio reason. The call decides whether it's an
     * interruption, such as a phone call, or a failure that ends the call.
     */
    fun onMicrophoneFailed(callId: String, reason: Int)
    /** The microphone is recording again. */
    fun onMicrophoneBack(callId: String)
    /** The call's sound moved to [route], for example to earbuds that just connected. Also reported once the audio starts. */
    fun onAudioRouteChanged(callId: String, route: AudioRoute)
    /** Where the call's sound can play changed, for example earbuds connected. Also reported once watching starts. */
    fun onAudioDevicesChanged(callId: String, devices: List<AudioDevice>)
    /** A report on how the call is going, for the call's summary. Android only so far. */
    fun onAudioStats(callId: String, stats: AudioStats) {}
}

/** The audio's part of the transport: Agora RTC, one call's channel at a time. Video would join it here. */
internal interface MediaTransport {
    /**
     * Joins the call's audio as [uid], the user's ID as a number. Agora's servers know users only by number.
     * [onSpeaker] is the route to start on. It's set before joining, so audio never starts on the other one.
     */
    fun joinAudio(callId: String, channel: String, uid: UInt, credentials: AgoraCredentials, onSpeaker: Boolean, disconnectDetectionTimeoutMillis: Long)
    fun leaveAudio()
    /**
     * Reports where the call's sound can play, now and whenever it changes, from ringing on. Apart from the
     * audio, so the list is right before the call is answered. Android only; iOS doesn't list devices yet.
     */
    fun watchAudioDevices(callId: String)
    fun stopWatchingAudioDevices()
    /** Expected native control failures are command rejections, not media-failure callbacks. */
    fun setMicrophoneMuted(muted: Boolean): CommandResult
    /**
     * Holds the call: stops sending and playing audio, but keeps the microphone open so Agora can say when it's
     * free again. Taken off hold, sending follows [microphoneMuted], the user's own mute.
     */
    fun setOnHold(onHold: Boolean, microphoneMuted: Boolean): CommandResult
    /**
     * Starts or stops the microphone. Off, the app doesn't record, so Android gives the microphone to another app's
     * call even with this app in front. On again, Agora records afresh, also after another call took the microphone.
     */
    fun setMicrophoneOn(on: Boolean): CommandResult
    /**
     * Plays the sound on [route]. On iOS, Agora can only switch the speaker: any other route turns it off, and
     * iOS picks a connected headset or the earpiece.
     */
    fun setAudioRoute(route: AudioRoute): CommandResult
}

/** Agora's private peer-silence parameter. Detection remains subject to the native engine's timing. */
internal fun peerOfflineParameters(timeoutMillis: Long): String = """{"rtc.peer.offline_period":$timeoutMillis}"""

/** Maps synchronous Agora audio-control return codes without publishing a call failure. */
internal fun audioControlResult(code: Int, operation: String): CommandResult =
    if (code < 0) CommandResult.Rejected(
        CallingError(CallingErrorCode.PROVIDER_FAILURE, "$operation failed ($code).", code.toString()),
    ) else CommandResult.Accepted
