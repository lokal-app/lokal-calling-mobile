package com.lokalapps.sdk.calling.stream.call

import com.lokalapps.sdk.calling.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** One report from Stream about how the joined call is going. */
internal sealed interface StreamStats {
    /** This phone's user ([local]) or the other person started or stopped speaking, as Stream's server heard it. */
    data class Speaking(val local: Boolean, val speaking: Boolean) : StreamStats
    /** Stream's grade for this phone's network. */
    data class Network(val quality: NetworkQuality) : StreamStats
    /** The audio server the call runs on, and Stream's own ID for this phone's part in the call. */
    data class Server(val sfu: String?, val sessionId: String?) : StreamStats
    /** Stream's own ID for the call's session, which its dashboard and its reports know the call by. */
    data class Session(val callSessionId: String) : StreamStats
    /** How many people are in the call now, this phone's user included. */
    data class Participants(val count: Int) : StreamStats
    /**
     * WebRTC's numbers for the call's sound, as Stream reads them every few seconds. The first four are totals so
     * far, which start again when Stream rebuilds the connection: [sendStream] and [receiveStream] are WebRTC's
     * IDs for the sound sent and received, which change then. [uplinkLossFraction] is what the server lost of this
     * phone's sound since its last report, from 0 to 1. A value is null when WebRTC didn't give it.
     */
    data class Sample(
        val bytesSent: Long? = null, val bytesReceived: Long? = null, val packetsLost: Long? = null, val packetsReceived: Long? = null,
        val uplinkLossFraction: Double? = null, val roundTripSeconds: Double? = null, val jitterSeconds: Double? = null,
        val sendStream: String? = null, val receiveStream: String? = null,
        /** Totals so far of the sound received: the samples WebRTC made up for lost ones, all samples, and how many times it did so. */
        val concealedSamples: Long? = null, val samplesReceived: Long? = null, val concealmentEvents: Long? = null,
        /** The delay WebRTC added to smooth the sound, in all, and the samples it was added to. */
        val jitterBufferSeconds: Double? = null, val jitterBufferEmitted: Long? = null,
        /** Whether this phone's sound goes through a relay (TURN), the relay's protocol, and the phone's kind of network. */
        val relayed: Boolean? = null, val relayProtocol: String? = null, val networkType: String? = null,
    ) : StreamStats
}

/** Byte totals last given longer ago than this, when the call ends, miss enough of it to say so. */
private const val STALE_BYTES_MILLIS = 3_000L

/** A finished call's numbers: the ones every provider gives, and Stream's own. */
internal class StreamCallStats(val quality: CallQuality, val providerStats: JsonObject?)

/**
 * Adds up one call's [StreamStats]. Times are the handler's elapsed clock, in milliseconds. Not thread-safe: the
 * handler owns it. A fault in here never reaches the call: [guard] reports it, and the call's summary then has no
 * numbers.
 */
internal class StreamStatsCollector(private val guard: CallStatsGuard = CallStatsGuard("stream")) {
    private var seen = false
    /** When this phone's audio joined. */
    private var startedAt: Long? = null
    private var samples = 0
    /** The reports that gave a count of the bytes received. */
    private var receiveReports = 0
    private val localTalk = Span(); private val remoteTalk = Span()
    /** What Stream's server last said of this phone's user. */
    private var localSpeaking = false
    /** This phone sends no sound now: muted or on hold. */
    private var silenced = false
    /** This phone plays no sound now: on hold. */
    private var held = false
    private var remoteSpeaking = false
    /** Whether Stream said anything yet about who speaks. */
    private var speakingKnown = false
    private var worst: NetworkQuality? = null
    private var gradeNow: NetworkQuality? = null
    private var latestDownlink: Double? = null
    private val sent = Total(); private val received = Total()
    private var lostBefore = 0L
    private var receivedBefore = 0L
    private var receiveStream: String? = null
    private var lostInAll = 0L
    private var receivedInAll = 0L
    private var worstDownlink: Double? = null
    private val uplink = Values(); private val roundTrip = Values(); private val jitter = Values()
    private var sfu: String? = null
    /** Every audio server this phone used, in order. */
    private val sfus = LinkedHashSet<String>()
    private var sessionId: String? = null
    private var callSessionId: String? = null
    private var maxParticipants: Int? = null
    private val concealed = Total(); private val samplesGot = Total(); private val concealments = Total()
    private var jitterBufferMillis: Double? = null
    private var relayed: Boolean? = null
    private var relayProtocol: String? = null
    private var networkType: String? = null

