package com.lokalapps.sdk.calling.stream.call

import android.content.Context
import android.content.pm.ApplicationInfo
import com.lokalapps.sdk.calling.AudioRoute
import com.lokalapps.sdk.calling.CallingError
import com.lokalapps.sdk.calling.CallingErrorCode
import com.lokalapps.sdk.calling.CommandResult
import com.lokalapps.sdk.calling.stream.common.*
import com.lokalapps.sdk.core.logging.Log
import io.getstream.video.android.core.logging.HttpLoggingLevel
import io.getstream.video.android.core.logging.LoggingLevel
import io.getstream.android.video.generated.models.CallAcceptedEvent
import io.getstream.android.video.generated.models.CallEndedEvent
import io.getstream.android.video.generated.models.CallRejectedEvent
import io.getstream.android.video.generated.models.CallSettingsRequest
import io.getstream.android.video.generated.models.RingSettingsRequest
import io.getstream.android.video.generated.models.CallRingEvent
import io.getstream.android.video.generated.models.CallSessionParticipantJoinedEvent
import io.getstream.android.video.generated.models.CallSessionParticipantLeftEvent
import io.getstream.android.video.generated.models.CustomVideoEvent
import io.getstream.android.video.generated.models.VideoEvent
import io.getstream.result.Error as StreamError
import io.getstream.result.Result
import io.getstream.video.android.core.Call
import io.getstream.video.android.core.ConnectionState
import io.getstream.video.android.core.EventSubscription
import io.getstream.video.android.core.StreamVideo
import io.getstream.video.android.core.RealtimeConnection
import io.getstream.video.android.core.StreamVideoBuilder
import io.getstream.video.android.core.events.CallEndedSfuEvent
import io.getstream.video.android.core.model.RejectReason
import io.getstream.video.android.core.notifications.NotificationConfig
import io.getstream.video.android.core.notifications.internal.service.CallServiceConfigRegistry
import io.getstream.video.android.core.socket.common.token.TokenProvider
import io.getstream.video.android.core.sounds.emptyRingingConfig
import io.getstream.video.android.core.sounds.toSounds
import io.getstream.video.android.model.User
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Stream's Android SDK as the handler sees it. One instance is one login.
 *
 * Stream's own call UI stays off: no foreground service, no Telecom, no sounds and no push. Core owns ringing and
 * its notifications, and the backend's push wakes the app.
 * Stream reports on its own threads; every event here is passed on from the main thread.
 */
internal class AndroidStreamTransport(private val context: Context) : StreamTransport {
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var client: StreamVideo? = null
    private var events: StreamTransportEvents? = null
    private var subscription: EventSubscription? = null
    private var userId = ""
    /** The call whose audio this phone joined or is joining. */
    private var joined: Call? = null
    /** Follows the joined call's own connection. */
    private var watch: Job? = null
    /** Follows the joined call's own "ended" from the audio server. */
    private var ended: EventSubscription? = null
    private val serviceConfigs = CallServiceConfigRegistry()
    /** Ends calls. It outlives a logout, so a call that is ending still leaves. */
    private val ending = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun connect(config: StreamConnectPayload, events: StreamTransportEvents) {
        this.events = events
        userId = config.userId
        // An app built for debugging gets Stream's detail, and its requests and answers whole.
        val detailed = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        StreamLogs.install(detailed)
        val stream = try {
            StreamVideoBuilder(
                context = context,
                apiKey = config.apiKey,
                user = User(id = config.userId),
                token = config.userToken,
                tokenProvider = object : TokenProvider {
                    // Stream wants an empty text, never an exception, when there is no token.
                    override suspend fun loadToken(): String = withContext(Dispatchers.Main.immediate) { events.userToken() }.orEmpty()
                },
                // The backend's push wakes the app: Stream registers no device and asks for no permission.
                notificationConfig = NotificationConfig(
                    requestPermissionOnAppLaunch = { false },
                    autoRegisterPushDevice = false,
                    requestPermissionOnDeviceRegistration = { false },
                ),
                callServiceConfigRegistry = serviceConfigs,
                sounds = emptyRingingConfig().toSounds(),
                // WebRTC's own log stays off: it is far too much.
                loggingLevel = LoggingLevel(StreamLogs.level(detailed), if (detailed) HttpLoggingLevel.BODY else HttpLoggingLevel.BASIC),
            ).build()
        } catch (e: Exception) {
            reportUnexpected("client_not_created", cause = e) { "Stream's client could not be created: $e" }
            events.onDisconnected(CallingError(CallingErrorCode.PROVIDER_FAILURE, "Stream's client could not be created: ${e.message}"))
            return
        }
        client = stream
        subscription = stream.subscribe { event -> main.launch { onEvent(event) } }
        main.launch {
            var wasConnected = false
            stream.state.connection.collect { state ->
                Log.d { "Stream connection: $state" }
                when (state) {
                    ConnectionState.Connected -> { wasConnected = true; events.onConnected() }
                    ConnectionState.Reconnecting -> events.onReconnecting()
                    // Stream reconnects by itself when the network returns. Before the first login, it means the login failed.
                    ConnectionState.Disconnected -> if (wasConnected) events.onReconnecting() else events.onDisconnected(notConnected(null))
                    is ConnectionState.Failed -> events.onDisconnected(failed(state.error))
                    ConnectionState.PreConnect, ConnectionState.Loading -> Unit
                }
            }
        }
    }

