package com.lokalapps.sdk.calling.demo.presentation

import com.lokalapps.sdk.calling.AudioRoute
import com.lokalapps.sdk.calling.CallMeasure
import com.lokalapps.sdk.calling.CallPhase
import com.lokalapps.sdk.calling.CallQuality
import com.lokalapps.sdk.calling.PeerStatus
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiveCallLogTest {
    @Test fun aCallThisPhoneMadeTellsItsSetupTimes() {
        val log = LiveCallLog()
        log.add(LiveMoment(CallPhase.OUTGOING), now = 1_000)
        log.add(LiveMoment(CallPhase.OUTGOING, peer = PeerStatus.RINGING), now = 1_400)
        val told = log.add(LiveMoment(CallPhase.IN_CALL), now = 4_000)
        assertEquals(400, told.timeToRingMillis); assertEquals(3_000, told.timeToConnectMillis)
        assertEquals(listOf("Call started", "Their phone rings", "Connected"), told.entries.map { it.text })
        assertEquals(listOf(0L, 400L, 3_000L), told.entries.map { it.atMillis })
    }

    @Test fun aCallThatCameInHasNoTimeToRing() {
        val log = LiveCallLog()
        log.add(LiveMoment(CallPhase.INCOMING), now = 0)
        val told = log.add(LiveMoment(CallPhase.IN_CALL), now = 2_000)
        assertNull(told.timeToRingMillis); assertEquals(2_000, told.timeToConnectMillis)
        assertEquals("Call came in", told.entries.first().text)
    }

    @Test fun aReconnectIsCountedWithItsTimeWhileItLastsAndAfter() {
        val log = LiveCallLog()
        log.add(LiveMoment(CallPhase.IN_CALL), now = 0)
        log.add(LiveMoment(CallPhase.RECONNECTING, peer = PeerStatus.RECONNECTING), now = 10_000)
        // A change that isn't the phase, during the reconnect: the time still counts up.
        val during = log.add(LiveMoment(CallPhase.RECONNECTING, peer = PeerStatus.RECONNECTING, muted = true), now = 12_000)
        assertEquals(1, during.reconnects); assertEquals(2_000, during.reconnectMillis)
        val after = log.add(LiveMoment(CallPhase.IN_CALL, muted = true), now = 13_500)
        assertEquals(1, after.reconnects); assertEquals(3_500, after.reconnectMillis)
        assertTrue(after.entries.any { it.text == "They are reconnecting" && it.bad })
        assertEquals("Connection is back after 3.5 s", after.entries.last().text)
        // Connected is said once: coming back is not a second connect.
        assertEquals(0, after.timeToConnectMillis)
    }

    @Test fun theReconnectTimeCountsUpWithNoStateChange() {
        val log = LiveCallLog()
        assertEquals(LiveLog(), log.at(now = 500))
        log.add(LiveMoment(CallPhase.IN_CALL), now = 0)
        val started = log.add(LiveMoment(CallPhase.RECONNECTING), now = 10_000)
        assertEquals(0, started.reconnectMillis)
        val later = log.at(now = 11_000)
        assertEquals(1_000, later.reconnectMillis)
        assertEquals(4_000, log.at(now = 14_000).reconnectMillis)
        // Reading the log adds no line and counts no second reconnect.
        assertEquals(started.entries, later.entries); assertEquals(1, later.reconnects)
        val after = log.add(LiveMoment(CallPhase.IN_CALL), now = 15_500)
        assertEquals(5_500, after.reconnectMillis)
        assertEquals("Connection is back after 5.5 s", after.entries.last().text)
        // Outside a reconnect the time stands still.
        assertEquals(5_500, log.at(now = 20_000).reconnectMillis)
    }

    @Test fun mutesHoldsAndRouteChangesAreCountedAndANewCallStartsClean() {
        val log = LiveCallLog()
        log.add(LiveMoment(CallPhase.IN_CALL), now = 0)
        log.add(LiveMoment(CallPhase.IN_CALL, muted = true), now = 1_000)
        log.add(LiveMoment(CallPhase.IN_CALL), now = 2_000)
        log.add(LiveMoment(CallPhase.IN_CALL, held = true), now = 3_000)
        val told = log.add(LiveMoment(CallPhase.IN_CALL, held = true, route = AudioRoute.SPEAKER), now = 4_000)
        assertEquals(1, told.mutes); assertEquals(1, told.holds); assertEquals(1, told.routeChanges); assertEquals(AudioRoute.SPEAKER, told.route)
        assertEquals(listOf("Connected", "Muted", "Unmuted", "On hold", "Sound moved to speaker"), told.entries.drop(1).map { it.text })
        assertTrue(log.reset().entries.isEmpty())
        assertEquals(listOf("Call started", "Connected"), log.add(LiveMoment(CallPhase.IN_CALL), now = 9_000).entries.map { it.text })
    }

    @Test fun theOtherPersonsHoldIsToldWhenItBeginsAndWhenItEnds() {
        val log = LiveCallLog()
        log.add(LiveMoment(CallPhase.IN_CALL), now = 0)
        log.add(LiveMoment(CallPhase.IN_CALL, peer = PeerStatus.ON_HOLD), now = 1_000)
        val told = log.add(LiveMoment(CallPhase.IN_CALL), now = 4_000)
        assertEquals(listOf("They put the call on hold", "They took the call off hold"), told.entries.takeLast(2).map { it.text })
    }

    @Test fun theFactsSayTheAverageAndTheWorstAndMarkWhatIsBad() {
        val facts = liveFacts(
            LiveLog(timeToConnectMillis = 1_800, reconnects = 2, reconnectMillis = 4_200, route = AudioRoute.EARPIECE),
            CallQuality(
                roundTripMillis = CallMeasure(45.0, 120.0, 40.0), downlinkLossPercent = CallMeasure(2.0, 14.0, 0.0),
                sendKbps = 28.0, receiveKbps = 15.5, bytesSent = 140_000, bytesReceived = 2_400_000,
            ),
        ).associateBy { it.label }
        assertEquals("1.8 s", facts.getValue("Time to connect").value)
        assertEquals("2 · 4.2 s in all", facts.getValue("Reconnects").value); assertTrue(facts.getValue("Reconnects").bad)
        assertEquals("45 ms · worst 120 ms", facts.getValue("Delay").value)
        assertTrue(facts.getValue("Receiving loss").bad)
        assertEquals("28 up · 15.5 down, kbps", facts.getValue("Average bitrate").value)
        assertEquals("140 KB up · 2.4 MB down", facts.getValue("Data so far").value)
        // Not measured, so not shown.
        assertNull(facts["Sending loss"]); assertNull(facts["Time to ring"])
    }

    @Test fun theProvidersOwnNumbersComeWithTheirMeanings() {
        val numbers = liveProviderNumbers(buildJsonObject { put("jitter_millis", 6.54321); put("relayed", false); put("made_up_key", 1) })
        assertEquals(listOf("jitter_millis", "relayed", "made_up_key"), numbers.map { it.key })
        assertEquals("6.54", numbers[0].value); assertEquals("false", numbers[1].value)
        assertTrue(numbers[0].meaning.orEmpty().isNotEmpty()); assertNull(numbers[2].meaning)
        assertTrue(liveProviderNumbers(null).isEmpty())
    }
}
