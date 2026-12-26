package com.lokalapps.sdk.calling.stream

import kotlin.test.assertNotNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonArray
import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.calling.stream.call.StreamStats
import com.lokalapps.sdk.calling.stream.call.StreamStatsCollector
import com.lokalapps.sdk.calling.stream.call.streamStatsOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.*

class StreamStatsCollectorTest {
    @Test fun theIosShimsReportIsReadFromItsJson() {
        val report = Json.parseToJsonElement(
            """{"sfu":"made-up-dc","session_id":"session-1","bytes_sent":4000,"bytes_received":6000,"packets_lost":1,
               "packets_received":99,"uplink_loss_fraction":0.05,"round_trip_seconds":0.04,"jitter_seconds":0.008,
               "send_stream":"11","receive_stream":"22"}""",
        ).jsonObject
        assertEquals(
            listOf(
                StreamStats.Server("made-up-dc", "session-1"),
                StreamStats.Sample(4_000, 6_000, 1, 99, 0.05, 0.04, 0.008, "11", "22"),
            ),
            streamStatsOf(report),
        )
        // No number from WebRTC: only the server's facts, so nothing counts as a report.
        assertEquals(listOf<StreamStats>(StreamStats.Server("made-up-dc", null)), streamStatsOf(Json.parseToJsonElement("""{"sfu":"made-up-dc"}""").jsonObject))
    }

    @Test fun theNumbersSoFarCountSpeechStillGoingOn() {
        val stats = StreamStatsCollector()
        assertNull(stats.snapshot(500))
        stats.add(StreamStats.Speaking(local = true, speaking = true), 1_000)
        assertEquals(1_500, assertNotNull(stats.snapshot(2_500)).localTalkMillis)
        // Looking doesn't end the speech.
        assertEquals(3_000, assertNotNull(stats.snapshot(4_000)).localTalkMillis)
        assertEquals(4_000, assertNotNull(stats.finish(5_000)).quality.localTalkMillis)
    }

    @Test fun theNotesSayWhereSpeechAndLossComeFrom() {
        val stats = StreamStatsCollector()
        stats.add(StreamStats.Network(NetworkQuality.GOOD), 100)
        val notes = setOf(CallQualityNote.SPEECH_BY_SERVER, CallQualityNote.RECEIVE_LOSS_INCLUDES_SENDER)
        assertEquals(notes, assertNotNull(stats.snapshot(200)).notes)
        assertEquals(notes, assertNotNull(stats.finish(300)).quality.notes)
    }

    @Test fun aCallThatEndsWellAfterItsLastReportSaysItsBytesStopEarly() {
        val early = StreamStatsCollector()
        early.start(0)
        early.add(StreamStats.Sample(bytesSent = 10_000, bytesReceived = 5_000), 10_000)
        // During the call the next report is still to come, so nothing is said.
        assertFalse(CallQualityNote.BYTES_UP_TO_LAST_REPORT in assertNotNull(early.snapshot(18_000)).notes)
        assertTrue(CallQualityNote.BYTES_UP_TO_LAST_REPORT in assertNotNull(early.finish(18_000)).quality.notes)
        val fresh = StreamStatsCollector()
        fresh.start(0)
        fresh.add(StreamStats.Sample(bytesSent = 10_000, bytesReceived = 5_000), 10_000)
        assertFalse(CallQualityNote.BYTES_UP_TO_LAST_REPORT in assertNotNull(fresh.finish(11_000)).quality.notes)
    }

