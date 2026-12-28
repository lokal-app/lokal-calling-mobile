package com.lokalapps.sdk.calling.demo.presentation

import com.lokalapps.sdk.calling.AudioRoute
import com.lokalapps.sdk.calling.CallPhase
import com.lokalapps.sdk.calling.CallQuality
import com.lokalapps.sdk.calling.CallQualityNote
import com.lokalapps.sdk.calling.NetworkQuality
import com.lokalapps.sdk.calling.PeerStatus
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What the call's state says at one moment. */
internal data class LiveMoment(
    val phase: CallPhase?, val peer: PeerStatus = PeerStatus.NONE, val muted: Boolean = false, val held: Boolean = false,
    val route: AudioRoute = AudioRoute.EARPIECE,
)

/** One line of the live call log. [atMillis] counts from when the app first saw the call. */
internal data class LogEntry(val atMillis: Long, val text: String, val bad: Boolean = false)

/** The call in progress as its state changes told it: the log, the setup times and the counts so far. */
internal data class LiveLog(
    val entries: List<LogEntry> = emptyList(),
    /** From the call's start here to the other phone ringing. Null for a call that came in, and until it rings. */
    val timeToRingMillis: Long? = null,
    /** From the call's start here to its sound connecting. Null until then. */
    val timeToConnectMillis: Long? = null,
    val reconnects: Int = 0,
    /** Time spent reconnecting, with the stretch still going on. */
    val reconnectMillis: Long = 0,
    val mutes: Int = 0,
    val holds: Int = 0,
    val route: AudioRoute? = null,
    val routeChanges: Int = 0,
)

/**
 * Keeps a [LiveLog] from the call's state changes. The SDK gives its own timeline only with the summary, after the
 * call, so during the call the app keeps one.
 */
internal class LiveCallLog {
    private var before: LiveMoment? = null
    private var startedAt = 0L
    private var reconnectingSince: Long? = null
    private var reconnectedMillis = 0L
    private var log = LiveLog()

    /** A new call starts clean. */
    fun reset(): LiveLog { before = null; reconnectingSince = null; reconnectedMillis = 0; log = LiveLog(); return log }

    /** Adds what [moment] changed at [now]. */
    fun add(moment: LiveMoment, now: Long): LiveLog {
        val was = before
        if (was == null) startedAt = now
        val at = now - startedAt
        val added = mutableListOf<LogEntry>()
        fun say(text: String, bad: Boolean = false) { added += LogEntry(at, text, bad) }
        var next = log
        if (was == null) say(if (moment.phase == CallPhase.INCOMING) "Call came in" else "Call started")
        if (moment.peer == PeerStatus.RINGING && was?.peer != PeerStatus.RINGING && next.timeToRingMillis == null) {
            say("Their phone rings"); next = next.copy(timeToRingMillis = at)
        }
        if (moment.phase != was?.phase) when (moment.phase) {
            CallPhase.CONNECTING -> say("Connecting")
            CallPhase.IN_CALL -> if (next.timeToConnectMillis == null) { say("Connected"); next = next.copy(timeToConnectMillis = at) }
                else if (was?.phase == CallPhase.RECONNECTING) say("Connection is back after ${millisText(now - (reconnectingSince ?: now))}")
            CallPhase.RECONNECTING -> {
                say(if (moment.peer == PeerStatus.RECONNECTING) "They are reconnecting" else "Reconnecting", bad = true)
                next = next.copy(reconnects = next.reconnects + 1)
            }
            else -> Unit
        }
        val since = reconnectingSince
        if (moment.phase == CallPhase.RECONNECTING && since == null) reconnectingSince = now
        if (moment.phase != CallPhase.RECONNECTING && since != null) { reconnectedMillis += now - since; reconnectingSince = null }
        if (was != null && moment.muted != was.muted) { say(if (moment.muted) "Muted" else "Unmuted"); if (moment.muted) next = next.copy(mutes = next.mutes + 1) }
        if (was != null && moment.held != was.held) { say(if (moment.held) "On hold" else "Hold ended"); if (moment.held) next = next.copy(holds = next.holds + 1) }
        if (was != null && moment.peer != was.peer && moment.peer == PeerStatus.ON_HOLD) say("They put the call on hold")
        if (was?.peer == PeerStatus.ON_HOLD && moment.peer != PeerStatus.ON_HOLD && moment.phase == CallPhase.IN_CALL) say("They took the call off hold")
        if (was != null && moment.route != was.route) { say("Sound moved to ${routeText(moment.route)}"); next = next.copy(routeChanges = next.routeChanges + 1) }
        before = moment
        log = next.copy(
            entries = (next.entries + added).takeLast(MAX_ENTRIES), route = moment.route,
            reconnectMillis = reconnectedMillis + (reconnectingSince?.let { now - it } ?: 0),
        )
        return log
    }

