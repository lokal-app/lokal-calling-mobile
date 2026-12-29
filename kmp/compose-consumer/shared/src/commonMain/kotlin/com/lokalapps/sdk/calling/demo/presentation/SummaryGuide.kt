package com.lokalapps.sdk.calling.demo.presentation

import com.lokalapps.sdk.calling.CallDirection
import com.lokalapps.sdk.calling.CallMeasure
import com.lokalapps.sdk.calling.CallQuality
import com.lokalapps.sdk.calling.CallQualityNote
import com.lokalapps.sdk.calling.CallSample
import com.lokalapps.sdk.calling.CallSummary
import com.lokalapps.sdk.calling.CallTimeline
import com.lokalapps.sdk.calling.CallLossDirection
import com.lokalapps.sdk.calling.CallTimelineEvent
import com.lokalapps.sdk.calling.CallTimelineEventType
import com.lokalapps.sdk.calling.NetworkQuality
import kotlinx.serialization.json.JsonObject

/** How far to trust a row's value. [ESTIMATE] is any value to read with care: a guess, or one that holds more or less than its name says. */
internal enum class Trust { MEASURED, ESTIMATE, NOT_MEASURED }

/** Whether a value is good news. Only for values with a clear good and bad. */
internal enum class ValueTone { PLAIN, GOOD, FAIR, BAD }

/**
 * One value of a finished call, with what a reader needs to understand it. [field] is the SDK's name for it.
 * [what] says what it is. [how] says how it was measured on this call, when that changes how to read it.
 * [read] says which values are good. The limits in [read] are the demo's own rough guides, not a provider's.
 */
internal data class SummaryRow(
    val label: String, val value: String, val field: String, val what: String,
    val how: String? = null, val read: String? = null, val trust: Trust = Trust.MEASURED, val tone: ValueTone = ValueTone.PLAIN,
    /** The few words shown under the label when [trust] is [Trust.ESTIMATE]: why to read the value with care. */
    val caution: String = "Estimate",
)

/** A group of rows under one [title]. */
internal data class SummarySection(val title: String, val rows: List<SummaryRow>)

private const val NOT_MEASURED = "Not measured"

