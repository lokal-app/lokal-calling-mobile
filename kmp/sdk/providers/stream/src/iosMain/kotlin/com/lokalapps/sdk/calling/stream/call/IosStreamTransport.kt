@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
package com.lokalapps.sdk.calling.stream.call

import com.lokalapps.sdk.calling.AudioRoute
import com.lokalapps.sdk.calling.CallingError
import com.lokalapps.sdk.calling.CallingErrorCode
import com.lokalapps.sdk.calling.CommandResult
import com.lokalapps.sdk.calling.NetworkQuality
import com.lokalapps.sdk.calling.stream.common.*
import com.lokalapps.sdk.calling.stream.shim.LKStreamBridgeListenerProtocol
import com.lokalapps.sdk.calling.stream.shim.LKStreamBridgeProtocol
import com.lokalapps.sdk.core.logging.Log
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import platform.Foundation.NSClassFromString
import platform.darwin.NSObject
import platform.darwin.NSObjectMeta
import kotlin.coroutines.resume

/**
 * Stream's iOS SDK as the handler sees it. One instance is one login.
 *
 * Stream's iOS SDK is Swift only, which Kotlin can't call. The app holds a small Swift package, the shim, that
 * implements an Objective-C protocol with Stream. Kotlin knows only that protocol and finds the shim's class by name.
 * The shim calls back on the main queue.
 */
internal class IosStreamTransport : StreamTransport {
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var bridge: LKStreamBridgeProtocol? = null
    /** Kept here: the shim holds its listener weakly. */
    private var listener: Listener? = null

    override fun connect(config: StreamConnectPayload, events: StreamTransportEvents) {
        val shim = (NSClassFromString(SHIM_CLASS) as? NSObjectMeta)?.new() as? LKStreamBridgeProtocol
        if (shim == null) {
            reportUnexpected("shim_missing") { "The app has no Stream shim: class $SHIM_CLASS was not found." }
            events.onDisconnected(CallingError(CallingErrorCode.PROVIDER_UNAVAILABLE, "The app doesn't include Lokal's Stream package for iOS."))
            return
        }
        val listener = Listener(events)
        this.listener = listener
        bridge = shim
        shim.setListener(listener)
        shim.connectWithApiKey(config.apiKey, config.userId, config.userToken)
    }

    private inner class Listener(private val events: StreamTransportEvents) : NSObject(), LKStreamBridgeListenerProtocol {
        override fun onConnectionState(state: String, error: String?, code: String?, detail: String?) {
            // The whole error goes to the log. The app's error has Stream's own short message and code, as on Android.
            Log.d { "Stream connection: $state${error?.let { ", $it" }.orEmpty()}${code?.let { ", code=$it" }.orEmpty()}${detail?.let { ", detail=$it" }.orEmpty()}" }
            when (state) {
                "connected" -> events.onConnected()
                "reconnecting" -> events.onReconnecting()
                // The shim found a token error in Stream's own error.
                "unauthorized" -> events.onDisconnected(streamTokenRefused(error, code))
                else -> events.onDisconnected(CallingError(CallingErrorCode.PROVIDER_FAILURE, "Stream did not connect" + (error?.let { ": $it" } ?: ".")))
            }
        }

        override fun onRingWithCallType(callType: String, callId: String, callerId: String, custom: String?) =
            events.onRing(StreamInvitation(StreamCallRef(callType, callId), callerId, readCustom(custom, callId)))

        override fun onAcceptedWithCallId(callId: String) = events.onAccepted(callId)
        override fun onRejectedWithCallId(callId: String, reason: String?) = events.onRejected(callId, reason)
        override fun onAnsweredOnOtherDeviceWithCallId(callId: String, accepted: Boolean) = events.onAnsweredOnOtherDevice(callId, accepted)
        override fun onEndedWithCallId(callId: String, reason: String?) = events.onEnded(callId, reason)
        override fun onRemoteJoinedWithCallId(callId: String) = events.onRemoteJoined(callId)
        override fun onLogWithLevel(level: Long, message: String) = when (level) {
            0L -> Log.d(tag = STREAM_LOG_TAG) { message }
            1L -> Log.i(tag = STREAM_LOG_TAG) { message }
            // An error is a warning here: Stream calls routine things errors, such as a network path that didn't
            // work. A real failure reaches the app from the SDK itself, with a code.
            else -> Log.w(tag = STREAM_LOG_TAG) { message }
        }
        override fun onCustomEventWithRaw(raw: String) = Log.d { "Stream custom event: $raw" }
        override fun onCustomDataWithCallId(callId: String, senderId: String, json: String) = events.onCustomData(callId, senderId, readCustom(json, callId))
        override fun onMessageWithCallId(callId: String, senderId: String, message: String) = events.onMessage(callId, senderId, readCustom(message, callId))
        override fun onRemoteLeftWithCallId(callId: String) = events.onRemoteLeft(callId)
        override fun onCallConnectionWithCallId(callId: String, state: String) = when (state) {
            "reconnecting" -> events.onCallReconnecting(callId)
            "connected" -> events.onCallReconnected(callId)
            else -> events.onCallFailed(callId, CallingError(CallingErrorCode.CONNECTION_LOST, "Audio connection lost."))
        }

        override fun onSpeakingWithCallId(callId: String, local: Boolean, speaking: Boolean) =
            events.onCallStats(callId, StreamStats.Speaking(local, speaking))
        override fun onNetworkQualityWithCallId(callId: String, quality: String) {
            val grade = when (quality) {
                "poor" -> NetworkQuality.POOR
                "good" -> NetworkQuality.GOOD
                "excellent" -> NetworkQuality.EXCELLENT
                else -> return
            }
            events.onCallStats(callId, StreamStats.Network(grade))
        }
        override fun onStatsWithCallId(callId: String, json: String) {
            // The numbers are for reading later: a report that can't be read is left out, and the call goes on.
            try {
                streamStatsOf(readCustom(json, callId)).forEach { events.onCallStats(callId, it) }
            } catch (e: Exception) {
                reportUnexpected("stats_not_read", mapOf("call_id" to callId), e) { "Stream's call numbers could not be read: callId=$callId, problem=$e" }
            }
        }

        override fun onTokenNeeded(answer: ((String?) -> Unit)?) {
            val reply = answer ?: return
            main.launch { reply(events.userToken()) }
        }
    }