    @Test fun theNumbersSoFarSayWhatIsHappeningNow() {
        val stats = StreamStatsCollector()
        stats.add(StreamStats.Network(NetworkQuality.POOR), 100)
        // Stream said nothing yet about who speaks.
        assertNull(assertNotNull(stats.snapshot(200)).localSpeaking)
        stats.add(StreamStats.Speaking(local = true, speaking = true), 1_000)
        stats.add(StreamStats.Network(NetworkQuality.EXCELLENT), 1_100)
        var now = assertNotNull(stats.snapshot(1_500))
        assertEquals(true, now.localSpeaking); assertEquals(false, now.remoteSpeaking)
        assertEquals(NetworkQuality.EXCELLENT, now.networkQuality)
        assertEquals(NetworkQuality.POOR, now.worstNetworkQuality)
        // Muted: this phone's user isn't speaking in the call, whatever Stream says.
        stats.silence(true, 2_000)
        stats.add(StreamStats.Speaking(local = false, speaking = true), 2_100)
        now = assertNotNull(stats.snapshot(2_500))
        assertEquals(false, now.localSpeaking); assertEquals(true, now.remoteSpeaking)
        // A finished call has nobody speaking now, and keeps its last grade.
        val done = assertNotNull(stats.finish(3_000)).quality
        assertNull(done.localSpeaking); assertNull(done.remoteSpeaking)
        assertEquals(NetworkQuality.EXCELLENT, done.networkQuality)
    }

    @Test fun nothingReportedGivesNothing() {
        assertNull(StreamStatsCollector().finish(5_000))
    }

    @Test fun talkTimeIsTheTimeBetweenSpeakingAndNot() {
        val stats = StreamStatsCollector()
        stats.add(StreamStats.Speaking(local = true, speaking = true), 1_000)
        // Said twice: it counts once.
        stats.add(StreamStats.Speaking(local = true, speaking = true), 1_500)
        stats.add(StreamStats.Speaking(local = true, speaking = false), 3_000)
        stats.add(StreamStats.Speaking(local = false, speaking = true), 4_000)
        // Still speaking when the call ends.
        val quality = assertNotNull(stats.finish(4_700)).quality
        assertEquals(2_000, quality.localTalkMillis)
        assertEquals(700, quality.remoteTalkMillis)
        // The server heard the other person. That doesn't say their sound reached this phone.
        assertNull(quality.remoteAudioReceived)
    }

    @Test fun theOtherPersonsSpeechDoesNotCountWhileThisPhoneIsOnHold() {
        val stats = StreamStatsCollector()
        stats.add(StreamStats.Speaking(local = false, speaking = true), 1_000)
        stats.hold(true, 2_000)
        assertEquals(false, assertNotNull(stats.snapshot(3_000)).remoteSpeaking)
        // They stop and start again while held: none of it is heard here.
        stats.add(StreamStats.Speaking(local = false, speaking = false), 3_000)
        stats.add(StreamStats.Speaking(local = false, speaking = true), 4_000)
        stats.hold(false, 6_000)
        assertEquals(1_000 + 1_500, assertNotNull(stats.finish(7_500)).quality.remoteTalkMillis)
    }

    @Test fun aReportWithoutReceivedBytesDoesNotSayNoSoundArrived() {
        val stats = StreamStatsCollector()
        stats.add(StreamStats.Sample(bytesReceived = 0), 0)
        stats.add(StreamStats.Sample(roundTripSeconds = 0.05), 2_000)
        assertNull(assertNotNull(stats.snapshot(2_000)).remoteAudioReceived)
        stats.add(StreamStats.Sample(bytesReceived = 0), 4_000)
        assertEquals(false, assertNotNull(stats.finish(4_000)).quality.remoteAudioReceived)
    }

    @Test fun aBitrateIsAveragedUpToTheReportThatLastGaveItsBytes() {
        val stats = StreamStatsCollector()
        stats.start(0)
        stats.add(StreamStats.Sample(bytesSent = 10_000, bytesReceived = 5_000), 10_000)
        // A report with no byte counts doesn't stretch the time.
        stats.add(StreamStats.Sample(roundTripSeconds = 0.05), 20_000)
        val quality = assertNotNull(stats.finish(20_000)).quality
        assertEquals(8.0, quality.sendKbps)
        assertEquals(4.0, quality.receiveKbps)
    }