/** The summary in the order someone reads a call: the call, its setup, the talk, the network, the interruptions. */
internal fun CallSummary.sections(providerName: String): List<SummarySection> {
    val incoming = direction == CallDirection.INCOMING
    val q = quality
    return listOf(
        SummarySection("The call", listOf(
            SummaryRow("Provider", providerName, "provider", "The provider that carried this call. The backend picks it for each call."),
            SummaryRow("User", userId ?: "None", "userId", "This phone's user as the provider knows them: the ID the backend's connect data gave. " +
                "The backend takes a summary's user from here, not from who is signed in when it arrives."),
            SummaryRow("Direction", direction.toString().capitalized(), "direction", "Whether this phone made the call or was called."),
            SummaryRow("How it ended", error?.code?.toString() ?: endReason?.toString() ?: "No reason", if (error != null) "error" else "endReason",
                "Why the call is over: who hung up, or what went wrong.", tone = if (error != null) ValueTone.BAD else ValueTone.PLAIN),
            SummaryRow("Ended at step", endedIn.toString(), "endedIn", "The step the call was in when it ended: still being set up, ringing, connecting, or in the call."),
            SummaryRow("In call", callLength(durationSeconds), "durationSeconds", "How long the two people were connected. Zero for a call that never connected."),
        )),
        SummarySection("Setup", listOfNotNull(
            SummaryRow("Time to ring", timeToRingMillis?.let(::millisText) ?: "None", "timeToRingMillis",
                if (incoming) "From the ring push arriving to this phone ringing. None when no push came before the ring."
                else "From starting the call to the other phone ringing. None when it never rang.",
                read = "Under 2 s feels quick."),
            SummaryRow("Rang for", ringMillis?.let(::millisText) ?: "Never rang", "ringMillis", "How long the call rang before it was answered or ended."),
            SummaryRow("Time to connect", timeToConnectMillis?.let(::millisText) ?: "Never connected", "timeToConnectMillis",
                if (incoming) "From answering to both people hearing each other." else "From starting the call to both people hearing each other. It includes the ring.",
                read = if (incoming) "Under 2 s feels quick." else null),
            SummaryRow("Woken by push", if (fromPush) "Yes" else "No", "fromPush",
                "Whether the backend's push reached this phone before the call rang. No means the provider's own connection rang it first.").takeIf { incoming },
        )),
        SummarySection("Talk", talkRows(q)),
        SummarySection("Network", networkRows(q)),
        SummarySection("Interruptions", listOf(
            SummaryRow("Reconnects", countAndTime(reconnectCount, reconnectMillis), "reconnectCount, reconnectMillis",
                "How many times this call lost its connection and got it back, and the time lost in all.", read = "None is the aim.",
                tone = if (reconnectCount == 0) ValueTone.GOOD else ValueTone.FAIR),
            SummaryRow("Longest reconnect", if (reconnectCount == 0) "None" else millisText(longestReconnectMillis), "longestReconnectMillis", "The longest single wait for the connection to come back."),
            SummaryRow("Muted", countAndTime(muteCount, mutedMillis), "muteCount, mutedMillis", "How many times this phone's user muted, and for how long in all."),
            SummaryRow("On hold", countAndTime(holdCount, heldMillis), "holdCount, heldMillis", "How many times this phone put the call on hold, and for how long in all."),
            SummaryRow("Sound at the end", audioRoute.toString().capitalized() + if (audioRouteChanges == 0) "" else " · $audioRouteChanges ${if (audioRouteChanges == 1) "change" else "changes"}", "audioRoute, audioRouteChanges",
                "Where the sound played when the call ended, and how many times it moved during the call."),
        )),
    )
}

/** The talk rows, by what the quality's notes say of them. */
internal fun talkRows(q: CallQuality?): List<SummaryRow> {
    val notes = q?.notes.orEmpty()
    val byServer = CallQualityNote.SPEECH_BY_SERVER in notes
    val byVolume = CallQualityNote.REMOTE_TALK_BY_VOLUME in notes
    return listOf(
        SummaryRow("You spoke", q?.localTalkMillis?.let(::millisText) ?: NOT_MEASURED, "quality.localTalkMillis",
            "How long this phone's user spoke, in all. Not counted while muted or on hold.",
            how = if (byServer) "The provider's server said when you were speaking. It may count noise as speech." else "The provider detected speech in this phone's microphone.".takeIf { q?.localTalkMillis != null },
            trust = if (q?.localTalkMillis == null) Trust.NOT_MEASURED else Trust.MEASURED),
        SummaryRow("They spoke", q?.remoteTalkMillis?.let { theirTalkText(it, notes) } ?: NOT_MEASURED, "quality.remoteTalkMillis",
            "How long the other person spoke, as heard on this phone.",
            how = when {
                byVolume -> "A guess. This provider gives only the other person's volume, so any sound above a fixed level counts, noise too. For the true number, read \"You spoke\" in the other phone's summary of this call."
                byServer -> "The provider's server said when they were speaking, so both phones agree. It may count noise as speech."
                else -> null
            },
            trust = when { q?.remoteTalkMillis == null -> Trust.NOT_MEASURED; byVolume -> Trust.ESTIMATE; else -> Trust.MEASURED }),
        SummaryRow("Their sound arrived", q?.remoteAudioReceived?.let { if (it) "Yes" else "No" } ?: NOT_MEASURED, "quality.remoteAudioReceived",
            "Whether any sound from the other person reached this phone.", read = "No on a connected call means this phone heard nothing.",
            trust = if (q?.remoteAudioReceived == null) Trust.NOT_MEASURED else Trust.MEASURED,
            tone = when (q?.remoteAudioReceived) { true -> ValueTone.GOOD; false -> ValueTone.BAD; null -> ValueTone.PLAIN }),
    )
}