    /** This phone's audio joined at [now]: bitrates are averaged from here. */
    fun start(now: Long) { if (startedAt == null) startedAt = now }

    fun add(stats: StreamStats, now: Long) { guard.run("add") { addNow(stats, now) } }

    private fun addNow(stats: StreamStats, now: Long) {
        seen = true
        when (stats) {
            is StreamStats.Speaking -> {
                speakingKnown = true
                if (stats.local) { localSpeaking = stats.speaking; localTalk.set(localSpeaking && !silenced, now) }
                else { remoteSpeaking = stats.speaking; remoteTalk.set(remoteSpeaking && !held, now) }
            }
            is StreamStats.Network -> { gradeNow = stats.quality; worst = listOfNotNull(worst, stats.quality).minByOrNull { it.ordinal } }
            is StreamStats.Server -> { stats.sfu?.takeIf { it.isNotEmpty() }?.let { sfu = it; sfus += it }; stats.sessionId?.takeIf { it.isNotEmpty() }?.let { sessionId = it } }
            is StreamStats.Session -> stats.callSessionId.takeIf { it.isNotEmpty() }?.let { callSessionId = it }
            is StreamStats.Participants -> maxParticipants = maxOf(maxParticipants ?: 0, stats.count)
            is StreamStats.Sample -> sample(stats, now)
        }
    }

    /**
     * This phone stopped sending sound ([on]), muted or on hold, or sends it again. While it doesn't, its user's
     * speech, its sending loss and its round trip don't count.
     */
    fun silence(on: Boolean, now: Long) {
        guard.run("silence") { silenced = on; localTalk.set(localSpeaking && !silenced, now) }
    }

    /** This phone went on hold ([on]) or came back. On hold it doesn't hear the other person, so their speech doesn't count. */
    fun hold(on: Boolean, now: Long) {
        guard.run("hold") { held = on; remoteTalk.set(remoteSpeaking && !held, now) }
    }

    private fun sample(stats: StreamStats.Sample, now: Long) {
        samples++
        if (stats.bytesReceived != null) receiveReports++
        stats.bytesSent?.let { sent.set(it, stats.sendStream, now) }; stats.bytesReceived?.let { received.set(it, stats.receiveStream, now) }
        val got = stats.packetsReceived
        if (got != null) {
            // Another stream, or fewer than before: Stream rebuilt the connection, and WebRTC counts afresh.
            if (stats.receiveStream != receiveStream || got < receivedBefore) { receivedBefore = 0; lostBefore = 0 }
            receiveStream = stats.receiveStream
            // WebRTC's lost count can step back a little, when a late packet turns up.
            val lostNow = stats.packetsLost ?: lostBefore
            val lost = (lostNow - lostBefore).coerceAtLeast(0)
            val arrived = got - receivedBefore
            lostInAll += lost; receivedInAll += arrived
            if (lost + arrived > 0) (lost * 100.0 / (lost + arrived)).let { latestDownlink = it; worstDownlink = maxOf(worstDownlink ?: it, it) }
            // The highest count stays what to compare with, so a count that steps back and rises again adds nothing twice.
            receivedBefore = got; lostBefore = maxOf(lostBefore, lostNow)
        }
        // Both come from the server's report on this phone's sound, and its last one stays in place while nothing is sent.
        if (!silenced) {
            stats.uplinkLossFraction?.let { uplink.add(it * 100) }
            stats.roundTripSeconds?.let { roundTrip.add(it * 1000) }
        }
        stats.jitterSeconds?.let { jitter.add(it * 1000) }
        stats.concealedSamples?.let { concealed.set(it, stats.receiveStream, now) }
        stats.samplesReceived?.let { samplesGot.set(it, stats.receiveStream, now) }
        stats.concealmentEvents?.let { concealments.set(it, stats.receiveStream, now) }
        val emitted = stats.jitterBufferEmitted
        if (emitted != null && emitted > 0) stats.jitterBufferSeconds?.let { jitterBufferMillis = it * 1000 / emitted }
        // Relayed once is relayed: the call's path can change.
        stats.relayed?.let { relayed = relayed == true || it }
        stats.relayProtocol?.let { relayProtocol = it }
        stats.networkType?.let { networkType = it }
    }

