package com.lokalapps.sdk.calling.internal.summaries

import com.lokalapps.sdk.calling.AudioRoute
import com.lokalapps.sdk.calling.CallLossDirection
import com.lokalapps.sdk.calling.CallQuality
import com.lokalapps.sdk.calling.CallSample
import com.lokalapps.sdk.calling.CallTimeline
import com.lokalapps.sdk.calling.CallTimelineEvent
import com.lokalapps.sdk.calling.CallTimelineEventType
import com.lokalapps.sdk.calling.NetworkQuality

/**
 * Keeps one call's [CallTimeline]. Times given are the call's elapsed clock; the timeline's count from
 * [startedAt]. Both lists are bounded, so a call of any length gives a summary of a fair size. Not thread-safe:
 * the call owns it.
 */
internal class TimelineRecorder(private val startedAt: Long) {
    private val events = ArrayList<CallTimelineEvent>()
    private var samples = ArrayList<CallSample>()
    private var interval = FIRST_INTERVAL_MILLIS
    private var sampledAt: Long? = null
    /** The network numbers last given, to tell a new report from the same one given again. */
    private var numbers: List<Any?>? = null
    /** A report came that no sample holds yet. */
    private var unsampled = false
    private val sent = ByteRate()
    private val received = ByteRate()

    private var held = false
    private var peerHeld = false
    private var reconnecting = false
    private var unusual = 0
    /** The worst loss of the high stretch going on, or null outside one. The same for the delay. */
    private var highLoss: Double? = null
    /** Which way the worst loss of the stretch was. */
    private var highLossDirection: CallLossDirection? = null
    private var highDelay: Double? = null
    private var poor = false
    private var silent = false

    fun event(type: CallTimelineEventType, now: Long, route: AudioRoute? = null) {
        when (type) {
            CallTimelineEventType.HELD -> held = true
            // Nothing went either way while on hold or reconnecting. That is no silence from here on, and no slow
            // rate: both counts start again.
            CallTimelineEventType.RESUMED -> { held = false; sent.restart(); received.restart() }
            CallTimelineEventType.PEER_HELD -> peerHeld = true
            // This phone went on sending, so only the receiving count starts again.
            CallTimelineEventType.PEER_RESUMED -> { peerHeld = false; received.restart() }
            CallTimelineEventType.RECONNECTING -> reconnecting = true
            CallTimelineEventType.RECONNECTED -> { reconnecting = false; sent.restart(); received.restart() }
            else -> Unit
        }
        // A call that flaps for hours keeps its first events, which say how it began.
        if (events.size < MAX_EVENTS) events += CallTimelineEvent(now - startedAt, type, route)
    }

    /** An unusual moment. They have their own limit, so a call whose network flaps still has room for its other events. */
    fun unusual(type: CallTimelineEventType, now: Long, value: Double? = null, direction: CallLossDirection? = null) {
        if (unusual >= MAX_UNUSUAL || events.size >= MAX_EVENTS) return
        unusual++
        events += CallTimelineEvent(now - startedAt, type, value = value, direction = direction)
    }

    /**
     * Marks where the call's numbers turn unusual and where they are normal again. Each has two levels, so a number
     * that wavers around one level gives one pair of events, not many.
     */
    private fun watch(quality: CallQuality, receiveKbps: Double?, now: Long) {
        val up = quality.uplinkLossPercent?.latest
        val down = quality.downlinkLossPercent?.latest
        val loss = listOfNotNull(up, down).maxOrNull()
        // The way of the larger loss. With the same loss both ways, it says the sending side.
        val way = if (up != null && up >= (down ?: up)) CallLossDirection.UPLINK else CallLossDirection.DOWNLINK
        val lossBefore = highLoss
        if (loss != null) when {
            lossBefore == null && loss >= HIGH_LOSS_PERCENT -> {
                highLoss = loss; highLossDirection = way
                unusual(CallTimelineEventType.HIGH_LOSS, now, loss, way)
            }
            lossBefore != null && loss < NORMAL_LOSS_PERCENT -> {
                unusual(CallTimelineEventType.LOSS_NORMAL, now, lossBefore, highLossDirection)
                highLoss = null; highLossDirection = null
            }
            lossBefore != null && loss > lossBefore -> { highLoss = loss; highLossDirection = way }
        }
        val delay = quality.roundTripMillis?.latest
        val delayBefore = highDelay
        if (delay != null) when {
            delayBefore == null && delay >= HIGH_DELAY_MILLIS -> { highDelay = delay; unusual(CallTimelineEventType.HIGH_DELAY, now, delay) }
            delayBefore != null && delay < NORMAL_DELAY_MILLIS -> { highDelay = null; unusual(CallTimelineEventType.DELAY_NORMAL, now, delayBefore) }
            delayBefore != null -> highDelay = maxOf(delayBefore, delay)
        }
        val grade = quality.networkQuality
        if (grade != null && (grade == NetworkQuality.POOR) != poor) {
            poor = !poor
            unusual(if (poor) CallTimelineEventType.POOR_NETWORK else CallTimelineEventType.NETWORK_RECOVERED, now)
        }
        // On hold nothing is played here, the other phone on hold sends nothing, and a reconnect has its own events.
        val nothing = receiveKbps == 0.0 && !held && !peerHeld && !reconnecting
        if (receiveKbps != null && nothing != silent && (nothing || receiveKbps > 0.0)) {
            silent = nothing
            unusual(if (nothing) CallTimelineEventType.NO_AUDIO_ARRIVING else CallTimelineEventType.AUDIO_ARRIVING, now)
        }
    }