/** The network rows, by what the quality's notes say of them. */
internal fun networkRows(q: CallQuality?): List<SummaryRow> {
    val notes = q?.notes.orEmpty()
    val withSender = CallQualityNote.RECEIVE_LOSS_INCLUDES_SENDER in notes
    val bytesEarly = CallQualityNote.BYTES_UP_TO_LAST_REPORT in notes
    fun trust(value: Any?) = if (value == null) Trust.NOT_MEASURED else Trust.MEASURED
    val lossRead = "Under 3% is fine. Over 10% you hear gaps."
    return listOf(
        SummaryRow("Loss sending", q?.uplinkLossPercent?.let(::percentText) ?: NOT_MEASURED, "quality.uplinkLossPercent",
            "How much of the sound this phone sent was lost on the way to the provider's server. The average, then the worst moment.",
            how = "Not sampled while this phone is muted or on hold: nothing is sent then.".takeIf { q?.uplinkLossPercent != null },
            read = lossRead, trust = trust(q?.uplinkLossPercent), tone = lossTone(q?.uplinkLossPercent)),
        SummaryRow("Loss receiving", q?.downlinkLossPercent?.let(::percentText) ?: NOT_MEASURED, "quality.downlinkLossPercent",
            "How much of the sound sent to this phone was lost on the way. The average, then the worst moment.",
            how = if (withSender) "On this provider it includes what the other phone lost on its way to the server. So a bad number here can be the other person's network, not this phone's." else null,
            read = lossRead, trust = when { q?.downlinkLossPercent == null -> Trust.NOT_MEASURED; withSender -> Trust.ESTIMATE; else -> Trust.MEASURED }, tone = lossTone(q?.downlinkLossPercent),
            caution = "With their network"),
        SummaryRow("Network delay", q?.roundTripMillis?.let { "${it.average.rounded()} ms · worst ${it.worst.rounded()} ms" } ?: NOT_MEASURED, "quality.roundTripMillis",
            "The delay between this phone and the provider's server, not to the other phone. The average, then the worst moment.",
            read = "Under 150 ms is fine. Over 300 ms people talk over each other.", trust = trust(q?.roundTripMillis),
            tone = q?.roundTripMillis?.let { if (it.average < 150) ValueTone.GOOD else if (it.average < 300) ValueTone.FAIR else ValueTone.BAD } ?: ValueTone.PLAIN),
        SummaryRow("Network at worst", q?.worstNetworkQuality?.toString()?.capitalized() ?: NOT_MEASURED, "quality.worstNetworkQuality",
            "The worst grade the provider gave this phone's network during the call: Excellent, Good or Poor.", trust = trust(q?.worstNetworkQuality),
            tone = when (q?.worstNetworkQuality) { NetworkQuality.EXCELLENT -> ValueTone.GOOD; NetworkQuality.GOOD -> ValueTone.FAIR; NetworkQuality.POOR -> ValueTone.BAD; null -> ValueTone.PLAIN }),
        SummaryRow("Bitrate", q?.sendKbps?.let { up -> q.receiveKbps?.let { "${up.rounded()} kbps up · ${it.rounded()} down" } } ?: NOT_MEASURED, "quality.sendKbps, quality.receiveKbps",
            "The average size of the sound sent and received each second. A silent microphone sends very little.",
            read = "Near zero received means no sound came from the other person.", trust = trust(q?.sendKbps?.let { q.receiveKbps })),
        SummaryRow("Bytes", q?.bytesSent?.let { up -> q.bytesReceived?.let { "$up up · $it down" } } ?: NOT_MEASURED, "quality.bytesSent, quality.bytesReceived",
            "The bytes of sound this phone sent and received in the whole call.",
            how = if (bytesEarly) "Too low on this call: the totals stop at the provider's last report, some seconds before the call ended. The bitrate is right." else null,
            trust = when { q?.bytesSent == null || q.bytesReceived == null -> Trust.NOT_MEASURED; bytesEarly -> Trust.ESTIMATE; else -> Trust.MEASURED }, caution = "Stops early"),
    )
}

