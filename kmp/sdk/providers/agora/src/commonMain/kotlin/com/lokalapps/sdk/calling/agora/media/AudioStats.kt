package com.lokalapps.sdk.calling.agora.media

import com.lokalapps.sdk.calling.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** One report from Agora's audio about how the call is going. Values are Agora's own, in its units. */
internal sealed interface AudioStats {
    /** Someone spoke for the last [millis]: this phone's user ([local]) or the other person. */
    data class Speaking(val local: Boolean, val millis: Int) : AudioStats
    /** The other person's sound is arriving and playing. */
    data object RemoteAudioPlaying : AudioStats
    /** Agora's own ID for this call, which its support and its console know the call by. */
    data class AgoraCallId(val id: String) : AudioStats
    /** The channel's numbers, about every two seconds. Loss in percent, the delay to Agora's server in milliseconds, totals in bytes. */
    data class Channel(
        val txLossPercent: Int, val rxLossPercent: Int, val serverDelayMillis: Int,
        val txAudioKbps: Int, val rxAudioKbps: Int, val txAudioBytes: Long, val rxAudioBytes: Long,
        /** The round trip to the phone's own router in milliseconds, and how busy the phone is, in percent. Zero is not measured. */
        val gatewayRoundTripMillis: Int = 0, val cpuAppPercent: Double = 0.0, val cpuTotalPercent: Double = 0.0, val memoryAppPercent: Double = 0.0,
        /** The app's memory in kilobytes, and how full the phone's memory is in all, in percent. Zero is not measured. */
        val memoryAppKilobytes: Int = 0, val memoryTotalPercent: Double = 0.0,
    ) : AudioStats
    /** The other person's sound as heard here, about every two seconds. [mos] is Agora's score times 100; zero is unknown. */
    data class RemoteAudio(
        val mos: Int, val frozenMillis: Int, val endToEndDelayMillis: Int, val lossPercent: Int, val jitterBufferDelayMillis: Int,
        /**
         * Since the report before: the share of the time the sound was stuck, the times Agora made up lost sound,
         * and the delay on the network alone. [poorReasons] is Agora's flags for why the sound is poor now.
         */
        val frozenPercent: Int? = null, val concealments: Int? = null, val networkDelayMillis: Int? = null, val poorReasons: Int = 0,
    ) : AudioStats
    /** Agora's grades for this phone's network, sending and receiving: 1 (excellent) to 6 (down). */
    data class Network(val tx: Int, val rx: Int) : AudioStats
    /** The phone's kind of network, as Agora numbers it: 1 LAN, 2 Wi-Fi, 3 to 6 mobile data from 2G to 5G. */
    /** The kind of network. [agora] is Agora's own reading, which differs from [type] where the phone's answer replaced it. */
    data class NetworkType(val type: Int, val agora: Int = type) : AudioStats
    /** This phone's own sound, about every two seconds: what it sends, and the delay in its microphone and speaker. */
    data class LocalAudio(val sentSampleRate: Int, val codec: Int, val deviceDelayMillis: Int) : AudioStats
    /** The other person's sound first played this long after this phone joined the call. */
    data class FirstAudio(val millis: Int) : AudioStats
}

/** A finished call's numbers: the ones every provider gives, and Agora's own. */
internal class CallStats(val quality: CallQuality, val providerStats: JsonObject?)

/**
 * Adds up one call's [AudioStats]. Not thread-safe: the call's coordinator owns it. A fault in here never reaches
 * the call: [guard] reports it, and the call's summary then has no numbers.
 */

