package com.lokalapps.sdk.calling.demo.presentation

import com.lokalapps.sdk.calling.CallMeasure
import com.lokalapps.sdk.calling.CallQuality
import com.lokalapps.sdk.calling.CallQualityNote
import com.lokalapps.sdk.calling.CallSample
import com.lokalapps.sdk.calling.CallTimeline
import com.lokalapps.sdk.calling.CallTimelineEvent
import com.lokalapps.sdk.calling.CallTimelineEventType
import com.lokalapps.sdk.calling.NetworkQuality
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SummaryGuideTest {
    private fun List<SummaryRow>.row(label: String) = single { it.label == label }

    @Test fun aValueTheProviderDidNotMeasureSaysSoAndIsNotAZero() {
        for (rows in listOf(talkRows(null), networkRows(null), talkRows(CallQuality()), networkRows(CallQuality()))) {
            assertTrue(rows.isNotEmpty())
            rows.forEach { assertEquals(Trust.NOT_MEASURED, it.trust, it.label); assertEquals("Not measured", it.value, it.label) }
        }
    }

    @Test fun theOtherPersonsTalkTimeIsAnEstimateWhereItComesFromVolume() {
        val guessed = talkRows(CallQuality(localTalkMillis = 2_000, remoteTalkMillis = 16_800, notes = setOf(CallQualityNote.REMOTE_TALK_BY_VOLUME)))
        assertEquals(Trust.ESTIMATE, guessed.row("They spoke").trust)
        assertTrue("other phone" in assertNotNull(guessed.row("They spoke").how))
        // This phone's own speech is detected, not guessed.
        assertEquals(Trust.MEASURED, guessed.row("You spoke").trust)
        val served = talkRows(CallQuality(remoteTalkMillis = 16_800, notes = setOf(CallQualityNote.SPEECH_BY_SERVER)))
        assertEquals(Trust.MEASURED, served.row("They spoke").trust)
        assertTrue("server" in assertNotNull(served.row("They spoke").how))
        assertNull(talkRows(CallQuality(remoteTalkMillis = 16_800)).row("They spoke").how)
    }

    @Test fun lossAndBytesSayWhenTheyAreNotThisPhonesOwnOrStopEarly() {
        val quality = CallQuality(downlinkLossPercent = CallMeasure(12.0, 20.0), bytesSent = 10, bytesReceived = 20)
        val plain = networkRows(quality)
        assertEquals(Trust.MEASURED, plain.row("Loss receiving").trust)
        assertEquals(Trust.MEASURED, plain.row("Bytes").trust)
        val noted = networkRows(quality.copy(notes = setOf(CallQualityNote.RECEIVE_LOSS_INCLUDES_SENDER, CallQualityNote.BYTES_UP_TO_LAST_REPORT)))
        assertEquals(Trust.ESTIMATE, noted.row("Loss receiving").trust)
        assertEquals(Trust.ESTIMATE, noted.row("Bytes").trust)
        // Neither is a guess, so each says what it is.
        assertEquals("With their network", noted.row("Loss receiving").caution)
        assertEquals("Stops early", noted.row("Bytes").caution)
        assertNotNull(noted.row("Bytes").how)
    }

    @Test fun valuesWithAClearGoodAndBadAreToned() {
        fun rows(loss: Double, delay: Double, grade: NetworkQuality) = networkRows(CallQuality(
            uplinkLossPercent = CallMeasure(loss, loss), roundTripMillis = CallMeasure(delay, delay), worstNetworkQuality = grade))
        val good = rows(0.5, 40.0, NetworkQuality.EXCELLENT); val fair = rows(5.0, 200.0, NetworkQuality.GOOD); val bad = rows(15.0, 400.0, NetworkQuality.POOR)
        for ((rows, tone) in listOf(good to ValueTone.GOOD, fair to ValueTone.FAIR, bad to ValueTone.BAD)) {
            assertEquals(tone, rows.row("Loss sending").tone); assertEquals(tone, rows.row("Network delay").tone); assertEquals(tone, rows.row("Network at worst").tone)
        }
        assertEquals(ValueTone.BAD, talkRows(CallQuality(remoteAudioReceived = false)).row("Their sound arrived").tone)
        // A number with no good or bad stays plain.
        assertEquals(ValueTone.PLAIN, good.row("Bitrate").tone)
    }

    @Test fun everyRowSaysWhatItIsAndNamesItsSdkField() {
        (talkRows(CallQuality()) + networkRows(CallQuality())).forEach { assertTrue(it.what.isNotBlank(), it.label); assertTrue(it.field.startsWith("quality."), it.label) }
    }

    private fun event(at: Long, type: CallTimelineEventType) = CallTimelineEvent(at, type)

    @Test fun theTimelineRunsFromTheStartToTheEndAndSaysHowLongEachStretchLasted() {
        val steps = timelineSteps(CallTimeline(events = listOf(
            event(70, CallTimelineEventType.RINGING), event(6_000, CallTimelineEventType.CONNECTED),
            event(10_000, CallTimelineEventType.MUTED), event(14_200, CallTimelineEventType.UNMUTED),
            event(20_000, CallTimelineEventType.RECONNECTING), event(22_600, CallTimelineEventType.RECONNECTED),
        )), incoming = false, ringMillis = 5_500, durationSeconds = 30, ended = "local hangup", failed = false)
        assertEquals(listOf("Call started", "Ringing", "Connected", "Muted", "Unmuted", "Reconnecting", "Reconnected", "Ended"), steps.map { it.title })
        assertEquals("rang for 5.5 s", steps[1].detail)
        assertEquals("for 4.2 s", steps[3].detail)
        assertEquals("for 2.6 s", steps[5].detail)
        // The line is coloured only from a stretch's start to its end.
        assertEquals(listOf(null, null, null, StepKind.CARE, null, StepKind.BAD, null, null), steps.map { it.stretch })
        // The end is the connect time plus the call's length.
        assertEquals("36 s", steps.last().at)
        assertEquals("local hangup", steps.last().detail)
    }

    @Test fun anUnusualMomentDoesNotColourTheLineAsAMuteOrAHoldDoes() {
        val steps = timelineSteps(CallTimeline(events = listOf(
            event(1_000, CallTimelineEventType.CONNECTED),
            event(5_000, CallTimelineEventType.HIGH_DELAY), event(9_000, CallTimelineEventType.DELAY_NORMAL),
            event(12_000, CallTimelineEventType.HELD), event(15_000, CallTimelineEventType.RESUMED),
        )), incoming = false, ringMillis = null, durationSeconds = 20, ended = "local hangup", failed = false)
        // Amber says muted or on hold, as the page's legend does. High delay has its own two dots.
        val held = steps.indexOfFirst { it.stretch == StepKind.CARE }
        assertEquals(1, steps.count { it.stretch != null })
        assertEquals("for 3.0 s", steps[held].detail)
    }

    @Test fun theOtherPhonesHoldHasItsOwnWordsAndItsLength() {
        val steps = timelineSteps(CallTimeline(events = listOf(
            event(1_000, CallTimelineEventType.CONNECTED),
            event(4_000, CallTimelineEventType.PEER_HELD), event(18_000, CallTimelineEventType.PEER_RESUMED),
        )), incoming = false, ringMillis = null, durationSeconds = 20, ended = "local hangup", failed = false).associateBy { it.title }
        assertEquals("for 14.0 s", steps.getValue("They put the call on hold").detail)
        assertEquals(StepKind.CARE, steps.getValue("They resumed the call").kind)
    }

    @Test fun theEndIsNeverShownBeforeTheLastMark() {
        // The call's length is in whole seconds: 1.95 s counts as 1 s, which is before the mute at 2.9 s.
        val steps = timelineSteps(CallTimeline(events = listOf(event(1_000, CallTimelineEventType.CONNECTED), event(2_900, CallTimelineEventType.MUTED))),
            incoming = false, ringMillis = null, durationSeconds = 1, ended = "local hangup", failed = false)
        assertEquals("Ended", steps.last().title)
        assertEquals(steps[steps.size - 2].at, steps.last().at)
    }

    @Test fun theEndNeverReadsEarlierThanTheMarkBeforeIt() {
        fun ends(last: Long) = timelineSteps(CallTimeline(events = listOf(event(500, CallTimelineEventType.CONNECTED), event(last, CallTimelineEventType.MUTED))),
            incoming = false, ringMillis = null, durationSeconds = 20, ended = "local hangup", failed = false).takeLast(2).map { it.at }
        // Connected at 0.5 s for 20 s: the end is at 20.5 s. A mark at 20.3 s is before it, though "20 s" would read earlier.
        assertEquals(listOf("20.3 s", "20.5 s"), ends(20_300))
        // With no mark in the last part of a second, the end stays to the second.
        assertEquals("20 s", ends(19_900).last())
    }

    @Test fun aStretchThatNeverClosedRunsToTheEnd() {
        val steps = timelineSteps(CallTimeline(events = listOf(event(1_000, CallTimelineEventType.CONNECTED), event(4_000, CallTimelineEventType.HELD))),
            incoming = true, ringMillis = null, durationSeconds = 9, ended = "NETWORK_LOST".lowercase(), failed = true)
        assertEquals("Call arrived", steps.first().title)
        assertEquals("until the call ended", steps[2].detail)
        assertEquals(StepKind.CARE, steps[2].stretch)
        assertEquals(StepKind.BAD, steps.last().kind)
    }

    @Test fun packetLossGetsADotWhereItBeginsAtItsWorstAndWhereItClears() {
        fun sample(at: Long, down: Double) = CallSample(at, uplinkLossPercent = 0.0, downlinkLossPercent = down)
        val steps = timelineSteps(CallTimeline(
            events = listOf(event(1_000, CallTimelineEventType.CONNECTED), event(22_000, CallTimelineEventType.MUTED), event(30_000, CallTimelineEventType.UNMUTED)),
            samples = listOf(sample(5_000, 1.0), sample(10_000, 0.5), sample(15_000, 8.0), sample(20_000, 18.0), sample(25_000, 12.0), sample(35_000, 0.0)),
        ), incoming = false, ringMillis = null, durationSeconds = 40, ended = null, failed = false)
        assertEquals(listOf("Call started", "Connected", "Loss began", "Loss rose to 18%", "Muted", "Unmuted", "Loss cleared", "Ended"), steps.map { it.title })
        assertEquals("8%", steps[2].detail)
        assertEquals("receiving, the worst moment", steps[3].detail)
        // Nothing sampled before the connect, then clean, then amber and red while it lasted, then clean again.
        assertEquals(listOf(ValueTone.PLAIN, ValueTone.GOOD, ValueTone.FAIR, ValueTone.BAD, ValueTone.BAD, ValueTone.PLAIN, ValueTone.GOOD, ValueTone.PLAIN), steps.map { it.loss })
        // The mute still colours the line.
        assertEquals(StepKind.CARE, steps[4].stretch)
    }

    @Test fun oneLossySampleIsOneDot() {
        val steps = timelineSteps(CallTimeline(events = listOf(event(1_000, CallTimelineEventType.CONNECTED)),
            samples = listOf(CallSample(5_000, downlinkLossPercent = 12.0), CallSample(10_000, downlinkLossPercent = 0.0))),
            incoming = false, ringMillis = null, durationSeconds = 20, ended = null, failed = false)
        assertEquals(listOf("Call started", "Connected", "Loss began", "Loss cleared", "Ended"), steps.map { it.title })
        // It began at its worst, so the one dot says both.
        assertEquals("12% receiving, the worst moment", steps[2].detail)
        assertEquals(StepKind.BAD, steps[2].kind)
    }

    @Test fun theProvidersNumbersAreCutShortForTheScreenOnly() {
        val shown = buildJsonObject { put("mos_average", 3.8020833333); put("frozen_millis", 530); put("agora_call_id", "1.23456") }.shortNumbers()
        assertEquals(buildJsonObject { put("mos_average", 3.8); put("frozen_millis", 530); put("agora_call_id", "1.23456") }, shown)
    }

    @Test fun cleanLossGetsNoDotOfItsOwn() {
        val steps = timelineSteps(CallTimeline(events = listOf(event(1_000, CallTimelineEventType.CONNECTED)), samples = listOf(CallSample(5_000, uplinkLossPercent = 1.0))),
            incoming = false, ringMillis = null, durationSeconds = 10, ended = null, failed = false)
        assertEquals(listOf("Call started", "Connected", "Ended"), steps.map { it.title })
    }

    @Test fun eachProviderKeyGetsItsMeaningAndAnUnknownOneGetsNone() {
        val keys = providerKeys(buildJsonObject { put("sfu", "sfu-made-up"); put("mos_average", 4.2); put("something_new", 1) })
        assertEquals(listOf("sfu", "mos_average", "something_new"), keys.map { it.first })
        assertTrue("audio server" in assertNotNull(keys[0].second))
        assertNotNull(keys[1].second)
        assertNull(keys[2].second)
        assertTrue(providerKeys(null).isEmpty())
    }

    @Test fun anUnusualMomentSaysItsNumberAndHowLongItLasted() {
        val steps = timelineSteps(
            CallTimeline(events = listOf(
                CallTimelineEvent(0, CallTimelineEventType.RINGING), CallTimelineEvent(9_000, CallTimelineEventType.CONNECTED),
                CallTimelineEvent(9_000, CallTimelineEventType.SLOW_CONNECT, value = 6_200.0),
                CallTimelineEvent(20_000, CallTimelineEventType.HIGH_LOSS, value = 12.0),
                CallTimelineEvent(26_000, CallTimelineEventType.LOSS_NORMAL, value = 31.5),
                CallTimelineEvent(30_000, CallTimelineEventType.NO_AUDIO_ARRIVING),
            )),
            incoming = false, ringMillis = null, durationSeconds = 30, ended = "local hangup", failed = false,
        ).associateBy { it.title }
        assertEquals("6.2 s after the answer", steps.getValue("Slow to connect").detail)
        assertEquals("12% · for 6.0 s", steps.getValue("High loss").detail); assertEquals(StepKind.BAD, steps.getValue("High loss").kind)
        assertEquals("worst 31.5%", steps.getValue("Loss back to normal").detail); assertEquals(StepKind.GOOD, steps.getValue("Loss back to normal").kind)
        assertEquals("until the call ended", steps.getValue("No sound arriving").detail)
    }
}