private fun lossTone(loss: CallMeasure?) = when {
    loss == null -> ValueTone.PLAIN
    loss.average < 3 -> ValueTone.GOOD
    loss.average < 10 -> ValueTone.FAIR
    else -> ValueTone.BAD
}

/** What a step of the timeline is: plain, good news, something to note, or trouble. */
internal enum class StepKind { PLAIN, GOOD, CARE, BAD }

/**
 * One dot on the summary's timeline. [at] is the time since the call started, as text. [stretch] colours the line from
 * this dot to the next: the call was muted, on hold or reconnecting then. [loss] grades the packet loss sampled
 * between this dot and the next, and is plain when nothing was sampled there.
 */
internal data class TimelineStep(
    val at: String, val title: String, val detail: String? = null, val kind: StepKind = StepKind.PLAIN,
    val stretch: StepKind? = null, val loss: ValueTone = ValueTone.PLAIN,
)

internal fun CallSummary.timelineSteps() = timelineSteps(
    timeline, direction == CallDirection.INCOMING, ringMillis, durationSeconds,
    ended = (error?.code?.toString() ?: endReason?.toString())?.lowercase()?.replace('_', ' '), failed = error != null,
)

private val closing = mapOf(
    CallTimelineEventType.MUTED to CallTimelineEventType.UNMUTED,
    CallTimelineEventType.HELD to CallTimelineEventType.RESUMED,
    CallTimelineEventType.PEER_HELD to CallTimelineEventType.PEER_RESUMED,
    CallTimelineEventType.RECONNECTING to CallTimelineEventType.RECONNECTED,
    CallTimelineEventType.HIGH_LOSS to CallTimelineEventType.LOSS_NORMAL,
    CallTimelineEventType.HIGH_DELAY to CallTimelineEventType.DELAY_NORMAL,
    CallTimelineEventType.POOR_NETWORK to CallTimelineEventType.NETWORK_RECOVERED,
    CallTimelineEventType.NO_AUDIO_ARRIVING to CallTimelineEventType.AUDIO_ARRIVING,
)

/** The pairs that colour the line between them: muted, on hold, reconnecting. An unusual moment has its dots, not a colour. */
private val colouring = closing.filterKeys { it == CallTimelineEventType.MUTED || it == CallTimelineEventType.HELD || it == CallTimelineEventType.RECONNECTING }

/** The other phone's hold, in the demo's words. */
private val peerTitles = mapOf(CallTimelineEventType.PEER_HELD to "They put the call on hold", CallTimelineEventType.PEER_RESUMED to "They resumed the call")

/** The SDK's unusual moments, in the demo's words. The ones that end a stretch are good news. */
private val unusualTitles = mapOf(
    CallTimelineEventType.HIGH_LOSS to "High loss", CallTimelineEventType.LOSS_NORMAL to "Loss back to normal",
    CallTimelineEventType.HIGH_DELAY to "High delay", CallTimelineEventType.DELAY_NORMAL to "Delay back to normal",
    CallTimelineEventType.POOR_NETWORK to "Poor network", CallTimelineEventType.NETWORK_RECOVERED to "Network recovered",
    CallTimelineEventType.NO_AUDIO_ARRIVING to "No sound arriving", CallTimelineEventType.AUDIO_ARRIVING to "Sound arriving again",
    CallTimelineEventType.SLOW_CONNECT to "Slow to connect",
)

