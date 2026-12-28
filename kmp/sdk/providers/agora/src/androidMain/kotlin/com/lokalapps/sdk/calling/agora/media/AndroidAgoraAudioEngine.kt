package com.lokalapps.sdk.calling.agora.media

import com.lokalapps.sdk.calling.agora.common.*
import com.lokalapps.sdk.calling.agora.*

import com.lokalapps.sdk.core.logging.Log

import com.lokalapps.sdk.calling.*
import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.agora.rtc2.*

/** Shared by every audio engine in the process, so one made after shutdown and reuse waits for the old one's release. */
private val releases = EngineRelease { millis, block -> Handler(Looper.getMainLooper()).postDelayed(block, millis) }

/** Owns one audio engine and its immutable call callback context. */
internal class AndroidAgoraAudioEngine(private val context: Context, private val appId: () -> String, private val events: () -> AgoraTransportEvents?) {
    private val main = Handler(Looper.getMainLooper())
    private var rtc: RtcEngine? = null
    private var media = 0
    private val audio = context.getSystemService(AudioManager::class.java)
    /** Watches headsets come and go during the current call, from ringing on. */
    private var devices: AudioDeviceCallback? = null
    fun joinAudio(callId: String, channel: String, uid: UInt, credentials: AgoraCredentials, onSpeaker: Boolean, disconnectDetectionTimeoutMillis: Long) {
        leaveAudio()
        // The previous call's engine, or an engine from before a shutdown, may still be releasing.
        releases.whenReleased(this) { start(callId, channel, uid, credentials, onSpeaker, disconnectDetectionTimeoutMillis) }
    }
    private fun start(callId: String, channel: String, uid: UInt, credentials: AgoraCredentials, onSpeaker: Boolean, disconnectDetectionTimeoutMillis: Long) {
        val selected = credentials
        val mediaEpoch = media
        fun emit(block: (AgoraTransportEvents) -> Unit) { main.post { if (mediaEpoch == media) events()?.let(block) } }
        // The numbers are for reading later: a fault while reading one must not reach Agora's thread or the call.
        val reading = CallStatsReading("agora")
        try {
            val engine = RtcEngine.create(context, appId(), object : IRtcEngineEventHandler() {
                override fun onJoinChannelSuccess(channel: String?, uid: Int, elapsed: Int) {
                    emit {
                        it.onLocalJoined(callId)
                        // Agora's own ID for the call, which exists from the join until the audio is left.
                        reading.read("call_id") { rtc?.callId }?.let { id -> it.onAudioStats(callId, AudioStats.AgoraCallId(id)) }
                        // Asked for once: Agora tells of the network's kind only when it changes.
                        reading.read("network_type") { rtc?.networkType }?.let { type -> it.onAudioStats(callId, AudioStats.NetworkType(type)) }
                    }
                }
                // Twice every interval: once for this phone's user, alone and as uid 0, and once for the others.
                override fun onAudioVolumeIndication(speakers: Array<out IRtcEngineEventHandler.AudioVolumeInfo>?, totalVolume: Int) {
                    val heard = speakers?.takeIf { it.isNotEmpty() } ?: return
                    val local = heard.size == 1 && heard[0].uid == 0
                    val speaking = reading.read("speaking") {
                        if (local) heard[0].vad == 1 else heard.any { it.uid != 0 && it.volume >= REMOTE_SPEAKING_VOLUME }
                    } ?: return
                    // Silence adds nothing, so it isn't reported.
                    if (speaking) emit { it.onAudioStats(callId, AudioStats.Speaking(local, SPEAKING_INTERVAL_MILLIS)) }
                }
                override fun onRemoteAudioStateChanged(uid: Int, state: Int, reason: Int, elapsed: Int) {
                    Log.d { "Remote audio: state=$state, reason=$reason, callId=$callId" }
                    if (state == Constants.REMOTE_AUDIO_STATE_DECODING) emit {
                        it.onAudioStats(callId, AudioStats.RemoteAudioPlaying)
                        it.onAudioStats(callId, AudioStats.FirstAudio(elapsed))
                    }
                }
                override fun onRtcStats(stats: IRtcEngineEventHandler.RtcStats?) {
                    val s = stats ?: return
                    val report = reading.read("channel") {
                        AudioStats.Channel(
                            s.txPacketLossRate, s.rxPacketLossRate, s.lastmileDelay,
                            s.txAudioKBitRate, s.rxAudioKBitRate, s.txAudioBytes.toLong(), s.rxAudioBytes.toLong(),
                            s.gatewayRtt, s.cpuAppUsage, s.cpuTotalUsage, s.memoryAppUsageRatio,
                            s.memoryAppUsageInKbytes, s.memoryTotalUsageRatio,
                        )
                    } ?: return
                    emit { it.onAudioStats(callId, report) }
                }
                override fun onRemoteAudioStats(stats: IRtcEngineEventHandler.RemoteAudioStats?) {
                    val s = stats ?: return
                    val report = reading.read("remote_audio") {
                        AudioStats.RemoteAudio(
                            s.mosValue, s.totalFrozenTime, s.e2eDelay, s.audioLossRate, s.jitterBufferDelay,
                            s.frozenRate, s.plcCount, s.networkTransportDelay, s.qualityChangedReason,
                        )
                    } ?: return
                    emit { it.onAudioStats(callId, report) }
                }
                override fun onLocalAudioStats(stats: IRtcEngineEventHandler.LocalAudioStats?) {
                    val s = stats ?: return
                    val report = reading.read("local_audio") { AudioStats.LocalAudio(s.sentSampleRate, s.internalCodec, s.audioDeviceDelay) } ?: return
                    emit { it.onAudioStats(callId, report) }
                }
                override fun onNetworkTypeChanged(type: Int) { emit { it.onAudioStats(callId, AudioStats.NetworkType(type)) } }
                override fun onNetworkQuality(uid: Int, txQuality: Int, rxQuality: Int) {
                    // uid 0 is this phone.
                    if (uid == 0) emit { it.onAudioStats(callId, AudioStats.Network(txQuality, rxQuality)) }
                }
                override fun onUserJoined(uid: Int, elapsed: Int) { emit { it.onRemoteJoined(callId, userIdOf(uid)) } }
                override fun onUserOffline(uid: Int, reason: Int) {
                    val dropped = reason == Constants.USER_OFFLINE_DROPPED
                    emit { it.onRemoteLeft(callId, userIdOf(uid), dropped) }
                }
                override fun onError(err: Int) {
                    val error = AgoraErrors.audioError(err)
                    if (error == null) AgoraErrors.ignoredAudioError(err, callId) else emit { it.onFailure(error, callId) }
                }
                override fun onConnectionStateChanged(state: Int, reason: Int) {
                    when (state) {
                        Constants.CONNECTION_STATE_RECONNECTING -> emit { it.onAudioReconnecting(callId) }
                        Constants.CONNECTION_STATE_CONNECTED -> emit { it.onAudioConnected(callId) }
                        Constants.CONNECTION_STATE_FAILED -> emit { it.onFailure(AgoraErrors.audioConnectionFailed(reason), callId) }
                    }
                }
                // Only a warning after 10 s: Agora keeps retrying. The call's reconnect window decides when to give up.
                override fun onConnectionLost() { emit { it.onAudioReconnecting(callId) } }
                override fun onTokenPrivilegeWillExpire(token: String?) { emit { it.onCredentialsExpiring(AgoraCredentialScope.MEDIA, callId) } }
                override fun onRequestToken() { emit { it.onCredentialsExpiring(AgoraCredentialScope.MEDIA, callId) } }
                // Where the call's sound plays now, for example a Bluetooth headset.
                override fun onAudioRouteChanged(routing: Int) {
                    Log.i { "Audio route: ${audioRouteName(routing)} ($routing), callId=$callId" }
                    audioRouteOf(routing)?.let { route -> emit { it.onAudioRouteChanged(callId, route) } }
                }
                override fun onLocalAudioStateChanged(state: Int, error: Int) {
                    Log.d { "Local audio: state=$state, reason=$error, callId=$callId" }
                    when (state) {
                        Constants.LOCAL_AUDIO_STREAM_STATE_FAILED -> emit { it.onMicrophoneFailed(callId, error) }
                        Constants.LOCAL_AUDIO_STREAM_STATE_RECORDING, Constants.LOCAL_AUDIO_STREAM_STATE_ENCODING ->
                            emit { it.onMicrophoneBack(callId) }
                    }
                }
            })
            rtc = engine
            engine.setChannelProfile(Constants.CHANNEL_PROFILE_COMMUNICATION)
            val parameters = peerOfflineParameters(disconnectDetectionTimeoutMillis)
            engine.setParameters(parameters).let { code ->
                if (code != 0) reportUnexpected("parameter_refused", mapOf("parameters" to parameters, "code" to code.toString())) {
                    "Agora refused $parameters ($code)"
                }
            }
            engine.enableAudio()
            // Who is speaking, for the call's summary. With this phone's user, Agora says whether it is a voice.
            engine.enableAudioVolumeIndication(SPEAKING_INTERVAL_MILLIS, 3, true)
            engine.setDefaultAudioRoutetoSpeakerphone(onSpeaker)
            val options = ChannelMediaOptions().apply {
                channelProfile = Constants.CHANNEL_PROFILE_COMMUNICATION
                publishMicrophoneTrack = true
                publishCameraTrack = false
                autoSubscribeAudio = true
                autoSubscribeVideo = false
            }
            // Agora's Java API takes the unsigned number as an Int: numbers past Int.MAX_VALUE wrap, as Agora expects.
            checkMediaResult(callId, engine.joinChannel(selected.rtcToken, channel, uid.toInt(), options), "Join audio")
        } catch (e: Exception) {
            reportUnexpected("audio_start_failed", mapOf("call_id" to callId), e) { "Could not start audio: callId=$callId" }
            events()?.onAudioFailure(callId, "Could not start audio: ${e.javaClass.simpleName}")
        }
    }
    fun leaveAudio() {
        media++
        releases.cancelWaiting(this)
        val engine = rtc ?: return
        rtc = null
        try { engine.leaveChannel() } finally {
            // Asynchronous: the synchronous destroy blocked the main thread for ~250 ms at every hang-up.
            releases.release { done -> RtcEngine.destroy { main.post(done) } }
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
    /**
     * Agora's own route switch for calls. Agora warns against mixing it with `setEnableSpeakerphone`, so the
     * speaker goes through it too.
     */
    fun setAudioRoute(route: AudioRoute): CommandResult {
        val engine = rtc ?: return CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "No audio engine."))
        val code = agoraRouteOf(route)
            ?: return CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "Agora can't play the sound on $route."))
        Log.i { "Setting the audio route: ${audioRouteName(code)} ($code)" }
        return audioControlResult(engine.setRouteInCommunicationMode(code), "Set audio route")
    }
    /** Reports the devices now, as Android calls back at once, and again whenever one comes or goes. */
    fun watchDevices(callId: String) {
        stopWatchingDevices()
        val watch = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = report()
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = report()
            fun report() {
                // Already on the main thread. A callback after stopping belongs to an older call.
                if (devices === this) events()?.onAudioDevicesChanged(callId, availableDevices())
            }
        }
        devices = watch
        audio.registerAudioDeviceCallback(watch, main)
    }
    fun stopWatchingDevices() {
        devices?.let { audio.unregisterAudioDeviceCallback(it) }
        devices = null
    }
    /** Android 12 and later list the devices a call can use; older versions list every output. */
    private fun availableDevices(): List<AudioDevice> {
        val all = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) audio.availableCommunicationDevices
        else audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        return audioDevices(all.map { it.type to it.productName?.toString() }, phone = Build.MODEL)
    }
    private fun checkMediaResult(callId: String, code: Int, operation: String) { if (code < 0) events()?.onAudioFailure(callId, "$operation failed ($code).", code.toString()) }
    fun renew(value: AgoraCredentials): CallingError? {
            val engine = rtc ?: return CallingError(CallingErrorCode.INVALID_STATE, "No audio engine.")
            val code = engine.renewToken(value.rtcToken)
            return if (code < 0) CallingError(CallingErrorCode.CREDENTIAL_FAILURE, "Audio credential renewal failed.", code.toString()) else null
    }
}
/** A user's ID from the number Agora reports them by. Agora's Java API gives the unsigned number as an Int. */
internal fun userIdOf(uid: Int): String = uid.toUInt().toString()