/** A delay Agora measured. It reports 0 before it has one, and 65535 when it has none. */
private val MEASURED_MILLIS = 1 until 65_535
internal class AudioStatsCollector(private val guard: CallStatsGuard = CallStatsGuard("agora")) {
    private var seen = false
    private var localTalk = 0L
    private var remoteTalk = 0L
    private var remotePlayed = false
    private var agoraCallId: String? = null
    private val txLoss = Samples(); private val rxLoss = Samples(); private val delay = Samples()
    private val txKbps = Samples(); private val rxKbps = Samples()
    private var txBytes: Long? = null
    private var rxBytes: Long? = null
    private var worstGrade = 0
    private var gradeNow = 0
    /** Whether each person spoke since Agora's last channel report, and in the stretch before it. */
    private var localSpoke = false
    private var remoteSpoke = false
    private var localSpeaking: Boolean? = null
    private var remoteSpeaking: Boolean? = null
    private val mos = Samples(); private val endToEnd = Samples(); private val heardLoss = Samples(); private val jitterBuffer = Samples()
    private var lowestMos: Int? = null
    /** Agora's frozen time so far, and what earlier counts reached: Agora counts afresh when the other phone rejoins. */
    private var frozenNow: Int? = null
    private var frozenBefore = 0
    private val gateway = Samples(); private val cpuApp = Samples(); private val cpuTotal = Samples(); private val memoryApp = Samples()
    private val memoryAppMegabytes = Samples(); private val memoryTotal = Samples()
    private val frozenShare = Samples(); private val networkDelay = Samples(); private val deviceDelay = Samples()
    private var concealments: Long? = null
    private var poorReasons = 0
    private var networkType: Int? = null
    private var networkChanges = 0
    private var sentSampleRate: Int? = null
    private var codec: Int? = null
    private var firstAudioMillis: Int? = null

    /**
     * [silenced]: this phone sends no sound now, muted or on hold, so its user's speech and its sending loss don't
     * count. [held]: it plays none either, so its receiving loss doesn't count.
     *
     * These say whether sound was sent, and played, at any report since Agora's last channel report.
     */
    private var sentSince = false
    private var playedSince = false
    /** Whether Agora's latest channel report had a delay it could measure. */
    private var delayMeasuredNow = false

    fun add(stats: AudioStats, silenced: Boolean = false, held: Boolean = false) { guard.run("add") { addNow(stats, silenced, held) } }

    private fun addNow(stats: AudioStats, silenced: Boolean, held: Boolean) {
        // Every report counts, not only the channel's: an unmute and a mute may both fall between two of those.
        if (!silenced) sentSince = true
        if (!held) playedSince = true
        seen = true
        when (stats) {
            is AudioStats.Speaking ->
                if (!stats.local) { remoteTalk += stats.millis; remoteSpoke = true }
                else if (!silenced) { localTalk += stats.millis; localSpoke = true }
            AudioStats.RemoteAudioPlaying -> remotePlayed = true
            is AudioStats.AgoraCallId -> agoraCallId = stats.id.takeIf { it.isNotEmpty() }
            is AudioStats.Channel -> {
                // "Now" is the two seconds or so since the report before this one.
                localSpeaking = localSpoke; remoteSpeaking = remoteSpoke; localSpoke = false; remoteSpoke = false
                // With no sound flowing there is nothing to lose, and a zero would only flatter the average.
                // A report covers the time since the one before it, so it is left out only when no sound flowed
                // in all of that time: a mute just before a report must not drop the loss measured before the mute.
                if (sentSince) txLoss.add(stats.txLossPercent)
                if (playedSince) rxLoss.add(stats.rxLossPercent)
                sentSince = !silenced; playedSince = !held
                // Zero is Agora's "not measured yet", and 65535 its "can't measure now", as while reconnecting.
                delayMeasuredNow = stats.serverDelayMillis in MEASURED_MILLIS
                if (delayMeasuredNow) delay.add(stats.serverDelayMillis)
                txKbps.add(stats.txAudioKbps); rxKbps.add(stats.rxAudioKbps)
                txBytes = stats.txAudioBytes; rxBytes = stats.rxAudioBytes
                if (stats.gatewayRoundTripMillis in MEASURED_MILLIS) gateway.add(stats.gatewayRoundTripMillis)
                if (stats.cpuAppPercent > 0) cpuApp.add(stats.cpuAppPercent)
                if (stats.cpuTotalPercent > 0) cpuTotal.add(stats.cpuTotalPercent)
                if (stats.memoryAppPercent > 0) memoryApp.add(stats.memoryAppPercent)
                if (stats.memoryAppKilobytes > 0) memoryAppMegabytes.add(stats.memoryAppKilobytes / 1024.0)
                if (stats.memoryTotalPercent > 0) memoryTotal.add(stats.memoryTotalPercent)
            }
            is AudioStats.RemoteAudio -> {
                if (stats.mos > 0) { mos.add(stats.mos); lowestMos = minOf(lowestMos ?: stats.mos, stats.mos) }
                frozenNow?.let { if (stats.frozenMillis < it) frozenBefore += it }
                frozenNow = stats.frozenMillis
                if (stats.endToEndDelayMillis > 0) endToEnd.add(stats.endToEndDelayMillis)
                heardLoss.add(stats.lossPercent); jitterBuffer.add(stats.jitterBufferDelayMillis)
                stats.frozenPercent?.let { frozenShare.add(it) }
                stats.concealments?.let { concealments = (concealments ?: 0) + it }
                stats.networkDelayMillis?.takeIf { it > 0 }?.let { networkDelay.add(it) }
                poorReasons = poorReasons or stats.poorReasons
            }
            // Only a real network counts: Agora also says "unknown" and "disconnected", which are no kind of network.
            is AudioStats.NetworkType -> if (stats.type in NETWORK_TYPES) {
                if (networkType != null && networkType != stats.type) networkChanges++
                networkType = stats.type
            }
            is AudioStats.LocalAudio -> {
                if (stats.sentSampleRate > 0) sentSampleRate = stats.sentSampleRate
                if (stats.codec > 0) codec = stats.codec
                if (stats.deviceDelayMillis > 0) deviceDelay.add(stats.deviceDelayMillis)
            }
            // The first time only: a rejoin's first sound is not the call's.
            is AudioStats.FirstAudio -> if (firstAudioMillis == null && stats.millis > 0) firstAudioMillis = stats.millis
            // Outside 1 to 6 Agora means unknown, unsupported or still detecting.
            is AudioStats.Network -> listOf(stats.tx, stats.rx).filter { it in 1..6 }.maxOrNull()?.let {
                gradeNow = it; worstGrade = maxOf(worstGrade, it)
            }
        }
    }

