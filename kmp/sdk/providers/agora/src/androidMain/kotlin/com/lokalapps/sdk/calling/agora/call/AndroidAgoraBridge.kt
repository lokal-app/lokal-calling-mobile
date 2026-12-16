package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.agora.common.*
import com.lokalapps.sdk.calling.agora.signaling.*
import com.lokalapps.sdk.calling.agora.media.*

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.core.logging.Log
import android.content.Context
import kotlin.time.TimeSource

/** Coordinates provider resources; native SDKs remain lazy until connect/accepted call. */
internal class AndroidAgoraBridge(private val context: Context) : AgoraTransport {
    private val signaling = AndroidAgoraSignalingClient()
    private var events: AgoraTransportEvents? = null
    private var appId = ""
    private val audio = AndroidAgoraAudioEngine(context, { appId }, { events })
    override fun connect(config: AgoraConnectionConfig, events: AgoraTransportEvents) {
        disconnect(); this.events = events
        appId = config.credentials.appId
        signaling.connect(config, events)
    }
    override fun publish(recipient: String, body: String, messageId: String) = signaling.publish(recipient, body, messageId)
    override fun joinAudio(callId: String, channel: String, uid: UInt, credentials: AgoraCredentials, onSpeaker: Boolean, disconnectDetectionTimeoutMillis: Long) =
        audio.joinAudio(callId, channel, uid, credentials, onSpeaker, disconnectDetectionTimeoutMillis)
    override fun leaveAudio() = audio.leaveAudio()
    override fun watchAudioDevices(callId: String) = audio.watchDevices(callId)
    override fun stopWatchingAudioDevices() = audio.stopWatchingDevices()
    override fun setMicrophoneMuted(muted: Boolean) = audio.setMicrophoneMuted(muted)
    override fun setOnHold(onHold: Boolean, microphoneMuted: Boolean) = audio.setOnHold(onHold, microphoneMuted)
    override fun setMicrophoneOn(on: Boolean) = audio.setMicrophoneOn(on)
    override fun setAudioRoute(route: AudioRoute) = audio.setAudioRoute(route)
    override suspend fun renewCredentials(credentials: AgoraCredentials, scope: AgoraCredentialScope): CallingError? {
        return if (scope == AgoraCredentialScope.MEDIA) audio.renew(credentials) else signaling.renew(credentials)
    }
    override fun disconnect() {
        val started = TimeSource.Monotonic.markNow()
        try { audio.stopWatchingDevices(); audio.leaveAudio() } finally {
            val audioMillis = started.elapsedNow().inWholeMilliseconds
            try { signaling.disconnect() } finally {
                events = null; appId = ""
                Log.d { "Agora disconnect on the main thread: audio $audioMillis ms, total ${started.elapsedNow().inWholeMilliseconds} ms" }
            }
        }
    }
}
