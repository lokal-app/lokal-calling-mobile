package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.summaries.json

/**
 * How one call sounded and how its network held, as the call's provider measured it on this phone. A finished
 * call's quality is part of its [CallSummary]. [LokalCallingSdk.liveCallQuality] holds the quality so far of the
 * call in progress. Every provider fills the same fields, each from its own numbers, so they compare across providers only
 * roughly. A field is null when the provider couldn't measure it, as on a call too short for its first report.
 */
public data class CallQuality(
    /** How long this phone's user spoke, in all. Not counted while muted or on hold. */
    val localTalkMillis: Long? = null,
    /**
     * How long the other person spoke, as heard here, in all. An estimate on a provider that gives only their
     * volume, where noise counts too: the provider's guide says. Their own phone's [localTalkMillis] is the better
     * number.
     */
    val remoteTalkMillis: Long? = null,
    /** Whether any sound from the other person arrived. False on a call that connected means this phone heard nothing. */
    val remoteAudioReceived: Boolean? = null,
    /** How much of what this phone sent was lost on the way, in percent. */
    val uplinkLossPercent: CallMeasure? = null,
    /** How much of what was sent to this phone was lost on the way, in percent. */
    val downlinkLossPercent: CallMeasure? = null,
    /**
     * The network delay, in milliseconds. A round trip where the provider measures one; otherwise the delay from
     * this phone to the provider's server. The provider's guide says which.
     */
    val roundTripMillis: CallMeasure? = null,
    /** The average bitrate of the sound this phone sent, in kilobits per second. */
    val sendKbps: Double? = null,
    /** The average bitrate of the sound this phone received, in kilobits per second. */
    val receiveKbps: Double? = null,
    /** Bytes of sound this phone sent. */
    val bytesSent: Long? = null,
    /** Bytes of sound this phone received. */
    val bytesReceived: Long? = null,
    /** The worst grade the provider gave this phone's network during the call. */
    val worstNetworkQuality: NetworkQuality? = null,
    /** The grade the provider last gave this phone's network. */
    val networkQuality: NetworkQuality? = null,
    /** Whether this phone's user is speaking now. Only during the call: null in a [CallSummary]. */
    val localSpeaking: Boolean? = null,
    /** Whether the other person is speaking now. Only during the call: null in a [CallSummary]. */
    val remoteSpeaking: Boolean? = null,
    /** How some of these numbers were measured, where that changes how to read them. Empty when nothing needs saying. */
    val notes: Set<CallQualityNote> = emptySet(),
) {
    /**
     * The quality as JSON text, with snake_case keys, as it is inside [CallSummary.toJson]. A summary's quality
     * leaves out `local_speaking` and `remote_speaking`, which say who is speaking now.
     */
    public fun toJson(): String = json().toString()
}

/**
 * A fact about how a provider measured a call's [CallQuality], for code that reads the numbers. The provider's
 * guide explains each. More may be added, so treat one you don't know as nothing.
 */
public enum class CallQualityNote {
    /**
     * [CallQuality.remoteTalkMillis] and [CallQuality.remoteSpeaking] come from the other person's volume alone, so
     * noise counts as speech. Don't rely on them: use the other phone's own [CallQuality.localTalkMillis].
     */
    REMOTE_TALK_BY_VOLUME,
    /**
     * Who speaks is what the provider's server says, for both people. The two phones agree, but the server may
     * count noise as speech.
     */
    SPEECH_BY_SERVER,
    /**
     * [CallQuality.downlinkLossPercent] includes what the other phone lost on its way to the provider's server, so
     * it isn't this phone's network alone.
     */
    RECEIVE_LOSS_INCLUDES_SENDER,
    /**
     * [CallQuality.bytesSent] and [CallQuality.bytesReceived] stop at the provider's last report, some seconds
     * before the call ended, so they are too low. The bitrates are right: they are averaged up to that report.
     * Only in a [CallSummary].
     */
    BYTES_UP_TO_LAST_REPORT,
}

/**
 * One number measured many times during a call: its average, the worst value seen, and the [latest] one, which
 * during a call is its value now.
 */
public data class CallMeasure(val average: Double, val worst: Double, val latest: Double = average)

/** A provider's grade for a phone's network, from worst to best. */
public enum class NetworkQuality { POOR, GOOD, EXCELLENT }