    /** The call's numbers as of [now]. Null when Stream reported nothing. */
    fun finish(now: Long): StreamCallStats? = guard.run("finish") {
        if (!seen) return@run null
        localTalk.set(false, now); remoteTalk.set(false, now)
        StreamCallStats(quality(now, live = false), providerStats())
    }

    /** The call's numbers so far, with any speech still going on counted up to [now]. Null when Stream reported nothing yet. */
    fun snapshot(now: Long): CallQuality? = guard.run("snapshot") { if (seen) quality(now, live = true) else null }

    /** Stream's own numbers so far. Null when Stream reported nothing yet. */
    fun liveProviderStats(): JsonObject? = guard.run("live stats") { if (seen) providerStats() else null }

    /** [live]: the call is in progress, so who is speaking now is worth saying. */
    private fun quality(now: Long, live: Boolean): CallQuality {
        // Each total is averaged up to the report that last gave it: a report can come without one.
        fun kbps(total: Total): Double? {
            val from = startedAt ?: return null; val at = total.at ?: return null
            val seconds = ((at - from) / 1000.0).takeIf { it >= 1 } ?: return null
            return total.total?.let { it * 8 / 1000.0 / seconds }
        }
        val downlink = worstDownlink?.let { CallMeasure(lostInAll * 100.0 / (lostInAll + receivedInAll), it, latestDownlink ?: it) }
        return CallQuality(
            localTalkMillis = localTalk.millisAt(now), remoteTalkMillis = remoteTalk.millisAt(now),
            // Only sound that arrived here is a yes: the server hearing the other person doesn't say it reached
            // this phone. A no needs a later report that still says nothing came: Stream's first report is taken
            // as the audio joins, before any sound.
            remoteAudioReceived = when {
                (received.total ?: 0) > 0 -> true
                receiveReports >= 2 -> false
                else -> null
            },
            uplinkLossPercent = uplink.measure(), downlinkLossPercent = downlink, roundTripMillis = roundTrip.measure(),
            sendKbps = kbps(sent), receiveKbps = kbps(received),
            bytesSent = sent.total, bytesReceived = received.total, worstNetworkQuality = worst,
            networkQuality = gradeNow,
            localSpeaking = (localSpeaking && !silenced).takeIf { live && speakingKnown },
            remoteSpeaking = (remoteSpeaking && !held).takeIf { live && speakingKnown },
            // Stream's server says who speaks, and passes sound on with the sender's lost packets missing.
            notes = setOfNotNull(
                CallQualityNote.SPEECH_BY_SERVER, CallQualityNote.RECEIVE_LOSS_INCLUDES_SENDER,
                // Stream on Android reports about every ten seconds, so a call can end well after its last report.
                CallQualityNote.BYTES_UP_TO_LAST_REPORT.takeIf { !live && listOfNotNull(sent.at, received.at).any { now - it > STALE_BYTES_MILLIS } },
            ),
        )
    }