    /** The log at [now], with nothing changed: a reconnect still going on has lasted until then. */
    fun at(now: Long): LiveLog = before?.let { add(it, now) } ?: log

    private companion object { const val MAX_ENTRIES = 200 }
}

internal fun routeText(route: AudioRoute) = route.name.lowercase().replace('_', ' ')

/** One fact of the call so far, in words. [bad] marks one worth a look. */
internal data class LiveFact(val label: String, val value: String, val bad: Boolean = false)

/** The call so far in rows: its setup, its counts, each measure's average and worst, and its totals. */
internal fun liveFacts(log: LiveLog, quality: CallQuality?): List<LiveFact> = listOfNotNull(
    log.timeToRingMillis?.let { LiveFact("Time to ring", millisText(it)) },
    log.timeToConnectMillis?.let { LiveFact("Time to connect", millisText(it)) },
    LiveFact("Reconnects", countAndTime(log.reconnects, log.reconnectMillis), bad = log.reconnects > 0),
    LiveFact("Mutes · holds", "${log.mutes} · ${log.holds}"),
    log.route?.let { LiveFact("Sound plays on", routeText(it) + if (log.routeChanges > 0) " · ${log.routeChanges} ${if (log.routeChanges == 1) "change" else "changes"}" else "") },
    quality?.roundTripMillis?.let { LiveFact("Delay", "${it.average.rounded()} ms · worst ${it.worst.rounded()} ms") },
    quality?.uplinkLossPercent?.let { LiveFact("Sending loss", percentText(it), bad = it.worst >= BAD_LOSS_PERCENT) },
    quality?.downlinkLossPercent?.let { LiveFact("Receiving loss", percentText(it), bad = it.worst >= BAD_LOSS_PERCENT) },
    quality?.let { q -> listOfNotNull(q.sendKbps, q.receiveKbps).takeIf { it.size == 2 }?.let { LiveFact("Average bitrate", "${it[0].rounded()} up · ${it[1].rounded()} down, kbps") } },
    quality?.let { q -> listOfNotNull(q.bytesSent, q.bytesReceived).takeIf { it.size == 2 }?.let { LiveFact("Data so far", "${bytesText(it[0])} up · ${bytesText(it[1])} down") } },
    quality?.worstNetworkQuality?.let { LiveFact("Worst network", gradeText(it), bad = it == NetworkQuality.POOR) },
    quality?.takeIf { it.remoteAudioReceived == false }?.let { LiveFact("Their sound", "none played yet", bad = true) },
)

private const val BAD_LOSS_PERCENT = 10.0

/** Bytes as "512 B", "14.2 KB" or "3.1 MB". */
internal fun bytesText(bytes: Long): String = when {
    bytes < 1_000 -> "$bytes B"
    bytes < 1_000_000 -> "${(bytes / 1_000.0).rounded()} KB"
    else -> "${(bytes / 1_000_000.0).rounded()} MB"
}

/** What a note about the numbers means for someone reading them. A note the demo doesn't know is shown by name. */
internal fun noteText(note: CallQualityNote): String = when (note) {
    CallQualityNote.REMOTE_TALK_BY_VOLUME -> "Their talk time is a guess from volume, so noise counts as speech."
    CallQualityNote.SPEECH_BY_SERVER -> "Who speaks is the server's word, the same on both phones."
    CallQualityNote.RECEIVE_LOSS_INCLUDES_SENDER -> "Receiving loss includes what their phone lost on its way up."
    else -> note.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() } + "."
}

/** One of the provider's own numbers so far: its key, its value cut short, and what the guides say it means. */
internal data class LiveProviderNumber(val key: String, val value: String, val meaning: String?)

/** The provider's own numbers so far, one row a key. */
internal fun liveProviderNumbers(stats: JsonObject?): List<LiveProviderNumber> {
    val short = stats?.shortNumbers() as? JsonObject ?: return emptyList()
    val meanings = providerKeys(stats).toMap()
    return short.map { (key, value) -> LiveProviderNumber(key, value.plain(), meanings[key]) }
}

private fun JsonElement.plain(): String = when (this) {
    is JsonPrimitive -> content
    is JsonArray -> joinToString(", ") { it.plain() }
    else -> toString()
}