    /** A token Stream refuses is told apart by Stream's own error code, so the app knows to connect with fresh data. */
    private fun failed(error: StreamError): CallingError {
        val code = (error as? StreamError.NetworkError)?.serverErrorCode
        return if (code in STREAM_TOKEN_ERROR_CODES) streamTokenRefused(error.message, code?.toString()) else notConnected(error.message)
    }

    private fun notConnected(detail: String?) =
        CallingError(CallingErrorCode.PROVIDER_FAILURE, "Stream did not connect" + (detail?.let { ": $it" } ?: "."))

    private fun onEvent(event: VideoEvent) {
        val events = events ?: return
        when (event) {
            is CallRingEvent -> if (event.user.id != userId) {
                val ref = StreamCallRef(event.call.type, event.call.id)
                noStreamService(ref.type)
                watchRinging(ref)
                events.onRing(StreamInvitation(ref, event.user.id, readCustom(event.call.custom[CUSTOM_KEY], ref.id)))
            }
            is CallAcceptedEvent ->
                if (event.user.id != userId) events.onAccepted(event.call.id) else events.onAnsweredOnOtherDevice(event.call.id, accepted = true)
            is CallRejectedEvent -> when {
                // This user, on this device or another.
                event.user.id == userId -> events.onAnsweredOnOtherDevice(event.call.id, accepted = false)
                // The caller rejecting their own call is a ring withdrawn.
                event.user.id == event.call.createdBy.id -> events.onEnded(event.call.id, event.reason)
                else -> events.onRejected(event.call.id, event.reason)
            }
            is CustomVideoEvent -> if (event.user.id != userId) {
                // The whole event as Stream gave it, before anything is taken out of it.
                Log.d { "Stream custom event: $event" }
                val id = callId(event.callCid)
                // A phone's message is one text value. Anything else is passed on whole: the backend sends plain JSON.
                if (event.custom.containsKey(CUSTOM_KEY)) events.onMessage(id, event.user.id, readCustom(event.custom[CUSTOM_KEY], id))
                else events.onCustomData(id, event.user.id, JsonObject(event.custom.mapValues { json(it.value) }))
            }
            is CallEndedEvent -> events.onEnded(event.call.id)
            is CallSessionParticipantJoinedEvent -> if (event.participant.user.id != userId) events.onRemoteJoined(callId(event.callCid))
            // Nobody ended the call, so the other phone dropped: a phone that hangs up ends the call first.
            is CallSessionParticipantLeftEvent -> if (event.participant.user.id != userId) events.onRemoteLeft(callId(event.callCid))
            else -> Unit
        }
    }

    /** A call's ID from Stream's "type:id". */
    private fun callId(cid: String) = cid.substringAfter(':')

    /** Stream's custom data, which it gives as maps, lists and plain values, as JSON. */
    private fun json(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is Map<*, *> -> JsonObject(value.entries.associate { it.key.toString() to json(it.value) })
        is Iterable<*> -> JsonArray(value.map(::json))
        else -> JsonPrimitive(value.toString())
    }

    private fun readCustom(value: Any?, callId: String): JsonObject = try {
        (value as? String)?.let { Json.parseToJsonElement(it).jsonObject } ?: JsonObject(emptyMap())
    } catch (e: Exception) {
        reportUnexpected("unreadable_call_custom", mapOf("call_id" to callId, "custom" to value.toString()), e) { "Unreadable Stream call data: $value" }
        JsonObject(emptyMap())
    }

    /** Stream starts a foreground service and Telecom for a call type unless told not to, type by type. */
    private fun noStreamService(callType: String) = serviceConfigs.register(callType) {
        setRunCallServiceInForeground(false)
        enableTelecom(false)
    }