    @Test fun aSilencedPhonesUserIsNotSpeaking() {
        val stats = StreamStatsCollector()
        stats.add(StreamStats.Speaking(local = true, speaking = true), 1_000)
        // Muted at 2 s.
        stats.silence(true, 2_000)
        // Stream still says "speaking" while muted.
        stats.add(StreamStats.Speaking(local = true, speaking = true), 2_500)
        // Unmuted at 5 s, before Stream said otherwise: speaking counts again from there.
        stats.silence(false, 5_000)
        stats.add(StreamStats.Speaking(local = true, speaking = false), 5_400)
        assertEquals(1_400, assertNotNull(stats.finish(9_000)).quality.localTalkMillis)
    }

    @Test fun samplesBecomeTotalsRatesLossAndDelay() {
        val stats = StreamStatsCollector()
        stats.start(0)
        stats.add(StreamStats.Sample(bytesSent = 10_000, bytesReceived = 20_000, packetsLost = 0, packetsReceived = 100, uplinkLossFraction = 0.0, roundTripSeconds = 0.040, jitterSeconds = 0.010), 10_000)
        // Ten lost of the next hundred.
        stats.add(StreamStats.Sample(bytesSent = 50_000, bytesReceived = 100_000, packetsLost = 10, packetsReceived = 190, uplinkLossFraction = 0.1, roundTripSeconds = 0.080, jitterSeconds = 0.030), 20_000)
        val result = assertNotNull(stats.finish(21_000))
        val quality = result.quality
        assertEquals(50_000, quality.bytesSent)
        assertEquals(100_000, quality.bytesReceived)
        // Over the 20 s until the last report.
        assertEquals(20.0, quality.sendKbps)
        assertEquals(40.0, quality.receiveKbps)
        // The average, the worst and the latest.
        assertEquals(CallMeasure(5.0, 10.0, 10.0), quality.uplinkLossPercent)
        assertEquals(CallMeasure(5.0, 10.0, 10.0), quality.downlinkLossPercent)
        assertEquals(60.0, assertNotNull(quality.roundTripMillis).average, 0.001)
        assertEquals(80.0, assertNotNull(quality.roundTripMillis).worst, 0.001)
        assertEquals(true, quality.remoteAudioReceived)
        val own = assertNotNull(result.providerStats)
        assertEquals(20.0, assertNotNull(own["jitter_millis"]).jsonPrimitive.double, 0.001)
        assertEquals(30.0, assertNotNull(own["jitter_millis_worst"]).jsonPrimitive.double, 0.001)
        assertEquals(2, own["stats_reports"]?.jsonPrimitive?.int)
    }

    @Test fun totalsCarryOverWhenTheConnectionIsRebuilt() {
        val stats = StreamStatsCollector()
        stats.start(0)
        stats.add(StreamStats.Sample(bytesSent = 9_000, bytesReceived = 8_000, packetsLost = 5, packetsReceived = 95, sendStream = "1", receiveStream = "2"), 10_000)
        // A new connection: WebRTC counts from zero again, and may already be past the old counts.
        stats.add(StreamStats.Sample(bytesSent = 1_000, bytesReceived = 12_000, packetsLost = 0, packetsReceived = 100, sendStream = "3", receiveStream = "4"), 20_000)
        // The same connection goes on.
        stats.add(StreamStats.Sample(bytesSent = 2_000, bytesReceived = 13_000, packetsLost = 0, packetsReceived = 200, sendStream = "3", receiveStream = "4"), 30_000)
        val quality = assertNotNull(stats.finish(30_000)).quality
        assertEquals(11_000, quality.bytesSent)
        assertEquals(21_000, quality.bytesReceived)
        // 5 lost of 300 in all.
        assertEquals(5.0, assertNotNull(quality.downlinkLossPercent).worst)
        assertEquals(500.0 / 300, assertNotNull(quality.downlinkLossPercent).average, 0.001)
    }

