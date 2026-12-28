package com.lokalapps.sdk.calling.demo.presentation

import com.lokalapps.sdk.calling.CallPhase
import com.lokalapps.sdk.calling.CallQuality
import com.lokalapps.sdk.calling.CallStatus
import com.lokalapps.sdk.calling.LokalCallingSdk
import com.lokalapps.sdk.calling.NetworkQuality
import com.lokalapps.sdk.calling.PeerStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.TimeSource

/** The call at one moment, for the live graphs. A number is null when the provider hadn't measured it. */
internal data class LivePoint(
    /** When it was read, on the history's own clock. */
    val atMillis: Long,
    val grade: NetworkQuality? = null,
    val delayMillis: Double? = null,
    val lossSending: Double? = null,
    val lossReceiving: Double? = null,
    /** The bitrate now, from the change in bytes. */
    val kbpsUp: Double? = null,
    val kbpsDown: Double? = null,
    val localSpeaking: Boolean = false,
    val remoteSpeaking: Boolean = false,
    val muted: Boolean = false,
    val held: Boolean = false,
    val reconnecting: Boolean = false,
    /** Nothing comes from the other person: their phone dropped, or their sound doesn't reach the provider. */
    val noSoundArriving: Boolean = false,
)

/**
 * The last [windowMillis] of a call, one [LivePoint] per reading. The SDK gives only the numbers so far, so a graph
 * needs the app to keep them.
 */
internal class LiveStatsHistory(private val windowMillis: Long = LiveRange.entries.last().millis) {
    private var points = emptyList<LivePoint>()
    private val up = Rate()
    private val down = Rate()

    /** Adds what [quality] says at [now]. A null quality is no call: the history starts over. */
    fun add(quality: CallQuality?, now: Long, muted: Boolean = false, held: Boolean = false, reconnecting: Boolean = false): List<LivePoint> {
        if (quality == null) { points = emptyList(); up.reset(); down.reset(); return points }
        val kbpsDown = down.at(quality.bytesReceived, now)
        // On hold nothing is played here, so nothing arriving is no fault.
        val nothing = kbpsDown != null && kbpsDown < NO_SOUND_KBPS && !held
        val point = LivePoint(
            atMillis = now, grade = quality.networkQuality, delayMillis = quality.roundTripMillis?.latest,
            lossSending = quality.uplinkLossPercent?.latest, // With nothing arriving there is no loss to measure: the provider's last value is stale.
            lossReceiving = quality.downlinkLossPercent?.latest.takeIf { !nothing },
            kbpsUp = up.at(quality.bytesSent, now), kbpsDown = kbpsDown,
            localSpeaking = quality.localSpeaking == true, remoteSpeaking = quality.remoteSpeaking == true,
            muted = muted, held = held, reconnecting = reconnecting, noSoundArriving = nothing,
        )
        points = (points + point).filter { now - it.atMillis <= windowMillis }
        return points
    }
}

/** Below this the other person's sound isn't arriving. A silent microphone still sends about 1 kbps. */
private const val NO_SOUND_KBPS = 0.3

/**
 * A bitrate from a byte count that the provider renews at its own pace: every 2 s or so on Agora, every 10 s on
 * Stream on Android. Between two renewals the last rate stands. A count that stays the same for well over the
 * provider's pace means nothing flows.
 */
internal class Rate {
    private var bytes: Long? = null
    private var changedAt = 0L
    /** How long the count last took to change. */
    private var pace = 0L
    private var kbps: Double? = null

    fun reset() { bytes = null; kbps = null; pace = 0 }

    fun at(now: Long?, time: Long): Double? {
        val before = bytes
        when {
            now == null -> return kbps
            // The first count, or one that went down and so started afresh: nothing to compare with.
            before == null || now < before -> { bytes = now; changedAt = time; if (before != null) kbps = null }
            now > before -> {
                val millis = time - changedAt
                // After a stall the gap is the stall, not the provider's pace: the pace it had stands.
                if (millis > 0) { if (kbps != 0.0 || pace == 0L) pace = millis; kbps = (now - before) * 8.0 / millis }
                bytes = now; changedAt = time
            }
            // Before the first change the pace isn't known, so a slow provider gets its ten seconds.
            time - changedAt > (if (pace == 0L) 12_000 else maxOf(3_000, pace * 3 / 2)) -> kbps = 0.0
        }
        return kbps
    }
}

/** How much of the call the graphs show. */
internal enum class LiveRange(val label: String, val millis: Long) {
    ONE("1 min", 60_000), FIVE("5 min", 300_000), FIFTEEN("15 min", 900_000)
}

