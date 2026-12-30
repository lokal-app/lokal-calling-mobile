@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.lokalapps.sdk.calling.agora.media

import com.lokalapps.sdk.calling.agora.common.*
import com.lokalapps.sdk.calling.agora.*

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.calling.agora.nativertc.*
import com.lokalapps.sdk.core.logging.Log
import kotlinx.cinterop.*
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryOptionAllowBluetooth
import platform.AVFAudio.AVAudioSessionCategoryOptionAllowBluetoothA2DP
import platform.AVFAudio.AVAudioSessionCategoryPlayAndRecord
import platform.AVFAudio.AVAudioSessionModeVoiceChat
import platform.AVFAudio.AVAudioSessionPortOverrideNone
import platform.AVFAudio.AVAudioSessionPortOverrideSpeaker
import platform.AVFAudio.setActive
import platform.CoreTelephony.CTTelephonyNetworkInfo
import platform.darwin.*

/**
 * Shared by every audio engine in the process, so one made after shutdown and reuse waits for the old one's release.
 * Agora's iOS engine is a process singleton (`sharedEngineWithConfig`), so overlapping two is even less safe.
 */
private val releases = EngineRelease { millis, block ->
    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, millis * 1_000_000), dispatch_get_main_queue(), block)
}

/**
 * The radio the phone's mobile data uses, as iOS names it, or null when it has none or can't say. Agora's own reading
 * calls a 5G network 3G. A failure here only leaves Agora's reading in place.
 */
private fun cellularRadio(): String? = try {
    val info = CTTelephonyNetworkInfo()
    val radios = info.serviceCurrentRadioAccessTechnology
    (info.dataServiceIdentifier?.let { radios?.get(it) } ?: radios?.values?.firstOrNull()) as? String
} catch (failure: Throwable) {
    Log.w { "The phone's mobile network kind was not read: $failure" }
    null
}

/** How often the engine checks that CallKit still has the call. One answered in the app is let go soon after it joins. */
private const val CALLKIT_RECHECK_MILLIS = 2_000L

