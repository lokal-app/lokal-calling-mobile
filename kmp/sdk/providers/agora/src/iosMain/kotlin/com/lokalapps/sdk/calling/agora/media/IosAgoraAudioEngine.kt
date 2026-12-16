@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.lokalapps.sdk.calling.agora.media

import com.lokalapps.sdk.calling.agora.common.*
import com.lokalapps.sdk.calling.agora.*

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.calling.agora.nativertc.*
import com.lokalapps.sdk.core.logging.Log
import kotlinx.cinterop.*
import platform.darwin.*

/**
 * Shared by every audio engine in the process, so one made after shutdown and reuse waits for the old one's release.
 * Agora's iOS engine is a process singleton (`sharedEngineWithConfig`), so overlapping two is even less safe.
 */
private val releases = EngineRelease { millis, block ->
    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, millis * 1_000_000), dispatch_get_main_queue(), block)
}

/** Audio engine and delegates exist only for an accepted call. */
internal class IosAgoraAudioEngine(private val appId: () -> String, private val eventSource: () -> AgoraTransportEvents?) {
    internal val events get() = eventSource()
    internal var rtc: AgoraRtcEngineKit? = null
    internal var generation = 0
    private var activeCallId: String? = null
    private var audioDelegate: IosAgoraAudioDelegate? = null
    fun joinAudio(callId: String, channel: String, uid: UInt, credentials: AgoraCredentials, onSpeaker: Boolean, disconnectDetectionTimeoutMillis: Long) {
        leaveAudio()
        // The previous call's engine, or an engine from before a shutdown, may still be releasing.
        releases.whenReleased(this) { start(callId, channel, uid, credentials, onSpeaker, disconnectDetectionTimeoutMillis) }
    }
    private fun start(callId: String, channel: String, uid: UInt, credentials: AgoraCredentials, onSpeaker: Boolean, disconnectDetectionTimeoutMillis: Long) {
        activeCallId = callId
        val selected = credentials
        val config = AgoraRtcEngineConfig().apply { appId = selected.appId; channelProfile = AgoraChannelProfileCommunication }
        audioDelegate = IosAgoraAudioDelegate(this, callId)
        rtc = AgoraRtcEngineKit.sharedEngineWithConfig(config, audioDelegate)
        val engine = rtc ?: run { events?.onFailure(AgoraErrors.audioFailed("Could not create audio engine."), callId); return }
        engine.enableAudio()
        val parameters = peerOfflineParameters(disconnectDetectionTimeoutMillis)
        engine.setParameters(parameters).let { code ->
            if (code != 0) reportUnexpected("parameter_refused", mapOf("parameters" to parameters, "code" to code.toString())) {
                "Agora refused $parameters ($code)"
            }
        }
        engine.setDefaultAudioRouteToSpeakerphone(onSpeaker)
        val options = AgoraRtcChannelMediaOptions().apply {
            channelProfile = AgoraChannelProfileCommunication
            publishMicrophoneTrack = true
            publishCameraTrack = false
            autoSubscribeAudio = true
            autoSubscribeVideo = false
        }
        check(engine.joinChannelByToken(selected.rtcToken, channelId = channel, uid = uid.toULong(), mediaOptions = options, joinSuccess = null), "Join audio")
    }
    fun leaveAudio() {
        generation++
        releases.cancelWaiting(this)
        val engine = rtc; rtc = null; activeCallId = null; audioDelegate = null
        if (engine == null) return
        try { engine.delegate = null; engine.leaveChannel(null) } finally {
            // Asynchronous: the synchronous destroy blocked the main thread for ~230 ms at every hang-up.
            releases.release { done -> AgoraRtcEngineKit.destroy { dispatch_async(dispatch_get_main_queue(), done) } }
        }
    }
    fun setMicrophoneMuted(muted: Boolean): CommandResult {
        val engine = rtc ?: return CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "No audio engine."))
        return audioControlResult(engine.muteLocalAudioStream(muted), "Set microphone")
    }
    fun setOnHold(onHold: Boolean, microphoneMuted: Boolean): CommandResult {
        val engine = rtc ?: return CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "No audio engine."))
        val sending = engine.muteLocalAudioStream(onHold || microphoneMuted)
        val playing = engine.muteAllRemoteAudioStreams(onHold)
        return audioControlResult(if (sending != 0) sending else playing, "Set hold")
    }
    fun setMicrophoneOn(on: Boolean): CommandResult {
        val engine = rtc ?: return CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "No audio engine."))
        return audioControlResult(engine.enableLocalAudio(on), "Turn the microphone ${if (on) "on" else "off"}")
    }
    /** Agora on iOS only switches the speaker. Off, iOS picks a connected headset or the earpiece. */
    fun setAudioRoute(route: AudioRoute): CommandResult {
        val engine = rtc ?: return CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "No audio engine."))
        return audioControlResult(engine.setEnableSpeakerphone(route == AudioRoute.SPEAKER), "Set speakerphone")
    }
    fun renew(value: AgoraCredentials): CallingError? {
        val engine = rtc ?: return CallingError(CallingErrorCode.INVALID_STATE, "No audio engine.")
        val code = engine.renewToken(value.rtcToken)
        return if (code < 0) CallingError(CallingErrorCode.CREDENTIAL_FAILURE, "Audio credential renewal failed.", code.toString()) else null
    }
    private fun check(result: Int, operation: String) { if (result < 0) events?.onFailure(AgoraErrors.audioFailed("$operation failed ($result).", result.toString()), activeCallId) }
}

