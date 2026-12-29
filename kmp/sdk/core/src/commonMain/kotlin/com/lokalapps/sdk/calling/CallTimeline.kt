package com.lokalapps.sdk.calling

/**
 * One call over time, for your own analytics: what happened when, and how the call measured every few seconds.
 * Part of [CallSummary]. Every time is in milliseconds since the call started: since `call()` was made, or since
 * it rang here.
 */
public data class CallTimeline(
    /** What happened in the call, in order. */
    val events: List<CallTimelineEvent> = emptyList(),
    /**
     * How the call measured, in order, from when the two phones were in the call. Empty when the provider measured
     * nothing. A stretch with no sample is one the provider reported nothing in, as while reconnecting.
     */
    val samples: List<CallSample> = emptyList(),
    /** The shortest time between two samples. It starts at five seconds and doubles each time a long call fills the list. */
    val sampleIntervalMillis: Long = 5_000,
    /**
     * False when the samples were left out of this copy: [samples] is then empty though the call may have measured.
     * A summary stored for the app's [CallSummaryUploader] has at most the backend's `call_summary_max_samples` of
     * them, and none by default. Always true on [LokalCallingSdk.callSummaries].
     */
    val samplesIncluded: Boolean = true,
)

/**
 * This timeline with at most [max] samples: all of them when they fit, none for 0, and otherwise [max] spread evenly
 * over the call, its first and its last among them.
 */
internal fun CallTimeline.withAtMost(max: Int): CallTimeline = when {
    max <= 0 -> copy(samples = emptyList(), samplesIncluded = false)
    samples.size <= max -> this
    max == 1 -> copy(samples = samples.take(1))
    else -> copy(samples = List(max) { samples[(it.toLong() * (samples.size - 1) / (max - 1)).toInt()] })
}

/** One thing that happened in a call, and when. */
public data class CallTimelineEvent(
    val atMillis: Long,
    val type: CallTimelineEventType,
    /** Where the sound moved to, for [CallTimelineEventType.AUDIO_ROUTE_CHANGED]. Null otherwise. */
    val audioRoute: AudioRoute? = null,
    /**
     * The number behind an unusual moment. For [CallTimelineEventType.HIGH_LOSS] and
     * [CallTimelineEventType.HIGH_DELAY] it is the value that started it, in percent or milliseconds. For
     * [CallTimelineEventType.LOSS_NORMAL] and [CallTimelineEventType.DELAY_NORMAL] it is the worst value of the
     * stretch that just ended. For [CallTimelineEventType.SLOW_CONNECT] it is the time from the answer to the
     * connection, in milliseconds. Null otherwise.
     */
    val value: Double? = null,
    /**
     * Which way the loss in [value] was, for [CallTimelineEventType.HIGH_LOSS] and
     * [CallTimelineEventType.LOSS_NORMAL]. Null otherwise.
     */
    val direction: CallLossDirection? = null,
)

/** Which way packets were lost, as this phone saw it. */
public enum class CallLossDirection {
    /** In the sound this phone sent. */
    UPLINK,
    /** In the sound this phone received. */
    DOWNLINK,
}

public enum class CallTimelineEventType {
    /** The call rang: on the other phone for an outgoing call, here for an incoming one. */
    RINGING,
    /** The user answered an incoming call here. */
    ANSWERED,
    /** The two phones were in the call. */
    CONNECTED,
    MUTED,
    UNMUTED,
    HELD,
    RESUMED,
    /**
     * The other phone put the call on hold, as it said itself: for a phone call, or because it lost its microphone.
     * Nothing arrives from it until [PEER_RESUMED], and that is no [NO_AUDIO_ARRIVING].
     */
    PEER_HELD,
    /** The other phone resumed the call. */
    PEER_RESUMED,
    /** The call lost its connection. */
    RECONNECTING,
    /** The connection came back. */
    RECONNECTED,
    AUDIO_ROUTE_CHANGED,
    /**
     * An unusual moment: packet loss, either way, reached 10%. The next six types are unusual moments too. Each
     * comes from the provider's reports, so it is as late as they are: about two seconds on Agora, up to ten on
     * Stream on Android.
     */
    HIGH_LOSS,
    /** Loss fell back under 5%. */
    LOSS_NORMAL,
    /** The round trip to the provider's server reached 400 ms. */
    HIGH_DELAY,
    /** The round trip fell back under 300 ms. */
    DELAY_NORMAL,
    /** The provider graded this phone's network as poor. */
    POOR_NETWORK,
    /** The provider's grade was good or excellent again. */
    NETWORK_RECOVERED,
    /**
     * Nothing arrived from the other person for longer than the provider's reports are apart, while the call was
     * connected and not on hold, here or on the other phone. Their phone dropped, or their sound doesn't reach the
     * provider.
     */
    NO_AUDIO_ARRIVING,
    /** Their sound arrived again. */
    AUDIO_ARRIVING,
    /**
     * An unusual moment, beside [CONNECTED]: the call took five seconds or more to connect once it was answered.
     * Its value is that time in milliseconds.
     */
    SLOW_CONNECT,
}

/**
 * A call at one moment, as its provider measured it on this phone. A field is null when the provider hadn't
 * measured it. Unlike [CallQuality]'s averages, these are the values at that moment.
 */
public data class CallSample(
    val atMillis: Long,
    val networkQuality: NetworkQuality? = null,
    /** The network delay. See [CallQuality.roundTripMillis]. */
    val roundTripMillis: Double? = null,
    val uplinkLossPercent: Double? = null,
    val downlinkLossPercent: Double? = null,
    /** The bitrate of the sound this phone sent since the provider's report before, in kilobits per second. */
    val sendKbps: Double? = null,
    /** The same for the sound it received. Zero while nothing arrives from the other person. */
    val receiveKbps: Double? = null,
    val localSpeaking: Boolean? = null,
    val remoteSpeaking: Boolean? = null,
)