    /**
     * Fetches a ringing call, which makes Stream send this phone the call's custom events: the backend's messages.
     * A ring alone doesn't. It runs beside the ring, and a failure only leaves the phone without those messages.
     */
    private fun watchRinging(ref: StreamCallRef) {
        val stream = client?.call(ref.type, ref.id) ?: return
        main.launch { stream.get().onError { Log.i { "Stream did not watch the ringing call: callId=${ref.id}, error=$it" } } }
    }

    private fun call(ref: StreamCallRef): Call? {
        noStreamService(ref.type)
        return client?.call(ref.type, ref.id)
    }

    private val notLoggedIn = CallingError(CallingErrorCode.PROVIDER_UNAVAILABLE, "Stream is not connected.")

    private fun <T : Any> Result<T>.error(what: String): CallingError? = when (this) {
        is Result.Success -> null
        is Result.Failure -> CallingError(CallingErrorCode.PROVIDER_FAILURE, "Stream could not $what: ${value.message}")
    }

    override suspend fun ring(call: StreamCallRef, peerId: String, custom: JsonObject, ringMillis: Long): CallingError? {
        val stream = call(call) ?: return notLoggedIn
        // The custom data travels as one text value, which both platforms read the same way.
        val ringTime = ringMillis.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val settings = CallSettingsRequest(ring = RingSettingsRequest(autoCancelTimeoutMs = ringTime, incomingCallTimeoutMs = ringTime))
        return stream.create(memberIds = listOf(userId, peerId), custom = mapOf(CUSTOM_KEY to custom.toString()), settings = settings, ring = true, video = false)
            .error("ring the call")
    }

    override suspend fun ringing(call: StreamCallRef): StreamRingAnswer {
        val stream = call(call) ?: return StreamRingAnswer.Unknown
        val fetched = when (val result = stream.get()) {
            is Result.Success -> result.value.call
            is Result.Failure -> {
                Log.i { "Stream could not say whether the pushed call still rings: callId=${call.id}, error=${result.value.message}" }
                return StreamRingAnswer.Unknown
            }
        }
        val callerId = fetched.createdBy.id
        val ring = fetched.session
        // Over, withdrawn by the caller, or already answered or declined by this user on a device.
        val over = fetched.endedAt != null || callerId == userId ||
            (ring != null && (callerId in ring.rejectedBy || userId in ring.rejectedBy || userId in ring.acceptedBy))
        if (over) {
            // Not kept in Stream's list: nothing more happens to it here.
            stream.leave()
            return StreamRingAnswer.Over
        }
        noStreamService(call.type)
        return StreamRingAnswer.Ringing(StreamInvitation(call, callerId, readCustom(fetched.custom[CUSTOM_KEY], call.id)))
    }

    override suspend fun accept(call: StreamCallRef): CallingError? {
        val stream = call(call) ?: return notLoggedIn
        return stream.accept().error("accept the call")
    }

    override suspend fun reject(call: StreamCallRef, reason: String): CallingError? {
        val stream = call(call) ?: return notLoggedIn
        val why = when (reason) {
            StreamRejectReason.BUSY -> RejectReason.Busy
            StreamRejectReason.CANCEL -> RejectReason.Cancel
            StreamRejectReason.DECLINE -> RejectReason.Decline
            else -> RejectReason.Custom(reason)
        }
        // Left whatever Stream answers, as Stream's own call screen does. Stream usually leaves a rejected call by
        // itself, once it hears of the reject. A reject that fails is never heard of, and the call would stay in
        // Stream's list, watched again after every reconnect.
        return try { stream.reject(why).error("reject the call") } finally { if (joined?.cid != stream.cid) stream.leave() }
    }

    override suspend fun send(call: StreamCallRef, message: JsonObject): CallingError? {
        val stream = call(call) ?: return notLoggedIn
        // One text value, as the call's custom data: both platforms read it the same way.
        return stream.sendCustomEvent(mapOf(CUSTOM_KEY to message.toString())).error("send a call message")
    }