/** Audio engine and delegates exist only for an accepted call. */
internal class IosAgoraAudioEngine(private val appId: () -> String, private val eventSource: () -> AgoraTransportEvents?) {
    internal val events get() = eventSource()
    internal var rtc: AgoraRtcEngineKit? = null
    internal var generation = 0
    private var activeCallId: String? = null
    private var audioDelegate: IosAgoraAudioDelegate? = null
    /**
     * Agora may not change the audio session: CallKit has the call, so CallKit turns the session on and off and the
     * engine only sets its kind. Left to itself, Agora takes the session back from a phone call the user swapped to,
     * which ends that call, and its sound doesn't return after a hold.
     */
    private var sessionRestricted = false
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
        sessionRestricted = callKitShowsCall(callId)
        if (sessionRestricted) restrictSession(engine, callId)
        engine.enableAudio()
        // For the call's numbers: who is speaking, about five times a second.
        engine.enableAudioVolumeIndication(SPEAKING_INTERVAL_MILLIS.toLong(), smooth = 3, reportVad = true)
        val parameters = peerOfflineParameters(disconnectDetectionTimeoutMillis)
        engine.setParameters(parameters).let { code ->
            if (code != 0) reportUnexpected("parameter_refused", mapOf("parameters" to parameters, "code" to code.toString())) {
                "Agora refused $parameters ($code)"
            }
        }
        engine.setDefaultAudioRouteToSpeakerphone(onSpeaker)
        if (sessionRestricted && onSpeaker) overrideSpeaker(true)
        val options = AgoraRtcChannelMediaOptions().apply {
            channelProfile = AgoraChannelProfileCommunication
            publishMicrophoneTrack = true
            publishCameraTrack = false
            autoSubscribeAudio = true
            autoSubscribeVideo = false
        }
        check(engine.joinChannelByToken(selected.rtcToken, channelId = channel, uid = uid.toULong(), mediaOptions = options, joinSuccess = null), "Join audio")
    }
    private fun restrictSession(engine: AgoraRtcEngineKit, callId: String) {
        val set = AVAudioSession.sharedInstance().setCategory(
            AVAudioSessionCategoryPlayAndRecord, mode = AVAudioSessionModeVoiceChat,
            // Both kinds of Bluetooth, as Stream's library sets for a call.
            options = AVAudioSessionCategoryOptionAllowBluetooth or AVAudioSessionCategoryOptionAllowBluetoothA2DP, error = null,
        )
        engine.setAudioSessionOperationRestriction(AgoraAudioSessionOperationRestrictionAll)
        Log.i { "CallKit has the call; Agora leaves the audio session alone: callId=$callId, categorySet=$set" }
        recheckCallKit(engine, callId, generation)
    }
    /**
     * A call answered in the app is let go by CallKit, perhaps only after the engine joined. Then Agora owns the
     * session again. Checked for as long as the call's audio is up, since CallKit says nothing when it lets go.
     */
    private fun recheckCallKit(engine: AgoraRtcEngineKit, callId: String, epoch: Int) {
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, CALLKIT_RECHECK_MILLIS * 1_000_000), dispatch_get_main_queue()) {
            if (epoch != generation || rtc !== engine) return@dispatch_after
            if (callKitShowsCall(callId)) return@dispatch_after recheckCallKit(engine, callId, epoch)
            sessionRestricted = false
            engine.setAudioSessionOperationRestriction(AgoraAudioSessionOperationRestrictionNone)
            val active = AVAudioSession.sharedInstance().setActive(true, error = null)
            Log.w { "CallKit let the call go; Agora has the audio session again: callId=$callId, active=$active" }
        }
    }
    /** The speaker, set on the session itself: Agora can't while it is restricted. */
    private fun overrideSpeaker(on: Boolean): Boolean {
        val set = AVAudioSession.sharedInstance().overrideOutputAudioPort(
            if (on) AVAudioSessionPortOverrideSpeaker else AVAudioSessionPortOverrideNone, error = null,
        )
        Log.d { "Speaker set on the audio session: on=$on, set=$set" }
        return set
    }
    fun leaveAudio() {
        generation++
        sessionRestricted = false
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
        val result = engine.setEnableSpeakerphone(route == AudioRoute.SPEAKER)
        if (sessionRestricted && !overrideSpeaker(route == AudioRoute.SPEAKER)) {
            return CommandResult.Rejected(CallingError(CallingErrorCode.PROVIDER_FAILURE, "The audio session didn't take the speaker change."))
        }
        return audioControlResult(result, "Set speakerphone")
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
    override fun rtcEngine(engine: AgoraRtcEngineKit, didJoinChannel: String, withUid: ULong, elapsed: Long) {
        val agoraCallId = engine.getCallId()
        // Asked for once: Agora tells of the network's kind only when it changes.
        val agoraType = engine.getNetworkType().toInt()
        val networkType = networkKind(agoraType, ::cellularRadio)
        rtcEvent(engine) { events, id ->
            events.onLocalJoined(id)
            agoraCallId?.let { events.onAudioStats(id, AudioStats.AgoraCallId(it)) }
            events.onAudioStats(id, AudioStats.NetworkType(networkType, agoraType))
        }
    }
    // Twice every interval: once for this phone's user, alone and as uid 0, and once for the others.
    @ObjCSignatureOverride
    override fun rtcEngine(engine: AgoraRtcEngineKit, reportAudioVolumeIndicationOfSpeakers: List<*>, totalVolume: Long) {
        val heard = reportAudioVolumeIndicationOfSpeakers.filterIsInstance<AgoraRtcAudioVolumeInfo>().takeIf { it.isNotEmpty() } ?: return
        val local = heard.size == 1 && heard[0].uid == 0uL
        val speaking = if (local) heard[0].vad == 1uL else heard.any { it.uid != 0uL && it.volume.toInt() >= REMOTE_SPEAKING_VOLUME }
        // Silence adds nothing, so it isn't reported.
        if (speaking) rtcEvent(engine) { events, id -> events.onAudioStats(id, AudioStats.Speaking(local, SPEAKING_INTERVAL_MILLIS)) }
    }
    @ObjCSignatureOverride
    override fun rtcEngine(engine: AgoraRtcEngineKit, remoteAudioStateChangedOfUid: ULong, state: AgoraAudioRemoteState, reason: AgoraAudioRemoteReason, elapsed: Long) {
        Log.d { "Remote audio: state=$state, reason=$reason, callId=$callId" }
        if (state == AgoraAudioRemoteStateDecoding) rtcEvent(engine) { events, id ->
            events.onAudioStats(id, AudioStats.RemoteAudioPlaying)
            events.onAudioStats(id, AudioStats.FirstAudio(elapsed.toInt()))
        }
    }
    @ObjCSignatureOverride
    override fun rtcEngine(engine: AgoraRtcEngineKit, reportRtcStats: AgoraChannelStats) {
        val s = reportRtcStats
        val report = AudioStats.Channel(
            s.txPacketLossRate.toInt(), s.rxPacketLossRate.toInt(), s.lastmileDelay.toInt(),
            s.txAudioKBitrate.toInt(), s.rxAudioKBitrate.toInt(), s.txAudioBytes.toLong(), s.rxAudioBytes.toLong(),
            s.gatewayRtt.toInt(), s.cpuAppUsage, s.cpuTotalUsage, s.memoryAppUsageRatio,
            s.memoryAppUsageInKbytes.toInt(), s.memoryTotalUsageRatio,
        )
        rtcEvent(engine) { events, id -> events.onAudioStats(id, report) }
    }
    @ObjCSignatureOverride
    override fun rtcEngine(engine: AgoraRtcEngineKit, remoteAudioStats: AgoraRtcRemoteAudioStats) {
        val s = remoteAudioStats
        val report = AudioStats.RemoteAudio(
            s.mosValue.toInt(), s.totalFrozenTime.toInt(), s.e2eDelay.toInt(), s.audioLossRate.toInt(), s.jitterBufferDelay.toInt(),
            s.frozenRate.toInt(), s.plcCount.toInt(), s.networkTransportDelay.toInt(), s.qualityChangedReason.toInt(),
        )
        rtcEvent(engine) { events, id -> events.onAudioStats(id, report) }
    }
    @ObjCSignatureOverride
    override fun rtcEngine(engine: AgoraRtcEngineKit, localAudioStats: AgoraRtcLocalAudioStats) {
        val s = localAudioStats
        val report = AudioStats.LocalAudio(s.sentSampleRate.toInt(), s.internalCodec.toInt(), s.audioDeviceDelay.toInt())
        rtcEvent(engine) { events, id -> events.onAudioStats(id, report) }
    }
    @ObjCSignatureOverride
    override fun rtcEngine(engine: AgoraRtcEngineKit, networkTypeChanged: AgoraNetworkType) {
        val agoraType = networkTypeChanged.toInt()
        val type = networkKind(agoraType, ::cellularRadio)
        rtcEvent(engine) { events, id -> events.onAudioStats(id, AudioStats.NetworkType(type, agoraType)) }
    }
    @ObjCSignatureOverride
    override fun rtcEngine(engine: AgoraRtcEngineKit, networkQuality: ULong, txQuality: AgoraNetworkQuality, rxQuality: AgoraNetworkQuality) {
        // uid 0 is this phone.
        if (networkQuality == 0uL) rtcEvent(engine) { events, id -> events.onAudioStats(id, AudioStats.Network(txQuality.toInt(), rxQuality.toInt())) }
    }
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
