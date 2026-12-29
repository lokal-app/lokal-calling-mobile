package com.lokalapps.sdk.calling

import com.lokalapps.sdk.calling.internal.summaries.json
import kotlinx.serialization.json.JsonObject

/**
 * One finished call in numbers, for your own analytics: which provider carried it, how long each step took and how
 * it ended. The SDK sends one per call, after the call's last event: see [LokalCallingSdk.callSummaries]. Lengths
 * of time are measured on this phone, on a clock that never jumps. The two epoch times use the phone's own clock,
 * which the user can change. A call turned away before it rang, as busy, gets none.
 */
@ConsistentCopyVisibility
public data class CallSummary internal constructor(
    val callId: String,
    /** The provider that carried the call, for its whole life. */
    val provider: CallingProvider,
    val direction: CallDirection,
    /**
     * How long the call took to ring. Outgoing: from `call()` until the call was sent to the other phone, which
     * includes the microphone prompt and waiting for the provider to connect. Incoming: from the call's ring push
     * until it rang here. Null when it never rang, or when an incoming call came with no push before it.
     */
    val timeToRingMillis: Long?,
    /**
     * How long the call took to connect. Outgoing: from `call()` until the two phones were in the call. Incoming:
     * from the user's answer until then. Null when it never connected.
     */
    val timeToConnectMillis: Long?,
    /** How many times the call lost its connection and showed [CallPhase.RECONNECTING]. */
    val reconnectCount: Int,
    /** How long the call spent in [CallPhase.RECONNECTING], in all. */
    val reconnectMillis: Long,
    /** Whole seconds in the call, from the provider. Zero if it never connected. */
    val durationSeconds: Int,
    /** Why the call ended, or null when it failed. */
    val endReason: CallEndReason?,
    /** Why the call failed, with the provider's own code if it gave one, or null when it ended. */
    val error: CallingError?,
    /**
     * How long the call rang. Outgoing: from when it was sent to the other phone until they answered, or until it
     * ended unanswered. Incoming: from when it rang here until the user answered, or until it ended unanswered.
     * Null when it never rang.
     */
    val ringMillis: Long?,
    /** The step the call was at when it ended or failed: for example [CallPhase.OUTGOING] for one nobody answered. */
    val endedIn: CallPhase,
    /** How many times the microphone was muted while the two phones were in the call. A call that connects muted counts once. */
    val muteCount: Int,
    /** How long the microphone was muted while the two phones were in the call, in all. */
    val mutedMillis: Long,
    /** How many times the call was put on hold, as when a phone call comes in. */
    val holdCount: Int,
    /** How long the call was on hold, in all. */
    val heldMillis: Long,
    /** Where the sound played when the call ended. */
    val audioRoute: AudioRoute,
    /** How many times the sound moved while the two phones were in the call, as from the earpiece to the speaker, by the user or by a headset. */
    val audioRouteChanges: Int,
    /** The longest single time in [CallPhase.RECONNECTING]. Zero if the call never lost its connection. */
    val longestReconnectMillis: Long,
    /** Whether a ring push came before this incoming call. False for an outgoing call. */
    val fromPush: Boolean,
    /** When the call started, by the phone's own clock, in milliseconds since 1970: when `call()` was made, or when it rang here. */
    val startedAtEpochMillis: Long,
    /** When the call ended or failed, by the phone's own clock, in milliseconds since 1970. */
    val endedAtEpochMillis: Long,
    /** How the call sounded and how its network held, from the provider. Null when the provider measured nothing. */
    val quality: CallQuality?,
    /**
     * The provider's own numbers for this call, which other providers may not have. The keys belong to the provider:
     * its guide lists them. Null when there are none.
     */
    val providerStats: JsonObject?,
    /** What happened in the call and when, and how it measured every few seconds. */
    val timeline: CallTimeline = CallTimeline(),
    /**
     * This phone's user in the call: their ID with the call's [provider], as the backend's connect data gave it, as
     * text. So your backend can tell whose summary it is from the summary alone. Null when the provider didn't say.
     */
    val userId: String? = null,
) {
    /** Whether the two phones were ever in the call. */
    val connected: Boolean get() = timeToConnectMillis != null

    /**
     * The summary as JSON text, with snake_case keys, for an app's analytics. It has every field, the timeline's
     * events and samples included, after `schema_version`, `sdk_version` and `platform`. A value the call did not
     * measure is null; a sample leaves it out instead. An event keeps what it carries beyond `at_millis` and `type`
     * in `data`: `audio_route`, `percent` or `worst_percent`, `millis` or `worst_millis`, and `direction`. Numbers with a fraction are rounded to two
     * decimals. The React Native package gives JS this same JSON.
     */
    public fun toJson(): String = json().toString()
}