/** Which way a loss mark's loss was, in words, or nothing when it doesn't say. */
private fun CallTimelineEvent.wayText(): String = when (direction) {
    CallLossDirection.UPLINK -> " sending"
    CallLossDirection.DOWNLINK -> " receiving"
    null -> ""
}

/** The number behind an unusual moment, in words, or null when it has none. */
private fun CallTimelineEvent.valueText(): String? = value?.let {
    when (type) {
        CallTimelineEventType.HIGH_LOSS -> "${it.rounded()}%${wayText()}"
        CallTimelineEventType.LOSS_NORMAL -> "worst ${it.rounded()}%${wayText()}"
        CallTimelineEventType.HIGH_DELAY -> "${it.rounded()} ms"
        CallTimelineEventType.DELAY_NORMAL -> "worst ${it.rounded()} ms"
        CallTimelineEventType.SLOW_CONNECT -> "${millisText(it.toLong())} after the answer"
        else -> null
    }
}

private const val LOSS_BEGAN = "Loss began"

private class Mark(val at: Long?, val step: TimelineStep, val type: CallTimelineEventType? = null)

private fun CallSample.loss(): Double? = listOfNotNull(uplinkLossPercent, downlinkLossPercent).maxOrNull()

private fun lossTone(percent: Double?) = when {
    percent == null -> ValueTone.PLAIN
    percent < 3 -> ValueTone.GOOD
    percent < 10 -> ValueTone.FAIR
    else -> ValueTone.BAD
}

/**
 * The call's events in order, from its start to its end. Among them are where packet loss began and cleared, at
 * 3%, and its worst moment. The end's time is worked out from the connect time and the call's length, so it is to the second.
 */