    /** The call's numbers so far. Null when Agora reported nothing yet. */
    fun snapshot(): CallQuality? = guard.run("snapshot") { if (seen) quality(live = true) else null }

    /** Agora's own numbers so far. Null when Agora reported nothing yet. */
    fun liveProviderStats(): JsonObject? = guard.run("live stats") { if (seen) providerStats() else null }

    /** The call's numbers, and a fresh start for the next call. Null when Agora reported nothing. */
    fun finish(): CallStats? {
        val result = guard.run("finish") { if (seen) CallStats(quality(live = false), providerStats()) else null }
        // A fresh start even after a fault, so the next call's numbers are its own.
        guard.reset()
        guard.run("reset") { reset() }
        return result
    }

    /** [live]: the call is in progress, so who is speaking now is worth saying. */
    private fun quality(live: Boolean) = CallQuality(
        localTalkMillis = localTalk, remoteTalkMillis = remoteTalk, remoteAudioReceived = remotePlayed,
        uplinkLossPercent = txLoss.measure(), downlinkLossPercent = rxLoss.measure(),
        // During the call, no delay when the latest report had none: an old one would pass for the delay now.
        roundTripMillis = delay.measure().takeIf { !live || delayMeasuredNow },
        sendKbps = txKbps.average(), receiveKbps = rxKbps.average(), bytesSent = txBytes, bytesReceived = rxBytes,
        worstNetworkQuality = gradeOf(worstGrade), networkQuality = gradeOf(gradeNow),
        localSpeaking = localSpeaking.takeIf { live }, remoteSpeaking = remoteSpeaking.takeIf { live },
        // Agora detects speech only for this phone's own microphone.
        notes = setOf(CallQualityNote.REMOTE_TALK_BY_VOLUME),
    )

    /** Agora's grade, 1 (excellent) to 6 (down), as the SDK's. Zero is none yet. */
    private fun gradeOf(grade: Int) = when (grade) {
        0 -> null
        1 -> NetworkQuality.EXCELLENT
        2 -> NetworkQuality.GOOD
        else -> NetworkQuality.POOR
    }

