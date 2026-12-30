package com.lokalapps.sdk.calling.stream.call

import android.content.Context
import android.content.pm.ApplicationInfo
import com.lokalapps.sdk.calling.watchingCallStats
import com.lokalapps.sdk.calling.AudioDevice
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
import com.lokalapps.sdk.calling.NetworkQuality
import io.getstream.video.android.core.Call
import io.getstream.video.android.core.audio.StreamAudioDevice
import io.getstream.video.android.core.CallStatsReport
import io.getstream.video.android.core.internal.InternalStreamVideoApi
import kotlinx.coroutines.CancellationException
import io.getstream.video.android.core.call.stats.model.RtcStatsReport
import io.getstream.video.android.core.model.NetworkQuality as StreamNetworkQuality
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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
@OptIn(ExperimentalCoroutinesApi::class)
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
    /** Follows the joined call's speaking, network grade and WebRTC numbers, for the call's summary. */
    private var stats: Job? = null
    /** Follows where the joined call's sound can play, and where it plays. */
    private var devices: Job? = null
    private var sound: Job? = null
    /** Whether the joined call's microphone is on. A muted phone sends no sound, and none is waited for. */
    private val microphoneOn = MutableStateFlow(true)
    /** Follows the joined call's own "ended" from the audio server. */
    private var ended: EventSubscription? = null
    private val serviceConfigs = CallServiceConfigRegistry()
    /** Ends calls. It outlives a logout, so a call that is ending still leaves. */
    private val ending = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** The calls a logout closes itself, before it logs out. */
    private val leaving = LeftCalls<Call>(now = TimeSource.Monotonic.markNow().let { born -> { born.elapsedNow().inWholeMilliseconds } })

    /** Joining takes Stream's Android SDK about three seconds, most of it before the microphone starts. */
    override val joinsWhileRinging = true
    override val saysWhenSoundFlows = true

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
        // A join made while the call rang watched its sound with the microphone off. This join watches anew.
        sound?.cancel()
        stream.microphone.setEnabled(!microphoneMuted)
        microphoneOn.value = !microphoneMuted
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
        routeAtJoin(stream, route)
        // The other phone may have joined first, before this one was listening.
        if (stream.state.remoteParticipants.value.isNotEmpty()) events?.onRemoteJoined(call.id)
        // A join that ends after its call was left must not take the next call's watchers.
        if (joined?.cid == stream.cid) { watch(stream); watchStats(stream); watchDevices(stream); watchSound(stream) }
        return null
    }

    /**
     * Plays the call on [route] as it joins. With a headset connected the sound stays on the headset, and Stream
     * keeps a phone device to go back to when the headset leaves. It takes that device from its call type, which
     * may name the speaker, so a call that asked for the earpiece would go to the speaker. Picking the earpiece
     * makes it that device, and the headset is picked again right after.
     */
    private fun routeAtJoin(stream: Call, route: AudioRoute) {
        if (route == AudioRoute.SPEAKER) return stream.speaker.setSpeakerPhone(true)
        val listed = stream.speaker.devices.value
        val headset = listed.firstOrNull { it is StreamAudioDevice.BluetoothHeadset } ?: listed.firstOrNull { it is StreamAudioDevice.WiredHeadset }
        val earpiece = listed.firstOrNull { it is StreamAudioDevice.Earpiece }
        if (headset == null || earpiece == null) return stream.speaker.setSpeakerPhone(false)
        stream.speaker.setSpeakerPhone(false, earpiece)
        stream.microphone.select(headset)
    }

    /**
     * Says once when the call's sound flows both ways. Stream marks a participant's audio when its track reaches
     * the audio server, which is when the microphone has started. Joining alone comes a second or two earlier.
     */
    private fun watchSound(stream: Call) {
        sound?.cancel()
        sound = main.launch {
            val mine = stream.state.me.flatMapLatest { it?.audioEnabled ?: flowOf(false) }
            val theirs = stream.state.remoteParticipants
                .flatMapLatest { all -> if (all.isEmpty()) flowOf(false) else combine(all.map { it.audioEnabled }) { sent -> sent.any { it } } }
            combine(mine, theirs, microphoneOn) { sending, receiving, on -> (sending || !on) && receiving }.first { it }
            if (joined?.cid == stream.cid) events?.onSoundFlowing(stream.id)
        }
    }

    /**
     * Passes on Stream's list of audio devices and the one it plays on. Stream keeps both, and moves the sound by
     * itself when a headset connects or leaves. A change counts once it lasts a moment: as a call joins, Stream
     * turns on the route its call type names before the route asked for here.
     */
    @OptIn(FlowPreview::class)
    private fun watchDevices(stream: Call) {
        devices?.cancel()
        devices = main.launch {
            combine(stream.speaker.devices, stream.speaker.selectedDevice) { all, selected -> all.map { it.device() } to selected?.route() }
                .distinctUntilChanged()
                .debounce(AUDIO_DEVICES_SETTLE_MILLIS)
                // Stream lists nothing until its audio routing has started.
                .collect { (all, selected) -> if (all.isNotEmpty() && joined?.cid == stream.cid) events?.onAudioDevices(stream.id, all, selected) }
        }
    }

    private fun StreamAudioDevice.route() = when (this) {
        is StreamAudioDevice.Earpiece -> AudioRoute.EARPIECE
        is StreamAudioDevice.Speakerphone -> AudioRoute.SPEAKER
        is StreamAudioDevice.WiredHeadset -> AudioRoute.WIRED_HEADSET
        is StreamAudioDevice.BluetoothHeadset -> AudioRoute.BLUETOOTH
    }

    /** With no name: Stream's own is the kind of device, as "Bluetooth", not the device's name. */
    private fun StreamAudioDevice.device() = AudioDevice(route())

    /** Runs one watcher of the call's numbers. A fault ends that watcher alone, never the call, and is reported. */
    private fun CoroutineScope.watching(part: String, stream: Call, block: suspend () -> Unit) = watchingCallStats("stream", part, stream.id, block = block)

    /** Passes on what Stream knows about the joined call's sound. Stream collects all of it anyway. */
    private fun watchStats(stream: Call) {
        stats?.cancel()
        stats = main.launch {
            fun report(value: StreamStats) { if (joined?.cid == stream.cid) events?.onCallStats(stream.id, value) }
            // Stream's server says who speaks.
            watching("speaking", stream) { stream.state.me.flatMapLatest { it?.speaking ?: flowOf(false) }.collect { report(StreamStats.Speaking(local = true, speaking = it)) } }
            watching("other_speaking", stream) {
                // Any of them: a phone that rejoined is listed twice for a while, and only its new entry speaks.
                stream.state.remoteParticipants
                    .flatMapLatest { all -> if (all.isEmpty()) flowOf(false) else combine(all.map { it.speaking }) { flags -> flags.any { it } } }
                    .distinctUntilChanged()
                    .collect { report(StreamStats.Speaking(local = false, speaking = it)) }
            }
            watching("network", stream) {
                stream.state.me.flatMapLatest { it?.networkQuality ?: emptyFlow() }.collect { grade ->
                    val quality = when (grade) {
                        is StreamNetworkQuality.Poor -> NetworkQuality.POOR
                        is StreamNetworkQuality.Good -> NetworkQuality.GOOD
                        is StreamNetworkQuality.Excellent -> NetworkQuality.EXCELLENT
                        else -> null
                    }
                    quality?.let { report(StreamStats.Network(it)) }
                }
            }
            watching("server", stream) { stream.state.stats.local.collect { report(StreamStats.Server(it?.sfu, stream.sessionId)) } }
            watching("session", stream) { stream.state.session.collect { session -> session?.id?.let { report(StreamStats.Session(it)) } } }
            watching("participants", stream) { stream.state.participants.collect { report(StreamStats.Participants(it.size)) } }
            launch { watchReports(stream, ::report) }
        }
    }

    /**
     * Passes on WebRTC's numbers, every few seconds, at an interval Stream's server sets. Stream marks its report
     * as internal, so it may change it in any version. A report that can't be read, as when the app brings another
     * version of Stream, ends this and nothing else: the call goes on, and its summary has no network numbers.
     */
    @OptIn(InternalStreamVideoApi::class)
    private suspend fun watchReports(stream: Call, report: (StreamStats) -> Unit) {
        try {
            stream.statsReport.collect { latest ->
                if (latest == null) return@collect
                // With each report: Stream's ID for this phone changes when it rejoins, and nothing else says so.
                report(StreamStats.Server(latest.local?.sfu, stream.sessionId))
                report(sample(latest))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            reportUnexpected("stats_not_read", mapOf("call_id" to stream.id), e) { "Stream's call numbers could not be read: callId=${stream.id}, problem=$e" }
        }
    }

    /**
     * The sound's numbers from WebRTC's own report, which Stream keeps whole. Stream's typed copy of it drops a
     * value whose type it didn't expect, and its ready-made figures are for video.
     */
    @OptIn(InternalStreamVideoApi::class)
    private fun sample(report: CallStatsReport): StreamStats.Sample {
        val sent = audio(report.publisher, "outbound-rtp")
        // What Stream's server says it got of this phone's sound.
        val heard = audio(report.publisher, "remote-inbound-rtp")
        val got = audio(report.subscriber, "inbound-rtp")
        val entries = report.publisher?.origin?.statsMap
        // The path in use is the one the transport names. An older nominated path can stay in the report after the
        // network changed, so "nominated" is only for a report with no such name.
        val selected = entries?.values?.firstNotNullOfOrNull { entry -> (entry.members["selectedCandidatePairId"] as? String)?.takeIf { entry.type == "transport" } }
        val path = (selected?.let { entries[it] } ?: entries?.values?.firstOrNull { it.type == "candidate-pair" && it.members["nominated"] == true })?.members
        // This phone's end of that path: through a relay or not, and over which kind of network.
        val local = (path?.get("localCandidateId") as? String)?.let { entries?.get(it)?.members }
        return StreamStats.Sample(
            bytesSent = sent.long("bytesSent"), bytesReceived = got.long("bytesReceived"),
            packetsLost = got.long("packetsLost"), packetsReceived = got.long("packetsReceived"),
            uplinkLossFraction = heard.double("fractionLost"),
            roundTripSeconds = heard.double("roundTripTime") ?: path.double("currentRoundTripTime"),
            jitterSeconds = got.double("jitter"),
            sendStream = sent?.get("ssrc")?.toString(), receiveStream = got?.get("ssrc")?.toString(),
            concealedSamples = got.long("concealedSamples"), samplesReceived = got.long("totalSamplesReceived"),
            concealmentEvents = got.long("concealmentEvents"),
            jitterBufferSeconds = got.double("jitterBufferDelay"), jitterBufferEmitted = got.long("jitterBufferEmittedCount"),
            relayed = (local?.get("candidateType") as? String)?.let { it == "relay" },
            relayProtocol = (local?.get("relayProtocol") as? String)?.takeIf { it.isNotEmpty() },
            networkType = (local?.get("networkType") as? String)?.takeIf { it.isNotEmpty() },
        )
    }

    /** The members of the report's entry of this [type] for sound. */
    @OptIn(InternalStreamVideoApi::class)
    private fun audio(report: RtcStatsReport?, type: String): Map<String, Any>? =
        report?.origin?.statsMap?.values?.filter { it.type == type && (it.members["kind"] ?: it.members["mediaType"]) == "audio" }
            // A phone that rejoined leaves its old entry behind for a while. The busier one is the live one.
            ?.maxByOrNull { it.members.long("packetsReceived") ?: it.members.long("packetsSent") ?: 0 }?.members

    private fun Map<String, Any>?.long(key: String): Long? = (this?.get(key) as? Number)?.toLong()
    private fun Map<String, Any>?.double(key: String): Double? = (this?.get(key) as? Number)?.toDouble()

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
        if (joined?.cid == stream.cid) { joined = null; watch?.cancel(); stats?.cancel(); devices?.cancel(); sound?.cancel(); ended?.dispose(); ended = null }
        // Ending comes first, so the other phone hears "ended" before "left". The microphone closes at once.
        stream.microphone.setEnabled(false)
        leaving.ending(stream)
        ending.launch {
            try { withTimeoutOrNull(END_CALL_WAIT_MILLIS) { stream.end() } } finally {
                // A logout meanwhile left and closed the call already.
                if (leaving.leaveNow(stream)) stream.leave()
            }
        }
    }

    override fun setMicrophoneMuted(muted: Boolean): CommandResult {
        val stream = joined ?: return notJoined
        stream.microphone.setEnabled(!muted)
        microphoneOn.value = !muted
        return CommandResult.Accepted
    }

    override fun setAudioRoute(route: AudioRoute): CommandResult {
        val stream = joined ?: return notJoined
        if (route == AudioRoute.SPEAKER) {
            stream.speaker.setSpeakerPhone(true)
            return CommandResult.Accepted
        }
        val listed = stream.speaker.devices.value
        val device = listed.firstOrNull { it.route() == route }
        // Before Stream has listed its devices, only the earpiece can be asked for, and Stream picks what stands for it.
        if (device == null && (listed.isNotEmpty() || route != AudioRoute.EARPIECE)) {
            return CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "$route isn't connected."))
        }
        // Named, or Stream would pick a connected headset over the earpiece.
        stream.speaker.setSpeakerPhone(false, device)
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
        // Before the logout, not after it: see [leaving]. Ending the call for the other phone goes on by itself.
        joined?.let { leaving.ending(it) }
        joined = null
        leaving.takeAll().forEach { (call, left) ->
            if (!left) call.leave()
            // Stream's own closing, which the logout would cancel. Closing twice does nothing.
            try { call.cleanup() } catch (e: Exception) { reportUnexpected("call_not_closed", mapOf("call_id" to call.id), e) { "Stream's call could not be closed: callId=${call.id}, problem=$e" } }
        }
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
        const val AUDIO_DEVICES_SETTLE_MILLIS = 300L
    }
}