    @Test fun withoutStreamIdsALowerCountIsAFreshCount() {
        val stats = StreamStatsCollector()
        stats.add(StreamStats.Sample(bytesSent = 9_000, packetsLost = 5, packetsReceived = 95), 10_000)
        stats.add(StreamStats.Sample(bytesSent = 1_000, packetsLost = 0, packetsReceived = 50), 20_000)
        val quality = assertNotNull(stats.finish(20_000)).quality
        assertEquals(10_000, quality.bytesSent)
        assertEquals(500.0 / 150, assertNotNull(quality.downlinkLossPercent).average, 0.001)
    }

    @Test fun aLostCountThatStepsBackIsNotALoss() {
        val stats = StreamStatsCollector()
        stats.add(StreamStats.Sample(packetsLost = 4, packetsReceived = 96), 10_000)
        stats.add(StreamStats.Sample(packetsLost = 2, packetsReceived = 196), 20_000)
        assertEquals(CallMeasure(2.0, 4.0, 0.0), assertNotNull(stats.finish(20_000)).quality.downlinkLossPercent)
    }

    @Test fun aLostCountThatStepsBackAndRisesAgainIsCountedOnce() {
        val stats = StreamStatsCollector()
        stats.add(StreamStats.Sample(packetsLost = 10, packetsReceived = 90), 10_000)
        stats.add(StreamStats.Sample(packetsLost = 9, packetsReceived = 91), 20_000)
        stats.add(StreamStats.Sample(packetsLost = 10, packetsReceived = 100), 30_000)
        // 10 lost of 110, not 11 of 111.
        assertEquals(10 * 100.0 / 110, assertNotNull(assertNotNull(stats.finish(30_000)).quality.downlinkLossPercent).average, 0.0001)
    }

    @Test fun aReportThatSaysNothingCameMeansNoSoundArrived() {
        val stats = StreamStatsCollector()
        stats.add(StreamStats.Sample(bytesSent = 0, bytesReceived = 0, packetsReceived = 0), 100)
        // The first report is taken as the audio joins, so it says nothing yet.
        assertNull(assertNotNull(stats.finish(200)).quality.remoteAudioReceived)
        stats.add(StreamStats.Sample(bytesSent = 4_000, bytesReceived = 0, packetsReceived = 0), 10_000)
        val quality = assertNotNull(stats.finish(11_000)).quality
        assertEquals(false, quality.remoteAudioReceived)
        // Nothing arrived, so nothing can be said about loss. No start time, so no rate.
        assertNull(quality.downlinkLossPercent); assertNull(quality.sendKbps)
    }

    @Test fun aCallTooShortForAReportHasNoNetworkNumbers() {
        val stats = StreamStatsCollector()
        stats.start(0)
        stats.add(StreamStats.Network(NetworkQuality.EXCELLENT), 500)
        stats.add(StreamStats.Network(NetworkQuality.POOR), 900)
        stats.add(StreamStats.Network(NetworkQuality.GOOD), 1_200)
        stats.add(StreamStats.Server("sfu-made-up.example", "session-1"), 1_300)
        val result = assertNotNull(stats.finish(3_000))
        val quality = result.quality
        assertEquals(NetworkQuality.POOR, quality.worstNetworkQuality)
        assertNull(quality.remoteAudioReceived); assertNull(quality.bytesSent); assertNull(quality.sendKbps)
        assertNull(quality.uplinkLossPercent); assertNull(quality.roundTripMillis)
        assertEquals(0, quality.localTalkMillis)
        assertEquals("sfu-made-up.example", result.providerStats?.get("sfu")?.jsonPrimitive?.content)
        assertEquals("session-1", result.providerStats?.get("session_id")?.jsonPrimitive?.content)
    }

    @Test fun sendingLossAndRoundTripAreNotSampledWhileSilenced() {
        val stats = StreamStatsCollector()
        stats.add(StreamStats.Sample(uplinkLossFraction = 0.2, roundTripSeconds = 0.050), 10_000)
        stats.silence(true, 12_000)
        stats.add(StreamStats.Sample(uplinkLossFraction = 0.0, roundTripSeconds = 0.050), 20_000)
        stats.add(StreamStats.Sample(uplinkLossFraction = 0.0, roundTripSeconds = 0.050), 30_000)
        val quality = assertNotNull(stats.finish(30_000)).quality
        assertEquals(CallMeasure(20.0, 20.0), quality.uplinkLossPercent)
        assertEquals(CallMeasure(50.0, 50.0), quality.roundTripMillis)
    }