private fun AgoraTransportEvents.onAudioFailure(callId: String, message: String, providerCode: String? = null) =
    onFailure(AgoraErrors.audioFailed(message, providerCode), callId)

/** Agora's Android audio route code as the SDK's route; null for "default", which says nothing about the device. */
internal fun audioRouteOf(routing: Int): AudioRoute? = when (routing) {
    Constants.AUDIO_ROUTE_EARPIECE -> AudioRoute.EARPIECE
    Constants.AUDIO_ROUTE_SPEAKERPHONE, Constants.AUDIO_ROUTE_LOUDSPEAKER -> AudioRoute.SPEAKER
    Constants.AUDIO_ROUTE_HEADSET, Constants.AUDIO_ROUTE_HEADSETNOMIC -> AudioRoute.WIRED_HEADSET
    Constants.AUDIO_ROUTE_BLUETOOTH_DEVICE_HFP, Constants.AUDIO_ROUTE_BLUETOOTH_DEVICE_A2DP -> AudioRoute.BLUETOOTH
    Constants.AUDIO_ROUTE_USBDEVICE, Constants.AUDIO_ROUTE_USB_HEADSET -> AudioRoute.USB
    Constants.AUDIO_ROUTE_DEFAULT -> null
    else -> AudioRoute.OTHER
}