    override suspend fun join(call: StreamCallRef, microphoneMuted: Boolean, route: AudioRoute): CallingError? {
        val stream = call(call) ?: return notLoggedIn
        joined = stream
        // The audio server says "ended" too, and usually first. It doesn't name the call, so each call is asked itself.
        ended?.dispose()
        ended = stream.subscribeFor(CallEndedSfuEvent::class.java) { main.launch { events?.onEnded(stream.id) } }
        stream.camera.setEnabled(false)
        stream.microphone.setEnabled(!microphoneMuted)
        // Stream joins an accepted outgoing call by itself. A second join returns the same session.
        val started = TimeSource.Monotonic.markNow()
        val result = stream.join()
        if (result is Result.Failure) {
            // Stream's own text rarely says why. Its ring state and ring time do: Stream leaves a call by itself
            // when its ring time runs out, even in the middle of a join.
            val ringTime = stream.state.settings.value?.ring?.autoCancelTimeoutMs
            return CallingError(
                CallingErrorCode.PROVIDER_FAILURE,
                "Stream could not join the call: ${result.value.message}. The join ran for ${started.elapsedNow().inWholeMilliseconds} ms. " +
                    "Stream's ring state: ${stream.state.ringingState.value}. Stream's ring time for this call: ${ringTime ?: "unknown"} ms.",
            )
        }
        stream.speaker.setSpeakerPhone(route == AudioRoute.SPEAKER)
        // The other phone may have joined first, before this one was listening.
        if (stream.state.remoteParticipants.value.isNotEmpty()) events?.onRemoteJoined(call.id)
        watch(stream)
        return null
    }

    /** Reports the joined call's drops. Stream gets a dropped call back by itself, and gives up after a while. */
    private fun watch(stream: Call) {
        watch?.cancel()
        watch = main.launch {
            var dropped = false
            stream.state.connection.collectLatest { state ->
                if (joined?.cid != stream.cid) return@collectLatest
                when (state) {
                    RealtimeConnection.Reconnecting, RealtimeConnection.Migrating -> if (!dropped) {
                        // Stream also says "reconnecting" for a moment when the other phone ends the call.
                        delay(DROP_SETTLE_MILLIS)
                        if (joined?.cid == stream.cid) { dropped = true; events?.onCallReconnecting(stream.id) }
                    }
                    RealtimeConnection.Connected, is RealtimeConnection.Joined -> if (dropped) { dropped = false; events?.onCallReconnected(stream.id) }
                    is RealtimeConnection.Failed, RealtimeConnection.ReconnectingFailed, RealtimeConnection.Disconnected -> {
                        // A call that the other phone ended disconnects too, and that event may still be on its way.
                        delay(ENDED_EVENT_WAIT_MILLIS)
                        if (joined?.cid == stream.cid) events?.onCallFailed(stream.id, CallingError(CallingErrorCode.CONNECTION_LOST, "Audio connection lost."))
                    }
                    RealtimeConnection.PreJoin, RealtimeConnection.InProgress -> Unit
                }
            }
        }
    }

    override fun leave(call: StreamCallRef) {
        val stream = client?.call(call.type, call.id) ?: return
        if (joined?.cid == stream.cid) { joined = null; watch?.cancel(); ended?.dispose(); ended = null }
        // Ending comes first, so the other phone hears "ended" before "left". The microphone closes at once.
        stream.microphone.setEnabled(false)
        ending.launch {
            try { withTimeoutOrNull(END_CALL_WAIT_MILLIS) { stream.end() } } finally { stream.leave() }
        }
    }

    override fun setMicrophoneMuted(muted: Boolean): CommandResult {
        val stream = joined ?: return notJoined
        stream.microphone.setEnabled(!muted)
        return CommandResult.Accepted
    }

    override fun setAudioRoute(route: AudioRoute): CommandResult {
        val stream = joined ?: return notJoined
        stream.speaker.setSpeakerPhone(route == AudioRoute.SPEAKER)
        return CommandResult.Accepted
    }

    /** Stream's "microphone off" stops sending and keeps recording, and nothing public stops the recording. */
    override val recordsWhileOnHold = true

    override fun setOnHold(onHold: Boolean, microphoneMuted: Boolean): CommandResult {
        val stream = joined ?: return notJoined
        stream.setIncomingAudioEnabled(!onHold)
        stream.microphone.setEnabled(!onHold && !microphoneMuted)
        return CommandResult.Accepted
    }

    private val notJoined = CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "The call's audio has not joined."))

    override fun disconnect() {
        subscription?.dispose()
        ended?.dispose()
        ended = null
        subscription = null
        main.cancel()
        joined?.leave()
        joined = null
        events = null
        val stream = client ?: return
        client = null
        stream.logOut()
        StreamVideo.removeClient()
    }

    private companion object {
        /** The key of the call's custom data that holds this SDK's data, as JSON text. */
        const val CUSTOM_KEY = "lokal"
        /** How long leaving waits for Stream to end the call for the other phone. */
        const val END_CALL_WAIT_MILLIS = 1_500L
        const val ENDED_EVENT_WAIT_MILLIS = 500L
        const val DROP_SETTLE_MILLIS = 300L
    }
}