    @Test fun streamsOwnNumbersSayWhichCallAndServersAndHowTheSoundTravelled() {
        val collector = StreamStatsCollector(); collector.start(0)
        collector.add(StreamStats.Session("made-up-session"), 0)
        collector.add(StreamStats.Participants(1), 0); collector.add(StreamStats.Participants(2), 100); collector.add(StreamStats.Participants(1), 200)
        collector.add(StreamStats.Server("sfu-one", "me"), 1_000)
        collector.add(StreamStats.Sample(receiveStream = "a", concealedSamples = 480, samplesReceived = 48_000, concealmentEvents = 2,
            jitterBufferSeconds = 4.0, jitterBufferEmitted = 40, relayed = false, networkType = "wifi"), 1_000)
        // The call moved to another server, through a relay, and WebRTC counts afresh.
        collector.add(StreamStats.Server("sfu-two", "me"), 11_000)
        collector.add(StreamStats.Server("sfu-one", "me"), 11_500)
        collector.add(StreamStats.Sample(receiveStream = "b", concealedSamples = 1_440, samplesReceived = 48_000, concealmentEvents = 3,
            jitterBufferSeconds = 6.0, jitterBufferEmitted = 40, relayed = true, relayProtocol = "tcp", networkType = "cellular"), 12_000)
        collector.add(StreamStats.Sample(receiveStream = "b", relayed = false), 13_000)
        val own = assertNotNull(assertNotNull(collector.finish(20_000)).providerStats)
        assertEquals(JsonPrimitive("made-up-session"), own["call_session_id"])
        assertEquals(JsonArray(listOf(JsonPrimitive("sfu-one"), JsonPrimitive("sfu-two"))), own["sfus"])
        assertEquals(JsonPrimitive(2), own["sfu_count"])
        assertEquals(JsonPrimitive(2), own["max_participants"])
        // Relayed once is relayed.
        assertEquals(JsonPrimitive(true), own["relayed"])
        assertEquals(JsonPrimitive("tcp"), own["relay_protocol"])
        assertEquals(JsonPrimitive("cellular"), own["network_type"])
        // Both streams count: 1,920 of 96,000 samples.
        assertEquals(JsonPrimitive(2.0), own["concealed_audio_percent"])
        assertEquals(JsonPrimitive(5L), own["concealment_events"])
        assertEquals(JsonPrimitive(150.0), own["jitter_buffer_millis"])
    }

    @Test fun aCallWithoutTheExtraNumbersHasNoneOfTheirKeys() {
        val collector = StreamStatsCollector(); collector.start(0)
        collector.add(StreamStats.Sample(bytesSent = 10), 1_000)
        val own = assertNotNull(assertNotNull(collector.finish(2_000)).providerStats)
        assertEquals(setOf("stats_reports"), own.keys)
    }

    @Test fun theIosReportsExtraNumbersAreRead() {
        val report = Json.parseToJsonElement(
            """{"call_session_id":"made-up-session","participants":2,"concealed_samples":480,"samples_received":48000,"concealment_events":2,
               "jitter_buffer_seconds":4.0,"jitter_buffer_emitted":40,"relayed":true,"relay_protocol":"udp","network_type":"wifi"}""",
        ).jsonObject
        assertEquals(
            listOf(
                StreamStats.Session("made-up-session"), StreamStats.Participants(2), StreamStats.Server(null, null),
                StreamStats.Sample(concealedSamples = 480, samplesReceived = 48_000, concealmentEvents = 2,
                    jitterBufferSeconds = 4.0, jitterBufferEmitted = 40, relayed = true, relayProtocol = "udp", networkType = "wifi"),
            ),
            streamStatsOf(report),
        )
    }
}