    /** Agora's own numbers. The Agora guide lists these keys. */
    private fun providerStats(): JsonObject? = buildJsonObject {
        agoraCallId?.let { put("agora_call_id", it) }
        mos.average()?.let { put("mos_average", it / 100) }
        lowestMos?.let { put("mos_worst", it / 100.0) }
        frozenNow?.let { put("frozen_millis", frozenBefore + it) }
        endToEnd.average()?.let { put("end_to_end_delay_millis", it) }
        heardLoss.average()?.let { put("audio_loss_percent", it) }
        jitterBuffer.average()?.let { put("jitter_buffer_delay_millis", it) }
        if (worstGrade != 0) put("worst_network_grade", worstGrade)
        // Agora's share already covers the call so far, so the last report is the call's. An average would count early reports twice.
        frozenShare.latest()?.let { put("frozen_percent", it) }
        concealments?.let { put("concealment_events", it) }
        if (poorReasons != 0) putJsonArray("poor_sound_reasons") { POOR_REASONS.forEach { (flag, name) -> if (poorReasons and flag != 0) add(name) } }
        networkDelay.average()?.let { put("network_delay_millis", it) }
        networkType?.let { type -> NETWORK_TYPES[type]?.let { put("network_type", it) }; put("network_changes", networkChanges) }
        gateway.average()?.let { put("gateway_round_trip_millis", it) }
        cpuApp.average()?.let { put("cpu_app_percent", it) }
        cpuApp.worst()?.let { put("cpu_app_percent_worst", it) }
        cpuTotal.average()?.let { put("cpu_total_percent", it) }
        cpuTotal.worst()?.let { put("cpu_total_percent_worst", it) }
        memoryApp.average()?.let { put("memory_app_percent", it) }
        memoryAppMegabytes.average()?.let { put("memory_app_megabytes", it) }
        memoryAppMegabytes.worst()?.let { put("memory_app_megabytes_worst", it) }
        memoryTotal.average()?.let { put("memory_total_percent", it) }
        codec?.let { put("send_codec", it) }
        sentSampleRate?.let { put("send_sample_rate", it) }
        deviceDelay.average()?.let { put("audio_device_delay_millis", it) }
        firstAudioMillis?.let { put("first_audio_millis", it) }
    }.takeIf { it.isNotEmpty() }

    private fun reset() {
        seen = false; localTalk = 0; remoteTalk = 0; remotePlayed = false; agoraCallId = null
        listOf(txLoss, rxLoss, delay, txKbps, rxKbps, mos, endToEnd, heardLoss, jitterBuffer).forEach { it.reset() }
        listOf(gateway, cpuApp, cpuTotal, memoryApp, memoryAppMegabytes, memoryTotal, frozenShare, networkDelay, deviceDelay).forEach { it.reset() }
        concealments = null; poorReasons = 0; networkType = null; networkChanges = 0; sentSampleRate = null; codec = null; firstAudioMillis = null
        sentSince = false; playedSince = false; delayMeasuredNow = false
        gradeNow = 0; localSpoke = false; remoteSpoke = false; localSpeaking = null; remoteSpeaking = null
        txBytes = null; rxBytes = null; worstGrade = 0; lowestMos = null; frozenNow = null; frozenBefore = 0
    }

    /** A value reported many times: its average and its highest. */
    private class Samples {
        private var sum = 0.0
        private var count = 0
        private var highest = 0.0
        private var last = 0.0
        fun add(value: Int) = add(value.toDouble())
        fun add(value: Double) { sum += value; count++; last = value; if (value > highest) highest = value }
        fun average(): Double? = if (count == 0) null else sum / count
        fun worst(): Double? = if (count == 0) null else highest
        fun latest(): Double? = if (count == 0) null else last
        fun measure(): CallMeasure? = average()?.let { CallMeasure(it, highest, last) }
        fun reset() { sum = 0.0; count = 0; highest = 0.0; last = 0.0 }
    }
}

/** How often Agora reports who is speaking, in milliseconds. */
internal const val SPEAKING_INTERVAL_MILLIS = 200

/**
 * Agora says whether this phone's user speaks, but for the other person it only gives a volume, from 0 to 255.
 * At this volume or above, they count as speaking. A guess: quiet background noise stays below it.
 */
internal const val REMOTE_SPEAKING_VOLUME = 30

/** Agora's numbers for a real kind of network, and the names the summary gives them. */
private val NETWORK_TYPES = mapOf(1 to "lan", 2 to "wifi", 3 to "2g", 4 to "3g", 5 to "4g", 6 to "5g")

/** Agora's flags for why the other person's sound is poor, and the names the summary gives them. */
private val POOR_REASONS = listOf(1 to "their_network", 2 to "own_network", 4 to "weak_signal", 8 to "wifi_and_bluetooth")