/**
 * Android's devices, as type and name, as the routes a call can pick: one per route, in [AudioRoute] order.
 * Bluetooth counts only with its call profile (SCO), since the media profile (A2DP) has no microphone.
 * Without the "Nearby devices" permission (`BLUETOOTH_CONNECT`), Android names a Bluetooth headset after
 * [phone], the phone's model, so that name is dropped.
 * A wired or USB headset hides the earpiece: Android won't play a call there while one is connected, though some
 * phones (a vivo V2401) still list it, and choosing it would change nothing. Bluetooth doesn't hide it.
 */
internal fun audioDevices(devices: List<Pair<Int, String?>>, phone: String): List<AudioDevice> = devices
    .mapNotNull { (type, name) ->
        val route = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> AudioRoute.EARPIECE
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> AudioRoute.SPEAKER
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> AudioRoute.WIRED_HEADSET
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> AudioRoute.BLUETOOTH
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> AudioRoute.USB
            else -> return@mapNotNull null
        }
        // The phone's own parts and wired jacks are named after the phone, which says nothing.
        AudioDevice(route, name?.takeIf { (route == AudioRoute.BLUETOOTH || route == AudioRoute.USB) && it.isNotBlank() && it != phone })
    }
    .distinctBy { it.route }
    .sortedBy { it.route.ordinal }
    .let { listed ->
        if (listed.none { it.route == AudioRoute.WIRED_HEADSET || it.route == AudioRoute.USB }) listed
        else listed.filter { it.route != AudioRoute.EARPIECE }
    }

