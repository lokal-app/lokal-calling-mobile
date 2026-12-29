package com.lokalapps.sdk.calling.agora.media

import com.lokalapps.sdk.calling.*
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.*

class AudioStatsCollectorTest {
    private fun channel(txLoss: Int = 0, rxLoss: Int = 0, delay: Int = 0, txKbps: Int = 0, rxKbps: Int = 0, txBytes: Long = 0, rxBytes: Long = 0) =
        AudioStats.Channel(txLoss, rxLoss, delay, txKbps, rxKbps, txBytes, rxBytes)

    @Test fun nothingReportedGivesNothing() {
        assertNull(AudioStatsCollector().finish())
    }

    @Test fun channelReportsBecomeAveragesWorstValuesAndLastTotals() {
        val stats = AudioStatsCollector()
        stats.add(channel(txLoss = 0, rxLoss = 2, delay = 40, txKbps = 20, rxKbps = 30, txBytes = 1_000, rxBytes = 2_000))
        stats.add(channel(txLoss = 10, rxLoss = 4, delay = 80, txKbps = 40, rxKbps = 10, txBytes = 5_000, rxBytes = 6_000))
        val quality = assertNotNull(stats.finish()).quality
        // The average, the worst and the latest.
        assertEquals(CallMeasure(5.0, 10.0, 10.0), quality.uplinkLossPercent)
        assertEquals(CallMeasure(3.0, 4.0, 4.0), quality.downlinkLossPercent)
        assertEquals(CallMeasure(60.0, 80.0, 80.0), quality.roundTripMillis)
        assertEquals(30.0, quality.sendKbps)
        assertEquals(20.0, quality.receiveKbps)
        assertEquals(5_000, quality.bytesSent)
        assertEquals(6_000, quality.bytesReceived)
        // No sound from the other person was reported.
        assertEquals(false, quality.remoteAudioReceived)
    }

    @Test fun aDelayOfZeroIsNotMeasuredYet() {
        val stats = AudioStatsCollector()
        stats.add(channel(delay = 0)); stats.add(channel(delay = 50))
        assertEquals(CallMeasure(50.0, 50.0), assertNotNull(stats.finish()).quality.roundTripMillis)
    }

    @Test fun withoutAChannelReportTheNetworkNumbersAreEmpty() {
        val stats = AudioStatsCollector()
        stats.add(AudioStats.RemoteAudioPlaying)
        val quality = assertNotNull(stats.finish()).quality
        assertNull(quality.uplinkLossPercent); assertNull(quality.roundTripMillis); assertNull(quality.sendKbps)
        assertNull(quality.bytesSent); assertNull(quality.worstNetworkQuality)
        assertEquals(0, quality.localTalkMillis)
        assertEquals(true, quality.remoteAudioReceived)
    }

    @Test fun talkTimeAddsUpAndSilencedSpeechIsLeftOut() {
        val stats = AudioStatsCollector()
        repeat(3) { stats.add(AudioStats.Speaking(local = true, millis = 200)) }
        stats.add(AudioStats.Speaking(local = true, millis = 200), silenced = true)
        stats.add(AudioStats.Speaking(local = false, millis = 200), silenced = true)
        val quality = assertNotNull(stats.finish()).quality
        assertEquals(600, quality.localTalkMillis)
        assertEquals(200, quality.remoteTalkMillis)
    }

    @Test fun theWorstNetworkGradeWinsAndUnknownGradesAreIgnored() {
        val stats = AudioStatsCollector()
        stats.add(AudioStats.Network(tx = 1, rx = 2))
        assertEquals(NetworkQuality.GOOD, assertNotNull(stats.finish()).quality.worstNetworkQuality)
        stats.add(AudioStats.Network(tx = 1, rx = 1)); stats.add(AudioStats.Network(tx = 0, rx = 8))
        assertEquals(NetworkQuality.EXCELLENT, assertNotNull(stats.finish()).quality.worstNetworkQuality)
        stats.add(AudioStats.Network(tx = 5, rx = 1)); stats.add(AudioStats.Network(tx = 1, rx = 1))
        val poor = assertNotNull(stats.finish())
        assertEquals(NetworkQuality.POOR, poor.quality.worstNetworkQuality)
        assertEquals(5, poor.providerStats?.get("worst_network_grade")?.jsonPrimitive?.int)
    }