    /** Stream's own numbers. The Stream guide lists these keys. */
    private fun providerStats(): JsonObject? = buildJsonObject {
        sessionId?.let { put("session_id", it) }
        callSessionId?.let { put("call_session_id", it) }
        sfu?.let { put("sfu", it) }
        if (sfus.isNotEmpty()) { putJsonArray("sfus") { sfus.forEach { add(it) } }; put("sfu_count", sfus.size) }
        maxParticipants?.let { put("max_participants", it) }
        relayed?.let { put("relayed", it) }
        relayProtocol?.let { put("relay_protocol", it) }
        networkType?.let { put("network_type", it) }
        samplesGot.total?.takeIf { it > 0 }?.let { all -> concealed.total?.let { put("concealed_audio_percent", it * 100.0 / all) } }
        concealments.total?.let { put("concealment_events", it) }
        jitterBufferMillis?.let { put("jitter_buffer_millis", it) }
        jitter.average()?.let { put("jitter_millis", it) }
        jitter.highest?.let { put("jitter_millis_worst", it) }
        if (samples > 0) put("stats_reports", samples)
    }.takeIf { it.isNotEmpty() }

    /** Time spent in a state that comes and goes. */
    private class Span {
        var millis = 0L
            private set
        private var since: Long? = null
        /** With the time since it last came on, when it is on. */
        fun millisAt(now: Long) = millis + (since?.let { (now - it).coerceAtLeast(0) } ?: 0)
        fun set(on: Boolean, now: Long) {
            val from = since
            if (on && from == null) since = now
            if (!on && from != null) { millis += (now - from).coerceAtLeast(0); since = null }
        }
    }

    /** A total that WebRTC starts again when the connection is rebuilt. */
    private class Total {
        private var last: Long? = null
        private var before = 0L
        private var stream: String? = null
        val total: Long? get() = last?.let { before + it }
        /** When the count was last given. */
        var at: Long? = null
            private set
        /** [id] is WebRTC's ID for what is counted. Another ID, or a lower count, is a fresh count. */
        fun set(value: Long, id: String?, now: Long) {
            last?.let { if (id != stream || value < it) before += it }
            last = value; stream = id; at = now
        }
    }

    /** A value reported many times: its average and its highest. */
    private class Values {
        private var sum = 0.0
        private var count = 0
        var highest: Double? = null
            private set
        private var last: Double? = null
        fun add(value: Double) { sum += value; count++; last = value; highest = maxOf(highest ?: value, value) }
        fun average(): Double? = if (count == 0) null else sum / count
        fun measure(): CallMeasure? = average()?.let { CallMeasure(it, highest ?: it, last ?: it) }
    }
}

/**
 * One stats report from the iOS shim, which sends it as JSON: the server's facts, then the sample when WebRTC
 * gave any number.
 */
internal fun streamStatsOf(report: JsonObject): List<StreamStats> {
    fun text(key: String) = (report[key] as? JsonPrimitive)?.contentOrNull
    fun long(key: String) = (report[key] as? JsonPrimitive)?.doubleOrNull?.toLong()
    fun double(key: String) = (report[key] as? JsonPrimitive)?.doubleOrNull
    val sample = StreamStats.Sample(
        bytesSent = long("bytes_sent"), bytesReceived = long("bytes_received"),
        packetsLost = long("packets_lost"), packetsReceived = long("packets_received"),
        uplinkLossFraction = double("uplink_loss_fraction"), roundTripSeconds = double("round_trip_seconds"),
        jitterSeconds = double("jitter_seconds"), sendStream = text("send_stream"), receiveStream = text("receive_stream"),
        concealedSamples = long("concealed_samples"), samplesReceived = long("samples_received"), concealmentEvents = long("concealment_events"),
        jitterBufferSeconds = double("jitter_buffer_seconds"), jitterBufferEmitted = long("jitter_buffer_emitted"),
        relayed = (report["relayed"] as? JsonPrimitive)?.booleanOrNull, relayProtocol = text("relay_protocol"), networkType = text("network_type"),
    )
    return listOfNotNull(
        text("call_session_id")?.let { StreamStats.Session(it) },
        long("participants")?.let { StreamStats.Participants(it.toInt()) },
        StreamStats.Server(text("sfu"), text("session_id")),
        sample.takeIf { it != StreamStats.Sample() },
    )
}