internal fun timelineSteps(
    timeline: CallTimeline, incoming: Boolean, ringMillis: Long?, durationSeconds: Int, ended: String?, failed: Boolean,
): List<TimelineStep> {
    val events = timeline.events.sortedBy { it.atMillis }
    val marks = mutableListOf(Mark(0, TimelineStep(millisText(0), if (incoming) "Call arrived" else "Call started")))
    events.forEachIndexed { index, event ->
        val ends = closing[event.type]
        val detail = when {
            ends != null -> listOfNotNull(
                event.valueText(),
                events.drop(index + 1).firstOrNull { it.type == ends }?.let { "for ${millisText(it.atMillis - event.atMillis)}" } ?: "until the call ended",
            ).joinToString(" · ")
            event.type in unusualTitles -> event.valueText()
            event.type == CallTimelineEventType.AUDIO_ROUTE_CHANGED -> event.audioRoute?.let { "to ${it.toString().lowercase()}" }
            event.type == CallTimelineEventType.RINGING -> ringMillis?.let { "rang for ${millisText(it)}" }
            else -> null
        }
        val kind = when (event.type) {
            CallTimelineEventType.CONNECTED, CallTimelineEventType.RECONNECTED, CallTimelineEventType.LOSS_NORMAL, CallTimelineEventType.DELAY_NORMAL,
            CallTimelineEventType.NETWORK_RECOVERED, CallTimelineEventType.AUDIO_ARRIVING -> StepKind.GOOD
            CallTimelineEventType.HIGH_LOSS, CallTimelineEventType.HIGH_DELAY, CallTimelineEventType.POOR_NETWORK, CallTimelineEventType.NO_AUDIO_ARRIVING,
            CallTimelineEventType.SLOW_CONNECT -> StepKind.BAD
            CallTimelineEventType.MUTED, CallTimelineEventType.UNMUTED, CallTimelineEventType.HELD, CallTimelineEventType.RESUMED,
            CallTimelineEventType.PEER_HELD, CallTimelineEventType.PEER_RESUMED -> StepKind.CARE
            CallTimelineEventType.RECONNECTING -> StepKind.BAD
            else -> StepKind.PLAIN
        }
        val title = unusualTitles[event.type] ?: peerTitles[event.type] ?: if (event.type == CallTimelineEventType.AUDIO_ROUTE_CHANGED) "Sound moved" else event.type.toString().replace('_', ' ').capitalized()
        marks += Mark(event.atMillis, TimelineStep(millisText(event.atMillis), title, detail, kind), event.type)
    }
    // A dot where loss begins and where it clears, so the strip changes colour there and not at the nearest event.
    var lossy = false
    timeline.samples.sortedBy { it.atMillis }.forEach { sample ->
        val loss = sample.loss() ?: return@forEach
        if (loss >= 3 != lossy) {
            lossy = !lossy
            marks += Mark(sample.atMillis, if (lossy) TimelineStep(millisText(sample.atMillis), LOSS_BEGAN, "${loss.rounded()}%", StepKind.CARE)
                else TimelineStep(millisText(sample.atMillis), "Loss cleared", null, StepKind.GOOD))
        }
    }
    // The worst moment gets a dot too. Where loss began at its worst, that one dot says both.
    timeline.samples.maxByOrNull { it.loss() ?: 0.0 }?.let { worst ->
        val loss = worst.loss() ?: return@let
        if (loss < 3) return@let
        val way = if ((worst.uplinkLossPercent ?: 0.0) >= (worst.downlinkLossPercent ?: 0.0)) "sending" else "receiving"
        val kind = if (loss < 10) StepKind.CARE else StepKind.BAD
        val began = marks.indexOfFirst { it.at == worst.atMillis && it.step.title == LOSS_BEGAN }
        if (began >= 0) marks[began] = Mark(worst.atMillis, marks[began].step.copy(detail = "${loss.rounded()}% $way, the worst moment", kind = kind))
        else marks += Mark(worst.atMillis, TimelineStep(millisText(worst.atMillis), "Loss rose to ${loss.rounded()}%", "$way, the worst moment", kind))
    }
    val byLength = events.firstOrNull { it.type == CallTimelineEventType.CONNECTED }?.let { it.atMillis + durationSeconds * 1_000L }
    marks.sortBy { it.at ?: Long.MAX_VALUE }
    // The call's length is in whole seconds, so it can end before the last mark. The end is never shown as earlier.
    val lastAt = marks.mapNotNull { it.at }.maxOrNull()
    val late = byLength != null && lastAt != null && lastAt > byLength
    val endAt = if (late) lastAt else byLength
    // Cut to the second, the end can read earlier than a mark in its last part of a second: 20 s after 20.3 s. It is
    // then written as the marks are, to a tenth. The "In call" row keeps the whole seconds.
    val exact = late || (endAt != null && lastAt != null && endAt / 1_000 * 1_000 < lastAt)
    val endText = endAt?.let { if (exact) millisText(it) else callLength((it / 1_000).toInt()) }.orEmpty()
    marks += Mark(endAt, TimelineStep(endText, "Ended", ended, if (failed) StepKind.BAD else StepKind.PLAIN))
    val open = mutableSetOf<CallTimelineEventType>()
    return marks.mapIndexed { index, mark ->
        mark.type?.let { type -> if (type in colouring) open += type else colouring.entries.firstOrNull { it.value == type }?.let { open -= it.key } }
        val next = marks.getOrNull(index + 1) ?: return@mapIndexed mark.step
        val stretch = when {
            CallTimelineEventType.RECONNECTING in open -> StepKind.BAD
            open.isNotEmpty() -> StepKind.CARE
            else -> null
        }
        val from = mark.at; val to = next.at ?: Long.MAX_VALUE
        val loss = if (from == null) null else timeline.samples.filter { it.atMillis in from until to }.mapNotNull { it.loss() }.maxOrNull()
        mark.step.copy(stretch = stretch, loss = lossTone(loss))
    }
}