    @Test fun agorasOwnNumbersGoUnderItsOwnKeys() {
        val stats = AudioStatsCollector()
        stats.add(AudioStats.AgoraCallId("abc"))
        // A score of zero is unknown.
        stats.add(AudioStats.RemoteAudio(mos = 0, frozenMillis = 0, endToEndDelayMillis = 0, lossPercent = 0, jitterBufferDelayMillis = 60))
        stats.add(AudioStats.RemoteAudio(mos = 450, frozenMillis = 100, endToEndDelayMillis = 200, lossPercent = 2, jitterBufferDelayMillis = 80))
        stats.add(AudioStats.RemoteAudio(mos = 350, frozenMillis = 300, endToEndDelayMillis = 300, lossPercent = 4, jitterBufferDelayMillis = 100))
        val own = assertNotNull(assertNotNull(stats.finish()).providerStats)
        assertEquals("abc", own["agora_call_id"]?.jsonPrimitive?.content)
        assertEquals(4.0, own["mos_average"]?.jsonPrimitive?.double)
        assertEquals(3.5, own["mos_worst"]?.jsonPrimitive?.double)
        assertEquals(300, own["frozen_millis"]?.jsonPrimitive?.int)
        assertEquals(250.0, own["end_to_end_delay_millis"]?.jsonPrimitive?.double)
        assertEquals(2.0, own["audio_loss_percent"]?.jsonPrimitive?.double)
        assertEquals(80.0, own["jitter_buffer_delay_millis"]?.jsonPrimitive?.double)
    }

    @Test fun finishingStartsAfresh() {
        val stats = AudioStatsCollector()
        stats.add(AudioStats.Speaking(local = false, millis = 200)); stats.add(AudioStats.AgoraCallId("abc"))
        assertNotNull(stats.finish())
        assertNull(stats.finish())
        stats.add(AudioStats.RemoteAudioPlaying)
        val next = assertNotNull(stats.finish())
        assertEquals(0, next.quality.remoteTalkMillis)
        assertNull(next.providerStats)
    }

    @Test fun aCallThatStartsMutedOrOnHoldLeavesItsFirstLossReportOut() {
        val muted = AudioStatsCollector()
        muted.add(channel(txLoss = 0, rxLoss = 6), silenced = true)
        muted.add(channel(txLoss = 0, rxLoss = 2), silenced = true)
        val quality = assertNotNull(muted.finish()).quality
        assertNull(quality.uplinkLossPercent)
        assertEquals(CallMeasure(4.0, 6.0, 2.0), quality.downlinkLossPercent)
        val held = AudioStatsCollector()
        held.add(channel(txLoss = 0, rxLoss = 0), silenced = true, held = true)
        held.add(channel(txLoss = 12, rxLoss = 8))
        val after = assertNotNull(held.finish()).quality
        // Sound flowed in part of the time before the second report, so that one counts.
        assertEquals(CallMeasure(12.0, 12.0, 12.0), after.uplinkLossPercent)
        assertEquals(CallMeasure(8.0, 8.0, 8.0), after.downlinkLossPercent)
    }

    @Test fun soundThatFlowedBetweenTwoChannelReportsKeepsTheLoss() {
        // Starts muted, is unmuted for a moment, and is muted again before the first channel report.
        val muted = AudioStatsCollector()
        muted.add(AudioStats.AgoraCallId("call"), silenced = true)
        muted.add(AudioStats.Speaking(local = true, millis = 200))
        muted.add(channel(txLoss = 12, rxLoss = 2), silenced = true)
        // Muted all through the next one.
        muted.add(channel(txLoss = 0, rxLoss = 2), silenced = true)
        assertEquals(CallMeasure(12.0, 12.0, 12.0), assertNotNull(muted.finish()).quality.uplinkLossPercent)
        // The same on hold, for the loss both ways, also later in the call.
        val held = AudioStatsCollector()
        held.add(AudioStats.AgoraCallId("call"), silenced = true, held = true)
        held.add(channel(txLoss = 0, rxLoss = 0), silenced = true, held = true)
        held.add(AudioStats.Speaking(local = false, millis = 200))
        held.add(channel(txLoss = 12, rxLoss = 8), silenced = true, held = true)
        held.add(channel(txLoss = 0, rxLoss = 0), silenced = true, held = true)
        val quality = assertNotNull(held.finish()).quality
        assertEquals(CallMeasure(12.0, 12.0, 12.0), quality.uplinkLossPercent)
        assertEquals(CallMeasure(8.0, 8.0, 8.0), quality.downlinkLossPercent)
    }

