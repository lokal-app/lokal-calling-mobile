package com.lokalapps.sdk.calling.demo.presentation

import com.lokalapps.sdk.calling.CallMeasure
import com.lokalapps.sdk.calling.CallQuality
import com.lokalapps.sdk.calling.NetworkQuality
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiveStatsTest {
    @Test fun aPointHoldsTheLatestValuesAndTheBitrateSinceTheLastOne() {
        val history = LiveStatsHistory()
        history.add(CallQuality(bytesSent = 1_000, bytesReceived = 2_000), now = 0)
        val points = history.add(
            CallQuality(
                roundTripMillis = CallMeasure(50.0, 90.0, 40.0), uplinkLossPercent = CallMeasure(1.0, 5.0, 0.0),
                downlinkLossPercent = CallMeasure(2.0, 6.0, 3.0), bytesSent = 6_000, bytesReceived = 4_500,
                networkQuality = NetworkQuality.GOOD, localSpeaking = true, remoteSpeaking = false,
            ),
            now = 2_000, muted = true,
        )
        val point = points.last()
        // The latest values, not the averages.
        assertEquals(40.0, point.delayMillis); assertEquals(0.0, point.lossSending); assertEquals(3.0, point.lossReceiving)
        // 5,000 bytes in 2 s is 20 kbps; 2,500 is 10.
        assertEquals(20.0, point.kbpsUp); assertEquals(10.0, point.kbpsDown)
        assertEquals(NetworkQuality.GOOD, point.grade)
        assertTrue(point.localSpeaking && !point.remoteSpeaking && point.muted)
        // The first point has nothing to compare with.
        assertNull(points.first().kbpsUp)
    }

    @Test fun aByteCountThatStartsAgainGivesNoBitrate() {
        val history = LiveStatsHistory()
        history.add(CallQuality(bytesSent = 9_000), now = 0)
        assertNull(history.add(CallQuality(bytesSent = 500), now = 2_000).last().kbpsUp)
        assertEquals(4.0, history.add(CallQuality(bytesSent = 1_500), now = 4_000).last().kbpsUp)
    }

    @Test fun aSlowProvidersBitrateStandsBetweenItsReports() {
        val history = LiveStatsHistory()
        // Stream on Android renews its counts every ten seconds; the demo reads every two.
        history.add(CallQuality(bytesReceived = 0), now = 0)
        for (t in 2_000L..8_000L step 2_000) assertNull(history.add(CallQuality(bytesReceived = 0), now = t).last().kbpsDown)
        assertEquals(16.0, history.add(CallQuality(bytesReceived = 20_000), now = 10_000).last().kbpsDown)
        val between = history.add(CallQuality(bytesReceived = 20_000), now = 14_000).last()
        assertEquals(16.0, between.kbpsDown); assertTrue(!between.noSoundArriving)
    }

    @Test fun aStallIsNotTakenForTheProvidersPace() {
        val rate = Rate()
        rate.at(0, 0); rate.at(2_000, 2_000)
        // Nothing for 20 s, then bytes again: the pace is still 2 s.
        assertEquals(0.0, rate.at(2_000, 6_000))
        rate.at(4_000, 22_000)
        // So the next stall shows after 3 s, not after 30.
        assertEquals(0.0, rate.at(4_000, 25_500))
    }

    @Test fun nothingArrivingIsMarkedAndItsLossIsNotDrawn() {
        val history = LiveStatsHistory()
        fun at(bytes: Long, now: Long, held: Boolean = false) =
            history.add(CallQuality(bytesReceived = bytes, downlinkLossPercent = CallMeasure(1.0, 2.0, 1.5)), now, held = held).last()
        at(0, 0); at(5_000, 2_000)
        val flowing = at(10_000, 4_000)
        assertEquals(1.5, flowing.lossReceiving); assertTrue(!flowing.noSoundArriving)
        // The other phone dropped: the count stands still. One late report is no alarm.
        assertTrue(!at(10_000, 6_000).noSoundArriving)
        val gone = at(10_000, 8_000)
        assertTrue(gone.noSoundArriving); assertEquals(0.0, gone.kbpsDown); assertNull(gone.lossReceiving)
        // On hold nothing is played here, so it is no fault.
        assertTrue(!at(10_000, 10_000, held = true).noSoundArriving)
        // It came back.
        val back = at(15_000, 12_000)
        assertTrue(!back.noSoundArriving); assertEquals(1.5, back.lossReceiving)
    }

    @Test fun onlyTheWindowIsKeptAndNoCallEmptiesIt() {
        val history = LiveStatsHistory(windowMillis = 60_000)
        var points = emptyList<LivePoint>()
        for (second in 0..80 step 2) points = history.add(CallQuality(localTalkMillis = 1), now = second * 1_000L)
        assertEquals(20_000, points.first().atMillis); assertEquals(80_000, points.last().atMillis)
        assertEquals(emptyList(), history.add(null, now = 82_000))
        // The next call's first point has no bitrate from the call before.
        assertNull(history.add(CallQuality(bytesSent = 10), now = 84_000).single().kbpsUp)
    }

    @Test fun aTouchReadsTheNearestPointAndSaysHowLongAgo() {
        val points = listOf(0L, 20_000L, 40_000L, 60_000L).map { LivePoint(atMillis = it, delayMillis = it / 1000.0) }
        assertEquals(60_000, pointAt(points, 1f, 60_000)?.atMillis)
        assertEquals(0, pointAt(points, 0f, 60_000)?.atMillis)
        val middle = pointAt(points, 0.62f, 60_000)
        assertEquals(40_000, middle?.atMillis)
        assertEquals("20 s ago", agoText(points, points[2])); assertEquals("now", agoText(points, points[3]))
        assertNull(pointAt(emptyList(), 0.5f, 60_000))
        // A longer range reads further back, and says so in minutes.
        val long = listOf(0L, 185_000L, 300_000L).map { LivePoint(atMillis = it) }
        assertEquals(0, pointAt(long, 0f, LiveRange.FIVE.millis)?.atMillis)
        assertEquals("1 min 55 s ago", agoText(long, long[1]))
        assertEquals("Measuring", gradeText(null)); assertEquals("Poor", gradeText(NetworkQuality.POOR))
    }
}
