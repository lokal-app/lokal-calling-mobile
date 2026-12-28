package com.lokalapps.sdk.calling.demo.presentation

import com.lokalapps.sdk.calling.NetworkQuality
import com.lokalapps.sdk.calling.CallQuality
import com.lokalapps.sdk.calling.CallQualityNote
import com.lokalapps.sdk.calling.CallMeasure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CallSummaryViewTest {
    private fun view(ring: Long? = 471, connect: Long? = 13_228, reconnects: Int = 0, reconnectMillis: Long = 0, seconds: Int = 9,
        endReason: String? = "LOCAL_HANGUP", error: SummaryError? = null) =
        summaryView("Stream", "OUTGOING", "call-1", ring, connect, reconnects, reconnectMillis, seconds, endReason, error)

    @Test fun aConnectedCallShowsItsLengthAndHowItEnded() {
        val view = view()
        assertEquals(SummaryOutcome.ENDED, view.outcome)
        assertEquals("Call ended · 9 s", view.title)
        assertEquals("Stream · Outgoing · LOCAL_HANGUP", view.subtitle)
        assertEquals(listOf("471 ms", "13.2 s", "9 s", "0"), view.facts.map { it.value })
        assertNull(view.error)
    }

    @Test fun aCallThatNeverConnectedSaysSo() {
        val view = view(connect = null, seconds = 0, endReason = "NO_ANSWER")
        assertEquals(SummaryOutcome.NOT_CONNECTED, view.outcome)
        assertEquals("Call not connected", view.title)
        assertEquals("Stream · Outgoing · NO_ANSWER", view.subtitle)
        assertEquals("Never connected", view.facts[1].value)
    }

    @Test fun aFailedCallShowsItsErrorEvenIfItConnected() {
        val error = SummaryError("PROVIDER_UNAVAILABLE", "Stream is offline.", null)
        for (connect in listOf<Long?>(null, 2_000)) {
            val view = view(connect = connect, endReason = null, error = error)
            assertEquals(SummaryOutcome.FAILED, view.outcome)
            assertEquals("Call failed", view.title)
            assertEquals("Stream · Outgoing · PROVIDER_UNAVAILABLE", view.subtitle)
            assertEquals(error, view.error)
        }
    }

    @Test fun aCallThatNeverRangAndReconnectedShowsBoth() {
        val view = view(ring = null, reconnects = 2, reconnectMillis = 3_440)
        assertEquals("None", view.facts[0].value)
        assertEquals("2 · 3.4 s in all", view.facts[3].value)
    }

    @Test fun moreFactsFollowTheFourMainOnesAndACountReadsWithItsTime() {
        val view = summaryView("Stream", "INCOMING", "call-1", 100, 900, 0, 0, 9, "REMOTE_HANGUP", null, more = listOf(SummaryFact("Muted", countAndTime(2, 3_500))))
        assertEquals(listOf("Time to ring", "Time to connect", "In call", "Reconnects", "Muted"), view.facts.map { it.label })
        assertEquals("2 · 3.5 s in all", view.facts.last().value)
        assertEquals("0", countAndTime(0, 0))
    }

    @Test fun timesReadInTheUnitThatFits() {
        assertEquals("0 s", callLength(0))
        assertEquals("59 s", callLength(59))
        assertEquals("2 min 5 s", callLength(125))
        assertEquals("999 ms", millisText(999))
        assertEquals("1.0 s", millisText(1_000))
        assertEquals("13.2 s", millisText(13_228))
        assertEquals("2.0 s", millisText(1_960))
    }

    @Test fun theOtherPersonsTalkTimeIsMarkedWhereItIsAGuess() {
        fun spoke(vararg notes: CallQualityNote) = qualityFacts(CallQuality(remoteTalkMillis = 16_800, notes = notes.toSet())).single { it.label == "They spoke" }.value
        val exact = spoke()
        assertEquals("About $exact, by volume", spoke(CallQualityNote.REMOTE_TALK_BY_VOLUME))
        assertEquals("$exact, as the server heard it", spoke(CallQualityNote.SPEECH_BY_SERVER))
    }

    @Test fun lossReceivingSaysWhenItHoldsTheOtherPhonesNetworkToo() {
        val loss = CallMeasure(2.0, 5.0)
        assertEquals(1, qualityFacts(CallQuality(downlinkLossPercent = loss)).count { it.label == "Loss receiving" })
        assertEquals(1, qualityFacts(CallQuality(downlinkLossPercent = loss, notes = setOf(CallQualityNote.RECEIVE_LOSS_INCLUDES_SENDER))).count { it.label == "Loss receiving, with their network" })
    }

    @Test fun whatTheProviderMeasuredIsShownAndWhatItDidNotIsLeftOut() {
        assertEquals(emptyList(), qualityFacts(null))
        val facts = qualityFacts(CallQuality(
            localTalkMillis = 4_200, remoteAudioReceived = false, uplinkLossPercent = CallMeasure(1.5, 7.0),
            roundTripMillis = CallMeasure(61.26, 80.0), sendKbps = 20.0, worstNetworkQuality = NetworkQuality.POOR,
        ))
        assertEquals(listOf(
            SummaryFact("You spoke", "4.2 s"), SummaryFact("Their sound arrived", "No"), SummaryFact("Loss sending", "1.5% · worst 7%"),
            SummaryFact("Network delay", "61.3 ms · worst 80 ms"), SummaryFact("Network at worst", "Poor"),
        ), facts)
    }

    @Test fun numbersRoundToOneDecimalPlace() {
        assertEquals("0", 0.0.rounded()); assertEquals("0.3", 0.34.rounded()); assertEquals("7", 6.96.rounded()); assertEquals("12.5", 12.5.rounded())
    }
}
