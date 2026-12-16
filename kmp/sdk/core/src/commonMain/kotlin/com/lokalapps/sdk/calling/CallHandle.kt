package com.lokalapps.sdk.calling

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject

/**
 * One call, made or received, on any provider. The app controls the call only through this.
 *
 * [state] holds everything about the call right now. Commands are grouped by device or feature.
 * Features every provider supports are non-null. Optional features will be nullable properties with a
 * default of null (and a nullable field in [CallState]): null means unsupported, and existing
 * implementations keep compiling.
 *
 * The SDK creates handles; apps may implement these interfaces in their own tests.
 */
public interface CallHandle {
    public val context: CallContext
    public val callId: String get() = context.callId
    public val state: StateFlow<CallState>
    public val microphone: CallMicrophone
    public val audio: CallAudio
    /**
     * Who is calling, for an incoming call's ringing screen: the same name and photo the SDK shows when the call
     * rings in the background. It can change while the call rings, when the backend's ring push arrives after the
     * call. Empty for an outgoing call: your app knows whom it called.
     */
    public val caller: StateFlow<Caller> get() = NO_CALLER

    public suspend fun accept(): CommandResult
    public suspend fun reject(): CommandResult
    /** Ends the call. On an incoming call that is still ringing, this declines it, like [reject]. */
    public suspend fun hangup(): CommandResult
}

/**
 * Who is calling, as your backend wants it shown. [name]: the ring push's `title`, else the invitation's (the
 * caller's call data `title`), else your app's `setCallerName`, else the call metadata's `caller_name`; null when
 * none gives one. [imageUrl]: the caller's photo (https only), from the ring push's `image_url`, else the
 * invitation's. On an outgoing call's request, how the other phone should show you.
 */
public data class Caller(val name: String? = null, val imageUrl: String? = null)

private val NO_CALLER: StateFlow<Caller> = MutableStateFlow(Caller())

/**
 * Local microphone commands. The setting is [CallState.microphoneMuted].
 * Works from ringing on, outgoing or incoming; a choice made before audio starts applies once it does.
 */
public interface CallMicrophone {
    public suspend fun setMuted(muted: Boolean): CommandResult
    public suspend fun toggle(): CommandResult
}

/**
 * Where the call's sound plays. [CallState.audioDevices] lists where it can play, and [CallState.audioRoute]
 * where it plays now. With two choices (the earpiece and the speaker), a speaker on/off button is enough.
 * With more, for example earbuds too, show the list and tick [CallState.audioRoute].
 * Works from ringing on, outgoing or incoming; a choice made before audio starts applies once it does.
 */
public interface CallAudio {
    /**
     * Plays the sound on [route], one of [CallState.audioDevices], and shows it in [CallState.audioRoute] at once.
     * Picking the route already chosen changes nothing, so a quick second tap is harmless.
     */
    public suspend fun select(route: AudioRoute): CommandResult
}

/** Identity and opaque data for one call, exposed by its handle and events. */
public data class CallContext(
    /**
     * Your backend's ID for this call: from the request, or from the incoming invitation.
     * Required, fresh for every attempt, and the same on both phones. The call's only ID.
     */
    val callId: String,
    val call: Call,
    /**
     * Whether this phone made the call or received it. Fixed for the call's life, so a screen opened mid-call (for
     * example after Answer on Android's call notification) knows which it is once the phase has moved on.
     */
    val direction: CallDirection,
    /**
     * Free-form data the caller attached to the request. It travels with the invitation, so the
     * receiver sees it too. The provider carries it unchanged and nobody verifies it: treat it as a
     * hint for the ringing screen, and ask your backend with [callId] for anything you rely on.
     */
    val metadata: JsonObject? = null,
    /** What the call carries: from the call data when you call, from the invitation or ring push when you're called. */
    val callType: CallType = CallType.AUDIO,
)

/** Whether this phone made a call or received it. */
public enum class CallDirection {
    /** Another phone called this one. [CallHandle.caller] says who. */
    INCOMING,
    /** This phone called with `LokalCallingSdk.call`. [CallHandle.caller] stays empty: your app knows whom it called. */
    OUTGOING,
}