/** Immutable call ID prevents callbacks from an old engine being applied to the next call. */
internal class IosAgoraAudioDelegate(private val owner: IosAgoraAudioEngine, private val callId: String) : NSObject(), AgoraRtcEngineDelegateProtocol {
    private val generation get() = owner.generation
    private val rtc get() = owner.rtc
    private val events get() = owner.events
    private fun rtcEvent(engine: AgoraRtcEngineKit, block: (AgoraTransportEvents, String) -> Unit) {
        val epoch = generation
        val id = callId
        dispatch_async(dispatch_get_main_queue()) { if (epoch == generation && engine == rtc) events?.let { block(it, id) } }
    }
    @ObjCSignatureOverride
    override fun rtcEngine(engine: AgoraRtcEngineKit, didJoinChannel: String, withUid: ULong, elapsed: Long) = rtcEvent(engine) { events, id -> events.onLocalJoined(id) }
    @ObjCSignatureOverride
    override fun rtcEngine(engine: AgoraRtcEngineKit, didJoinedOfUid: ULong, elapsed: Long) = rtcEvent(engine) { events, id ->
        events.onRemoteJoined(id, didJoinedOfUid.toString())
    }
    @ObjCSignatureOverride
    override fun rtcEngine(engine: AgoraRtcEngineKit, didOfflineOfUid: ULong, reason: AgoraUserOfflineReason) = rtcEvent(engine) { events, id ->
        events.onRemoteLeft(id, didOfflineOfUid.toString(), dropped = reason == AgoraUserOfflineReasonDropped)
    }