    /**
     * Takes [quality] as a sample, unless the last one is too recent. A provider can give the same network numbers
     * many times between its reports, as when only who speaks changed. Those wait for the next report, so a sample
     * holds the numbers of its own time. After [STALE_INTERVALS] intervals without a report, a sample is taken anyway.
     */
    fun sample(quality: CallQuality, now: Long) {
        // The rates follow every report, or a slow provider's counts would be read as silence.
        val sendKbps = sent.at(quality.bytesSent, now)
        val receiveKbps = received.at(quality.bytesReceived, now)
        watch(quality, receiveKbps, now)
        val given = listOf(quality.bytesSent, quality.bytesReceived, quality.roundTripMillis, quality.uplinkLossPercent, quality.downlinkLossPercent, quality.networkQuality)
        if (given != numbers) { numbers = given; unsampled = true }
        val since = sampledAt?.let { now - it }
        if (since != null && (since < interval || !unsampled && since < interval * STALE_INTERVALS)) return
        unsampled = false
        sampledAt = now
        samples += CallSample(
            atMillis = now - startedAt, networkQuality = quality.networkQuality,
            roundTripMillis = quality.roundTripMillis?.latest, uplinkLossPercent = quality.uplinkLossPercent?.latest,
            downlinkLossPercent = quality.downlinkLossPercent?.latest, sendKbps = sendKbps, receiveKbps = receiveKbps,
            localSpeaking = quality.localSpeaking, remoteSpeaking = quality.remoteSpeaking,
        )
        // Full: keep every other sample and take them half as often from here.
        if (samples.size >= MAX_SAMPLES) {
            samples = samples.filterIndexedTo(ArrayList()) { index, _ -> index % 2 == 0 }
            interval *= 2
        }
    }

    fun timeline() = CallTimeline(events.toList(), samples.toList(), interval)

    companion object {
        const val FIRST_INTERVAL_MILLIS = 5_000L
        const val STALE_INTERVALS = 3
        /** An hour of samples at the first interval. */
        const val MAX_SAMPLES = 720
        const val MAX_EVENTS = 500
        const val MAX_UNUSUAL = 200
        const val HIGH_LOSS_PERCENT = 10.0
        const val NORMAL_LOSS_PERCENT = 5.0
        const val HIGH_DELAY_MILLIS = 400.0
        const val NORMAL_DELAY_MILLIS = 300.0
        /** From the answer to the connection. */
        const val SLOW_CONNECT_MILLIS = 5_000L
    }
}

/**
 * A bitrate from a byte count that the provider renews at its own pace: every two seconds or so on Agora, every
 * ten on Stream on Android. Between two renewals the last rate stands. A count that stays the same for well over
 * the provider's pace means nothing flows.
 */
internal class ByteRate {
    private var bytes: Long? = null
    private var changedAt = 0L
    /** How long the count last took to change. */
    private var pace = 0L
    private var kbps: Double? = null

    /**
     * Starts afresh after a stretch in which no change was expected. The next count is only what to compare with:
     * a rate from before the stretch, or from bytes counted in it, says nothing of the time after.
     */
    fun restart() { bytes = null; kbps = null }

    fun at(now: Long?, time: Long): Double? {
        val before = bytes
        when {
            now == null -> return kbps
            // The first count, or one that went down and so started afresh: nothing to compare with.
            before == null || now < before -> { bytes = now; changedAt = time; if (before != null) kbps = null }
            now > before -> {
                val millis = time - changedAt
                if (millis > 0) { kbps = (now - before) * 8.0 / millis; pace = millis }
                bytes = now; changedAt = time
            }
            // Before the first change the pace isn't known, so a slow provider gets its ten seconds.
            time - changedAt > (if (pace == 0L) 12_000 else maxOf(3_000, pace * 3 / 2)) -> kbps = 0.0
        }
        return kbps
    }
}