    private fun readCustom(text: String?, callId: String): JsonObject = try {
        text?.let { Json.parseToJsonElement(it).jsonObject } ?: JsonObject(emptyMap())
    } catch (e: Exception) {
        reportUnexpected("unreadable_call_custom", mapOf("call_id" to callId, "custom" to text.toString()), e) { "Unreadable Stream call data: $text" }
        JsonObject(emptyMap())
    }

    private val notLoggedIn = CallingError(CallingErrorCode.PROVIDER_UNAVAILABLE, "Stream is not connected.")

    /** Runs one shim command and waits for its answer. */
    private suspend fun command(what: String, run: (LKStreamBridgeProtocol, (String?) -> Unit) -> Unit): CallingError? {
        val shim = bridge ?: return notLoggedIn
        val failure = suspendCancellableCoroutine<String?> { continuation ->
            run(shim) { error -> if (continuation.isActive) continuation.resume(error) }
        }
        return failure?.let { CallingError(CallingErrorCode.PROVIDER_FAILURE, "Stream could not $what: $it") }
    }

    /**
     * [ringMillis] is not sent: Stream's iOS SDK can't set it while creating the call. So the call type's ring
     * times in Stream must be longer than this SDK's ring and connect times together.
     */
    override suspend fun ring(call: StreamCallRef, peerId: String, custom: JsonObject, ringMillis: Long): CallingError? =
        command("ring the call") { shim, done -> shim.ringWithCallType(call.type, call.id, peerId, custom.toString(), done) }

    override suspend fun ringing(call: StreamCallRef): StreamRingAnswer {
        val shim = bridge ?: return StreamRingAnswer.Unknown
        return suspendCancellableCoroutine { continuation ->
            shim.ringingCallWithType(call.type, call.id) { callerId, custom, known ->
                val answer = when {
                    !known -> StreamRingAnswer.Unknown
                    callerId == null -> StreamRingAnswer.Over
                    else -> StreamRingAnswer.Ringing(StreamInvitation(call, callerId, readCustom(custom, call.id)))
                }
                if (continuation.isActive) continuation.resume(answer)
            }
        }
    }

    override suspend fun accept(call: StreamCallRef): CallingError? =
        command("accept the call") { shim, done -> shim.acceptWithCallType(call.type, call.id, done) }

    override suspend fun send(call: StreamCallRef, message: JsonObject): CallingError? =
        command("send a call message") { shim, done -> shim.sendWithCallType(call.type, call.id, message.toString(), done) }

    override suspend fun reject(call: StreamCallRef, reason: String): CallingError? =
        command("reject the call") { shim, done -> shim.rejectWithCallType(call.type, call.id, reason, done) }

    override suspend fun join(call: StreamCallRef, microphoneMuted: Boolean, route: AudioRoute): CallingError? =
        command("join the call") { shim, done -> shim.joinWithCallType(call.type, call.id, microphoneMuted, route == AudioRoute.SPEAKER, done) }

    override fun leave(call: StreamCallRef) {
        bridge?.leaveWithCallType(call.type, call.id)
    }

    override fun setMicrophoneMuted(muted: Boolean): CommandResult =
        if (bridge?.setMicrophoneMuted(muted) == true) CommandResult.Accepted else notJoined

    override fun setAudioRoute(route: AudioRoute): CommandResult =
        if (bridge?.setSpeaker(route == AudioRoute.SPEAKER) == true) CommandResult.Accepted else notJoined

    override fun setOnHold(onHold: Boolean, microphoneMuted: Boolean): CommandResult =
        if (bridge?.setOnHold(onHold, microphoneMuted) == true) CommandResult.Accepted else notJoined

    private val notJoined = CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "The call's audio has not joined."))

    override fun disconnect() {
        main.cancel()
        bridge?.disconnect()
        bridge = null
        listener = null
    }

    private companion object {
        /** The Objective-C name of the shim's Swift class. */
        const val SHIM_CLASS = "LKStreamBridgeImpl"
    }
}

/** The tag every line of Stream's own log carries. */
private const val STREAM_LOG_TAG = "Stream"