    @Test fun lossIsNotSampledWhileNoSoundFlowsThatWay() {
        val stats = AudioStatsCollector()
        stats.add(channel(txLoss = 10, rxLoss = 6))
        // Muted since the last report: sound was still sent in part of that time, so this one counts.
        stats.add(channel(txLoss = 20, rxLoss = 2), silenced = true)
        // Muted all through: nothing was sent.
        stats.add(channel(txLoss = 0, rxLoss = 4), silenced = true)
        // On hold since the last report: sound was still played in part of that time.
        stats.add(channel(txLoss = 0, rxLoss = 8), silenced = true, held = true)
        // On hold all through: nothing was sent or played.
        stats.add(channel(txLoss = 0, rxLoss = 0), silenced = true, held = true)
        val quality = assertNotNull(stats.finish()).quality
        assertEquals(CallMeasure(15.0, 20.0, 20.0), quality.uplinkLossPercent)
        assertEquals(CallMeasure(5.0, 8.0, 8.0), quality.downlinkLossPercent)
    }

    @Test fun theNotesSayTheOtherPersonsSpeechIsAGuess() {
        val stats = AudioStatsCollector()
        stats.add(channel(txLoss = 0, rxLoss = 0))
        assertEquals(setOf(CallQualityNote.REMOTE_TALK_BY_VOLUME), assertNotNull(stats.snapshot()).notes)
        assertEquals(setOf(CallQualityNote.REMOTE_TALK_BY_VOLUME), assertNotNull(stats.finish()).quality.notes)
    }

    @Test fun theNumbersSoFarSayWhatIsHappeningNow() {
        val stats = AudioStatsCollector()
        stats.add(AudioStats.Network(tx = 4, rx = 1))
        stats.add(AudioStats.Speaking(local = true, millis = 200))
        stats.add(channel(txLoss = 0, rxLoss = 0))
        var now = assertNotNull(stats.snapshot())
        assertEquals(true, now.localSpeaking); assertEquals(false, now.remoteSpeaking)
        assertEquals(NetworkQuality.POOR, now.networkQuality)
        // The network got better and the other person took over.
        stats.add(AudioStats.Network(tx = 1, rx = 2))
        stats.add(AudioStats.Speaking(local = false, millis = 200))
        stats.add(channel(txLoss = 0, rxLoss = 0))
        now = assertNotNull(stats.snapshot())
        assertEquals(false, now.localSpeaking); assertEquals(true, now.remoteSpeaking)
        assertEquals(NetworkQuality.GOOD, now.networkQuality)
        assertEquals(NetworkQuality.POOR, now.worstNetworkQuality)
        // A finished call has nobody speaking now, and keeps its last grade.
        val done = assertNotNull(stats.finish()).quality
        assertNull(done.localSpeaking); assertNull(done.remoteSpeaking)
        assertEquals(NetworkQuality.GOOD, done.networkQuality)
    }

    @Test fun frozenTimeCarriesOverWhenAgoraCountsAfresh() {
        fun frozen(millis: Int) = AudioStats.RemoteAudio(mos = 0, frozenMillis = millis, endToEndDelayMillis = 0, lossPercent = 0, jitterBufferDelayMillis = 0)
        val stats = AudioStatsCollector()
        stats.add(frozen(4_000)); stats.add(frozen(12_000))
        // The other phone dropped and rejoined.
        stats.add(frozen(0)); stats.add(frozen(300))
        assertEquals(12_300, assertNotNull(stats.finish()).providerStats?.get("frozen_millis")?.jsonPrimitive?.int)
    }

