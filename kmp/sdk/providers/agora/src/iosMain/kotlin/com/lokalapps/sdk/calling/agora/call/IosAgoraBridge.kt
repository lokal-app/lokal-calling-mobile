@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.agora.common.*
import com.lokalapps.sdk.calling.agora.signaling.*
import com.lokalapps.sdk.calling.agora.media.*

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.core.logging.Log
import kotlin.time.TimeSource

/** Coordinates native resource ownership without presenting UI. Core checks microphone permission before a call. */
internal class IosAgoraBridge : AgoraTransport {
    private var appId = ""
    private var events: AgoraTransportEvents? = null
    private val signaling = IosAgoraSignalingClient()
    private val audio = IosAgoraAudioEngine({ appId }, { events })
    override fun connect(config: AgoraConnectionConfig, events: AgoraTransportEvents) {
        disconnect(); this.events = events
        appId = config.credentials.appId
        signaling.connect(config, events)
    }
    override fun publish(recipient: String, body: String, messageId: String) = signaling.publish(recipient, body, messageId)
    override fun joinAudio(callId: String, channel: String, uid: UInt, credentials: AgoraCredentials, onSpeaker: Boolean, disconnectDetectionTimeoutMillis: Long) =
        audio.joinAudio(callId, channel, uid, credentials, onSpeaker, disconnectDetectionTimeoutMillis)
    override fun leaveAudio() = audio.leaveAudio()
    // iOS doesn't list devices yet: calls show the earpiece and the speaker.
    override fun watchAudioDevices(callId: String) {}
    override fun stopWatchingAudioDevices() {}
    override fun setMicrophoneMuted(muted: Boolean) = audio.setMicrophoneMuted(muted)
    override fun setOnHold(onHold: Boolean, microphoneMuted: Boolean) = audio.setOnHold(onHold, microphoneMuted)
    override fun setMicrophoneOn(on: Boolean) = audio.setMicrophoneOn(on)
    override fun setAudioRoute(route: AudioRoute) = audio.setAudioRoute(route)
    override suspend fun renewCredentials(credentials: AgoraCredentials, scope: AgoraCredentialScope): CallingError? {
        return if (scope == AgoraCredentialScope.MEDIA) audio.renew(credentials) else signaling.renew(credentials)
    }
    override fun disconnect() {
        val started = TimeSource.Monotonic.markNow()
        try { audio.leaveAudio() } finally {
            val audioMillis = started.elapsedNow().inWholeMilliseconds
            try { signaling.disconnect() } finally {
                events = null; appId = ""
                Log.d { "Agora disconnect on the main thread: audio $audioMillis ms, total ${started.elapsedNow().inWholeMilliseconds} ms" }
            }
        }
    }
}