/** The SDK's route as Agora's code for `setRouteInCommunicationMode`; null when Agora can't route there. */
internal fun agoraRouteOf(route: AudioRoute): Int? = when (route) {
    AudioRoute.EARPIECE -> Constants.AUDIO_ROUTE_EARPIECE
    AudioRoute.SPEAKER -> Constants.AUDIO_ROUTE_SPEAKERPHONE
    AudioRoute.WIRED_HEADSET -> Constants.AUDIO_ROUTE_HEADSET
    AudioRoute.BLUETOOTH -> Constants.AUDIO_ROUTE_BLUETOOTH_DEVICE_HFP
    AudioRoute.USB -> Constants.AUDIO_ROUTE_USB_HEADSET
    AudioRoute.OTHER -> null
}

/** Agora's Android audio route codes (`Constants.AUDIO_ROUTE_*`), named for the log. */
private fun audioRouteName(routing: Int) = when (routing) {
    Constants.AUDIO_ROUTE_DEFAULT -> "default"
    Constants.AUDIO_ROUTE_HEADSET -> "wired headset"
    Constants.AUDIO_ROUTE_EARPIECE -> "earpiece"
    Constants.AUDIO_ROUTE_HEADSETNOMIC -> "wired headset without microphone"
    Constants.AUDIO_ROUTE_SPEAKERPHONE -> "speaker"
    Constants.AUDIO_ROUTE_LOUDSPEAKER -> "loudspeaker"
    Constants.AUDIO_ROUTE_BLUETOOTH_DEVICE_HFP -> "bluetooth, call profile (HFP)"
    Constants.AUDIO_ROUTE_USBDEVICE -> "USB device"
    Constants.AUDIO_ROUTE_HDMI -> "HDMI"
    Constants.AUDIO_ROUTE_USB_HEADSET -> "USB headset"
    Constants.AUDIO_ROUTE_BLUETOOTH_DEVICE_A2DP -> "bluetooth, media profile (A2DP)"
    else -> "unknown"
}