    @Test fun agorasDeeperNumbersSayHowTheCallSoundedAndWhy() {
        val stats = AudioStatsCollector()
        stats.add(AudioStats.NetworkType(2)); stats.add(AudioStats.NetworkType(0)); stats.add(AudioStats.NetworkType(5)); stats.add(AudioStats.NetworkType(5))
        stats.add(AudioStats.FirstAudio(400)); stats.add(AudioStats.FirstAudio(9_000))
        stats.add(AudioStats.LocalAudio(sentSampleRate = 32_000, codec = 85, deviceDelayMillis = 100))
        stats.add(AudioStats.LocalAudio(sentSampleRate = 32_000, codec = 85, deviceDelayMillis = 200))
        stats.add(AudioStats.Channel(0, 0, 0, 0, 0, 0, 0, gatewayRoundTripMillis = 4, cpuAppPercent = 0.5, cpuTotalPercent = 40.0, memoryAppPercent = 0.25, memoryAppKilobytes = 102_400, memoryTotalPercent = 60.0))
        stats.add(AudioStats.Channel(0, 0, 0, 0, 0, 0, 0, gatewayRoundTripMillis = 8, cpuAppPercent = 1.0, cpuTotalPercent = 60.0, memoryAppPercent = 0.75, memoryAppKilobytes = 204_800, memoryTotalPercent = 70.0))
        stats.add(AudioStats.RemoteAudio(0, 0, 0, 0, 0, frozenPercent = 0, concealments = 5, networkDelayMillis = 40, poorReasons = 1))
        stats.add(AudioStats.RemoteAudio(0, 0, 0, 0, 0, frozenPercent = 10, concealments = 21, networkDelayMillis = 60, poorReasons = 4))
        val own = assertNotNull(assertNotNull(stats.finish()).providerStats)
        fun number(key: String) = own.getValue(key).jsonPrimitive.double
        // Wi-Fi, then mobile data: one change. "Disconnected" is no kind of network.
        assertEquals("4g", own.getValue("network_type").jsonPrimitive.content)
        assertEquals(1, own.getValue("network_changes").jsonPrimitive.int)
        // The first sound only.
        assertEquals(400, own.getValue("first_audio_millis").jsonPrimitive.int)
        assertEquals(85, own.getValue("send_codec").jsonPrimitive.int)
        assertEquals(32_000, own.getValue("send_sample_rate").jsonPrimitive.int)
        assertEquals(150.0, number("audio_device_delay_millis"))
        assertEquals(6.0, number("gateway_round_trip_millis"))
        // Fractions are kept: a phone that is barely busy must not read as zero.
        assertEquals(0.75, number("cpu_app_percent")); assertEquals(1.0, number("cpu_app_percent_worst"))
        assertEquals(50.0, number("cpu_total_percent")); assertEquals(60.0, number("cpu_total_percent_worst"))
        assertEquals(0.5, number("memory_app_percent"))
        // The app's memory as a size too: a percent alone doesn't say how much.
        assertEquals(150.0, number("memory_app_megabytes")); assertEquals(200.0, number("memory_app_megabytes_worst"))
        assertEquals(65.0, number("memory_total_percent"))
        // Agora's share is of the call so far, so the last report stands for the call.
        assertEquals(10.0, number("frozen_percent"))
        // Agora counts afresh with each report.
        assertEquals(26, own.getValue("concealment_events").jsonPrimitive.int)
        assertEquals(50.0, number("network_delay_millis"))
        assertEquals(listOf("their_network", "weak_signal"), own.getValue("poor_sound_reasons").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test fun whatAgoraDidNotMeasureHasNoKey() {
        val stats = AudioStatsCollector()
        // Zeros are Agora's "not measured", and "unknown" is no kind of network.
        stats.add(AudioStats.NetworkType(-1))
        stats.add(AudioStats.LocalAudio(0, 0, 0))
        stats.add(AudioStats.Channel(0, 0, 0, 0, 0, 0, 0))
        val own = assertNotNull(stats.finish()).providerStats
        assertEquals(emptySet(), own?.keys.orEmpty())
        // The next call starts clean.
        stats.add(AudioStats.NetworkType(2))
        assertEquals(0, assertNotNull(assertNotNull(stats.finish()).providerStats).getValue("network_changes").jsonPrimitive.int)
    }

    @Test fun aDelayAgoraCouldNotMeasureIsLeftOut() {
        val stats = AudioStatsCollector()
        stats.add(channel(delay = 40)); stats.add(channel(delay = 65_535)); stats.add(channel(delay = 60))
        stats.add(AudioStats.Channel(0, 0, 0, 0, 0, 0, 0, gatewayRoundTripMillis = 65_535))
        val result = assertNotNull(stats.finish())
        assertEquals(CallMeasure(50.0, 60.0, 60.0), result.quality.roundTripMillis)
        assertFalse(result.providerStats?.containsKey("gateway_round_trip_millis") ?: false)
    }

    @Test fun theLiveNumbersHaveNoDelayWhileAgoraCantMeasureOne() {
        val stats = AudioStatsCollector()
        stats.add(channel(delay = 40))
        assertEquals(40.0, stats.snapshot()?.roundTripMillis?.latest)
        stats.add(channel(delay = 65_535))
        assertNull(stats.snapshot()?.roundTripMillis)
        stats.add(channel(delay = 60))
        assertEquals(CallMeasure(50.0, 60.0, 60.0), stats.snapshot()?.roundTripMillis)
        // The summary keeps what was measured, also when the last report had none.
        stats.add(channel(delay = 0))
        assertEquals(CallMeasure(50.0, 60.0, 60.0), assertNotNull(stats.finish()).quality.roundTripMillis)
    }
}