    @ObjCSignatureOverride
    override fun rtcEngine(engine: AgoraRtcEngineKit, didOccurError: AgoraErrorCode) = rtcEvent(engine) { events, id ->
        val error = AgoraErrors.audioError(didOccurError.toInt())
        if (error == null) AgoraErrors.ignoredAudioError(didOccurError.toInt(), id) else events.onFailure(error, id)
    }
    @ObjCSignatureOverride
    override fun rtcEngine(engine: AgoraRtcEngineKit, connectionChangedToState: AgoraConnectionState, reason: AgoraConnectionChangedReason) {
        when (connectionChangedToState) {
            AgoraConnectionStateReconnecting -> rtcEvent(engine) { events, id -> events.onAudioReconnecting(id) }
            AgoraConnectionStateConnected -> rtcEvent(engine) { events, id -> events.onAudioConnected(id) }
            AgoraConnectionStateFailed -> rtcEvent(engine) { events, id -> events.onFailure(AgoraErrors.audioConnectionFailed(reason.toInt()), id) }
            else -> Unit
        }
    }
    // Only a warning after 10 s: Agora keeps retrying. The call's reconnect window decides when to give up.
    override fun rtcEngineConnectionDidLost(engine: AgoraRtcEngineKit) = rtcEvent(engine) { events, id -> events.onAudioReconnecting(id) }
    @ObjCSignatureOverride
    override fun rtcEngine(engine: AgoraRtcEngineKit, tokenPrivilegeWillExpire: String) = rtcEvent(engine) { events, id -> events.onCredentialsExpiring(AgoraCredentialScope.MEDIA, id) }
    override fun rtcEngineRequestToken(engine: AgoraRtcEngineKit) = rtcEvent(engine) { events, id -> events.onCredentialsExpiring(AgoraCredentialScope.MEDIA, id) }
    // Where the call's sound plays now, for example a Bluetooth headset.
    @ObjCSignatureOverride
    override fun rtcEngine(engine: AgoraRtcEngineKit, didAudioRouteChanged: AgoraAudioOutputRouting) {
        Log.i { "Audio route: ${audioRouteName(didAudioRouteChanged)} ($didAudioRouteChanged), callId=$callId" }
        val route = audioRouteOf(didAudioRouteChanged) ?: return
        rtcEvent(engine) { events, id -> events.onAudioRouteChanged(id, route) }
    }
    @ObjCSignatureOverride
    override fun rtcEngine(engine: AgoraRtcEngineKit, localAudioStateChanged: AgoraAudioLocalState, reason: AgoraAudioLocalReason) {
        Log.d { "Local audio: state=$localAudioStateChanged, reason=$reason" }
        when (localAudioStateChanged) {
            AgoraAudioLocalStateFailed -> rtcEvent(engine) { events, id -> events.onMicrophoneFailed(id, reason.toInt()) }
            AgoraAudioLocalStateRecording, AgoraAudioLocalStateEncoding -> rtcEvent(engine) { events, id -> events.onMicrophoneBack(id) }
            else -> Unit
        }
    }
}

/** Agora's iOS audio route code as the SDK's route; null for "default", which says nothing about the device. */
internal fun audioRouteOf(routing: AgoraAudioOutputRouting): AudioRoute? = when (routing) {
    AgoraAudioOutputRoutingEarpiece -> AudioRoute.EARPIECE
    AgoraAudioOutputRoutingSpeakerphone, AgoraAudioOutputRoutingLoudspeaker -> AudioRoute.SPEAKER
    AgoraAudioOutputRoutingHeadset, AgoraAudioOutputRoutingHeadsetNoMic -> AudioRoute.WIRED_HEADSET
    AgoraAudioOutputRoutingBluetoothDeviceHfp, AgoraAudioOutputRoutingBluetoothDeviceA2dp -> AudioRoute.BLUETOOTH
    AgoraAudioOutputRoutingUsb -> AudioRoute.USB
    AgoraAudioOutputRoutingDefault -> null
    else -> AudioRoute.OTHER
}

/** Agora's iOS audio route codes (`AgoraAudioOutputRouting`), named for the log. */
private fun audioRouteName(routing: AgoraAudioOutputRouting) = when (routing) {
    AgoraAudioOutputRoutingDefault -> "default"
    AgoraAudioOutputRoutingHeadset -> "wired headset"
    AgoraAudioOutputRoutingEarpiece -> "earpiece"
    AgoraAudioOutputRoutingHeadsetNoMic -> "wired headset without microphone"
    AgoraAudioOutputRoutingSpeakerphone -> "speaker"
    AgoraAudioOutputRoutingLoudspeaker -> "loudspeaker"
    AgoraAudioOutputRoutingBluetoothDeviceHfp -> "bluetooth, call profile (HFP)"
    AgoraAudioOutputRoutingUsb -> "USB"
    AgoraAudioOutputRoutingHdmi -> "HDMI"
    AgoraAudioOutputRoutingDisplayPort -> "DisplayPort"
    AgoraAudioOutputRoutingAirPlay -> "AirPlay"
    AgoraAudioOutputRoutingBluetoothDeviceA2dp -> "bluetooth, media profile (A2DP)"
    else -> "unknown"
}