/** How long before the last point [point] was read, as "now", "22 s ago" or "3 min 5 s ago". */
internal fun agoText(points: List<LivePoint>, point: LivePoint): String {
    val seconds = ((points.lastOrNull()?.atMillis ?: point.atMillis) - point.atMillis) / 1000
    return when {
        seconds <= 0 -> "now"
        seconds < 60 -> "$seconds s ago"
        else -> "${seconds / 60} min ${seconds % 60} s ago"
    }
}

/** The point nearest to [fraction] of the way along the window that ends at the last point: 0 is its start, 1 is now. */
internal fun pointAt(points: List<LivePoint>, fraction: Float, windowMillis: Long): LivePoint? {
    val end = points.lastOrNull()?.atMillis ?: return null
    val at = end - windowMillis + (fraction.coerceIn(0f, 1f) * windowMillis).toLong()
    return points.minByOrNull { kotlin.math.abs(it.atMillis - at) }
}

/** What is wrong with the call's connection right now, in a few words, or null when it holds. */
internal fun troubleText(phase: CallPhase?, peer: PeerStatus?): String? = when {
    peer == PeerStatus.RECONNECTING -> "They are reconnecting"
    phase == CallPhase.RECONNECTING -> "Reconnecting"
    else -> null
}

/** A grade in a word, and "Measuring" before the provider gave one. */
internal fun gradeText(grade: NetworkQuality?): String = when (grade) {
    NetworkQuality.EXCELLENT -> "Excellent"
    NetworkQuality.GOOD -> "Good"
    NetworkQuality.POOR -> "Poor"
    null -> "Measuring"
}

/** The demo's reading of the call in progress, every two seconds, for the call screen's live stats. */
internal object LiveStats {
    private const val EVERY_MILLIS = 2_000L
    private const val LOG_EVERY_MILLIS = 1_000L
    private val history = LiveStatsHistory()
    private val shown = MutableStateFlow<List<LivePoint>>(emptyList())
    val points: StateFlow<List<LivePoint>> = shown.asStateFlow()
    /** The call the sheet was opened for, or null. */
    private val sheetCall = MutableStateFlow<Any?>(null)
    /** Whether the call screen shows the sheet. Kept here so the app's Back can close it. A sheet belongs to its call: it is closed for the next one. */
    val sheetOpen: Flow<Boolean> = combine(sheetCall, LokalCallingSdk.currentCall) { sheet, call -> sheet != null && sheet === call }
    fun openSheet() { sheetCall.value = LokalCallingSdk.currentCall.value }
    fun closeSheet() { sheetCall.value = null }

    private val callLog = LiveCallLog()
    private val shownLog = MutableStateFlow(LiveLog())
    /** The call in progress as its state changes told it. Empty outside a call. */
    val log: StateFlow<LiveLog> = shownLog.asStateFlow()

    /**
     * Keeps the call log from every change of the call's state, for as long as the app lives. While the call
     * reconnects, the log is also read every second, so its reconnect time counts up.
     */
    suspend fun followLog() {
        val clock = TimeSource.Monotonic.markNow()
        LokalCallingSdk.currentCall.collectLatest { call ->
            shownLog.value = callLog.reset()
            call?.state?.collectLatest { state ->
                val phase = (state.status as? CallStatus.Ongoing)?.phase ?: return@collectLatest
                val now = clock.elapsedNow().inWholeMilliseconds
                shownLog.value = callLog.add(LiveMoment(phase, state.peer, state.microphoneMuted, state.onHold, state.audioRoute), now)
                // The next state change ends this wait.
                while (phase == CallPhase.RECONNECTING) { delay(LOG_EVERY_MILLIS); shownLog.value = callLog.at(clock.elapsedNow().inWholeMilliseconds) }
            }
        }
    }

    /** Reads the SDK's numbers for as long as the app lives. */
    suspend fun follow() {
        val clock = TimeSource.Monotonic.markNow()
        var last: Any? = null
        while (true) {
            val call = LokalCallingSdk.currentCall.value
            // A new call can start between two readings: its graphs must not hold the last call's points.
            if (call !== last) { history.add(null, 0); last = call }
            val state = call?.state?.value
            val phase = (state?.status as? CallStatus.Ongoing)?.phase
            // Outside a call the SDK's value is null, which empties the history.
            shown.value = history.add(
                LokalCallingSdk.liveCallQuality.value, clock.elapsedNow().inWholeMilliseconds,
                muted = state?.microphoneMuted == true, held = state?.onHold == true, reconnecting = phase == CallPhase.RECONNECTING || state?.peer == PeerStatus.RECONNECTING,
            )
            delay(EVERY_MILLIS)
        }
    }
}