/** Everything about the call right now. Settings keep their last value after the call ends. */
public data class CallState(
    val status: CallStatus = CallStatus.Idle,
    /** Whether the local microphone is muted. Starts unmuted. */
    val microphoneMuted: Boolean = false,
    /**
     * Where the call's sound plays, or will play once the audio starts. From ringing on it's the route the call
     * starts on ([CallingOptions.startOnSpeaker]), and [CallAudio.select] changes it at once. Once the audio plays,
     * the provider's reports keep it true: for example BLUETOOTH when earbuds take the sound, and back to the speaker
     * when they leave, if the speaker was chosen. Keeps its last value after the call ends.
     */
    val audioRoute: AudioRoute = AudioRoute.EARPIECE,
    /**
     * Where the call's sound can play now, one entry per route, for example the earpiece, the speaker and
     * "OnePlus Buds 3". Updated as headsets come and go. Listed from ringing on, so a wired headset shows before
     * the call is answered. Never empty during a call: until the provider lists the phone's devices (never on iOS,
     * for now), it's the earpiece and the speaker.
     * Pass a route to [CallAudio.select].
     */
    val audioDevices: List<AudioDevice> = emptyList(),
    /**
     * When the call first reached IN_CALL, in epoch milliseconds; null until then. A reconnect doesn't change it.
     * Show the call's clock from it with your own timer. The final duration is in [CallingEvent.CallEnded].
     */
    val connectedAtMillis: Long? = null,
    /** What the other phone is doing, when it says. */
    val peer: PeerStatus = PeerStatus.NONE,
    /**
     * Audio is on hold for another call or a microphone interruption: no audio either way, and the peer is told.
     * It resumes when the interruption ends. There's no time limit; either side can still hang up.
     */
    val onHold: Boolean = false,
    /** Native incoming-call UI owns presentation, including a pending report. Hide the app's ringing screen until this clears. */
    val systemIncomingCallVisible: Boolean = false,
)

/** What the other phone is doing, as it reports it. One at a time; the screen shows it in one line. */
public enum class PeerStatus {
    /** Nothing to show, or the other phone hasn't said. */
    NONE,
    /** A call this phone made: the other phone is ringing, so show "Ringing…" instead of "Calling…". Stays NONE if it never says so. */
    RINGING,
    /**
     * While the phase is RECONNECTING: the other phone lost its connection, and the call waits for it. NONE when
     * this phone is the one reconnecting, or both are. It wins over ON_HOLD while it lasts.
     */
    RECONNECTING,
    /** The other phone put its audio on hold for another call or a microphone interruption. */
    ON_HOLD,
}

/** Where a call's sound plays. */
public enum class AudioRoute {
    /** The phone's earpiece, held to the ear. */
    EARPIECE,
    /** The phone's loudspeaker. */
    SPEAKER,
    /** A wired headset or headphones. */
    WIRED_HEADSET,
    /** A Bluetooth headset or earbuds. */
    BLUETOOTH,
    /** A USB audio device or headset. */
    USB,
    /** Anything else, such as HDMI or AirPlay. */
    OTHER,
}

/** One place a call's sound can play. */
public data class AudioDevice(
    val route: AudioRoute,
    /** The device's own name, such as "OnePlus Buds 3". Null for the earpiece and the speaker, and when the OS gives none. */
    val name: String? = null,
)

/** Lifecycle alternatives carry only the information that belongs to that status. */
public sealed interface CallStatus {
    public data object Idle : CallStatus
    public data class Ongoing(val phase: CallPhase) : CallStatus
    public data class Ended(val reason: CallEndReason) : CallStatus
    public data class Failed(val error: CallingError) : CallStatus
}

public enum class CallPhase {
    PREPARING, OUTGOING, INCOMING, CONNECTING, IN_CALL,
    /** The call's connection dropped and the provider is retrying. Returns to IN_CALL or fails with CONNECTION_LOST. */
    RECONNECTING,
}
/** Common non-error outcomes. Providers map only reasons they can establish; technical failures use CallingError. */
public enum class CallEndReason {
    LOCAL_HANGUP,
    /** The other side ended the call: they hung up, or their app shut the SDK down. */
    REMOTE_HANGUP,
    DECLINED, BUSY, NO_ANSWER, CANCELLED,
    /** The other side couldn't be reached, for example because their app is offline. */
    UNREACHABLE,
    /** Someone else answered: your backend rang several people for this call, and another one picked up. A cancel push says so. */
    ANSWERED_ELSEWHERE,
    /**
     * Your backend didn't allow this call to be answered. When the user accepts, the SDK asks the app's
     * [CallStepHandler], which asks your backend. Your backend said no: for example, the booking was already closed, or
     * the caller was in another call. The call ends on both phones with this reason: the one that accepted, and the
     * caller's. With [CallStepMode.PARALLEL] it may have connected for a moment before the answer came; with
     * [CallStepMode.SEQUENTIAL] it never connects.
     */
    REFUSED,
    /**
     * Your backend ended the call for its own reasons: for example, the caller's balance ran out, or a moderator
     * stopped the call. Your backend sends an end message to both phones, and each phone that gets it ends the call
     * with this reason. A phone that misses the message, because it's offline for example, is removed from the call
     * by your backend instead, and ends another way.
     */
    ENDED_BY_SERVER,
    /** This app shut the SDK down with `shutdown()`. Never the other side's. */
    DISPOSED,
    /** The attempt ended without enough information to establish a more specific reason. */
    UNKNOWN,
}

/** Provider-owned data. Core routes it without interpreting its schema. */
public data class Call(val provider: CallingProvider, val providerData: JsonObject)