/** What each key of a provider's own numbers means, as the Agora and Stream guides say it. */
private val providerKeyMeanings = mapOf(
    "agora_call_id" to "Agora's own ID for the call, which its console and its support know it by.",
    "mos_average" to "Agora's score for the other person's sound, from 1 to 5, on average. Above 4 is excellent; below 3 is poor.",
    "mos_worst" to "The worst of Agora's scores for the other person's sound, from 1 to 5.",
    "frozen_millis" to "How long the other person's sound was frozen, in all.",
    "end_to_end_delay_millis" to "The average time from the other person's microphone to this phone's speaker.",
    "audio_loss_percent" to "The average loss of the other person's sound as heard, after Agora's repairs.",
    "jitter_buffer_delay_millis" to "The average delay Agora added to smooth the sound.",
    "worst_network_grade" to "Agora's worst grade for this phone's network, from 1 (excellent) to 6 (down).",
    "frozen_percent" to "The share of the time the other person's sound was stuck, as Agora last reported it.",
    "poor_sound_reasons" to "Why Agora found the other person's sound poor at any time: their_network, own_network, weak_signal, wifi_and_bluetooth.",
    "network_delay_millis" to "The average delay of the other person's sound on the network alone.",
    "network_changes" to "How many times the kind of network changed during the call.",
    "gateway_round_trip_millis" to "The average round trip to the phone's own router.",
    "cpu_app_percent" to "How much of the phone's processor the app used, on average and at most.",
    "cpu_app_percent_worst" to "How much of the phone's processor the app used, on average and at most.",
    "cpu_total_percent" to "How busy the phone's processor was in all, on average and at most.",
    "cpu_total_percent_worst" to "How busy the phone's processor was in all, on average and at most.",
    "memory_app_percent" to "The average share of the phone's memory the app used.",
    "memory_app_megabytes" to "How much memory the app used, on average.",
    "memory_app_megabytes_worst" to "The most memory the app used at one time.",
    "memory_total_percent" to "How full the phone's memory was in all, on average.",
    "send_codec" to "Agora's own number for the codec this phone sent its sound with.",
    "send_sample_rate" to "The sample rate of the sound this phone sent, in hertz.",
    "audio_device_delay_millis" to "The average delay in this phone's own microphone and speaker.",
    "first_audio_millis" to "How long after joining the call this phone first played the other person's sound.",
    "session_id" to "Stream's own ID for this phone's part in the call, which its dashboard knows it by.",
    "sfu" to "Stream's audio server the call ran on: its address on Android, its name on iOS.",
    "jitter_millis" to "How unevenly the other person's sound arrived, on average.",
    "jitter_millis_worst" to "How unevenly the other person's sound arrived, at its worst.",
    "stats_reports" to "How many reports the network numbers come from.",
    "call_session_id" to "Stream's own ID for the call's session, which its dashboard and its call reports know the call by.",
    "sfus" to "Every audio server this phone used in the call, in order. More than one means the call moved.",
    "sfu_count" to "How many audio servers this phone used in the call.",
    "max_participants" to "The most people in the call at once, as this phone saw it, its own user included.",
    "relayed" to "Whether this phone's sound went through a relay (TURN) at any time.",
    "relay_protocol" to "The protocol to that relay: udp, tcp or tls.",
    "network_type" to "The phone's kind of network, as the provider names it: wifi, cellular, 4g and so on.",
    "concealed_audio_percent" to "How much of the other person's sound WebRTC made up, because its packets were lost or late.",
    "concealment_events" to "How many times the phone made up sound for the other person's lost or late sound.",
    "jitter_buffer_millis" to "The average delay WebRTC added to smooth the sound.",
)

/** The keys of a provider's own numbers, each with its meaning, or with null when the guides don't list it. */
internal fun providerKeys(stats: JsonObject?): List<Pair<String, String?>> = stats?.keys.orEmpty().map { it to providerKeyMeanings[it] }

private fun String.capitalized() = lowercase().replaceFirstChar { it.uppercase() }
