package com.lokalapps.sdk.calling

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.json.JsonObject

/**
 * Provider SPI. Each module registers one retained handler instance at startup, as Payment gateway modules do.
 *
 * The provider owns every call it creates: setup, signaling, media, duplicate filtering, durations and outcomes.
 * Core only routes requests, applies the one-call policy and turns each [ProviderCall] into an app-facing handle.
 */
@CallingProviderApi
public interface CallingProviderHandler {
    public val provider: CallingProvider
    public val metadata: ProviderMetadata

    /** Cheap, side-effect-free check for host setup prerequisites; never initializes native clients. */
    public fun readiness(): ProviderReadiness = ProviderReadiness.Ready

    /** Login status. Available before [connect] and never initializes native clients. */
    public val connection: StateFlow<ProviderConnection>

    /**
     * The user this provider is logged in as: the ID the backend's connect data gave, as text. Null when nobody is.
     * Core writes it on each call's [CallSummary]. Read on the SDK's own thread.
     */
    public val userId: String? get() = null

    /**
     * Brings the user online from backend connect data, so calls can be made and received.
     * Returns once connected or failed. Ask [credentials] whenever fresh credentials are needed.
     * Called again while connected with the backend's latest data: apply it, keeping the user online where you can.
     * If a call in progress stops you, return [CallingErrorCode.PROVIDER_BUSY]; core calls again when the call ends.
     * [settings] are the backend's calling settings, the same for every provider: apply them to calls from now on.
     */
    public suspend fun connect(providerData: JsonObject, credentials: CredentialSource, settings: CallingSettings = CallingSettings()): CommandResult

    /** Remote invitations. Emits each invitation once, already in [CallPhase.INCOMING]. */
    public val incomingCalls: Flow<ProviderCall>

    /** Messages the app's backend sent the app through this provider, each once. Core passes each on as [BackendMessage.body]. */
    public val backendMessages: Flow<JsonObject> get() = emptyFlow()

    /**
     * IDs of pushed calls that turned out not to ring, each once. For a provider that can't ring from the push
     * alone and asks its vendor first: when the vendor says the call is over, the provider says so here. Core then
     * takes down what the platform showed for the push, such as iOS's call screen, instead of letting it ring on.
     */
    public val pushedCallsNotRinging: Flow<String> get() = emptyFlow()

    /**
     * Starts an outgoing attempt and returns it at once, in [CallPhase.PREPARING].
     * Leave PREPARING once the call request has been sent to the other side.
     * Setup continues inside the provider; any failure, including an invalid payload, arrives as
     * [ProviderCallState.Failed] on the returned call. Hanging up during setup cancels it.
     *
     * [callId] identifies this attempt on both phones; core guarantees it is not blank.
     * Carry [metadata] to the other side unchanged if the provider can, and ignore it otherwise.
     * [pushWakesCallee]: the backend wakes the callee's app with a push, so if they can't be reached at first, keep
     * ringing rather than ending UNREACHABLE (the call data's `push_wakes_callee`).
     */
    public fun startCall(
        callId: String, providerData: JsonObject, metadata: JsonObject? = null, pushWakesCallee: Boolean = true,
        /** What the call carries. Sent with the invitation, so the other phone knows. */
        callType: CallType = CallType.AUDIO,
        /** How the other phone shows this caller: the call data's `title` and `image_url`. Sent with the invitation. */
        caller: Caller = Caller(),
    ): ProviderCall

    /**
     * Whether calls created from now on start on the speaker (true) or the earpiece (false).
     * Applies to outgoing and incoming calls alike. Doesn't change a call that already exists.
     * Core sets it when the provider registers, and again whenever the app changes it. Any thread.
     */
    public fun setStartOnSpeaker(enabled: Boolean)

    /**
     * A push for one of this provider's calls. Core has checked it: the format is valid, and a ring hasn't
     * expired. [CallPushAction.RING]: ring the call as if its invitation had arrived, emitting it once on
     * [incomingCalls] even if the invitation arrives too. [CallPushAction.CANCEL]: stop ringing it. Any thread.
     */
    public fun receivePush(push: CallPush) {}

    /** Disconnects this provider. Ends its current call through that call's own state. */
    public suspend fun disconnect(): CommandResult

    /** Releases resources and ends any current call with [CallEndReason.DISPOSED]. Supersedes cleanup in progress. */
    public fun dispose()
}

@CallingProviderApi
public sealed interface ProviderReadiness {
    @CallingProviderApi
    public data object Ready : ProviderReadiness
    @CallingProviderApi
    public data class NotReady(val reasonCode: String, val reasonMessage: String) : ProviderReadiness
}

/** Given to a provider when it connects, so it can ask the host for credentials. */
@CallingProviderApi
public fun interface CredentialSource {
    /**
     * Returns the host's credentials, or null when none are available. A failure in the host's credential
     * provider also returns null instead of throwing. Cancelling the calling coroutine still cancels the request.
     */
    public suspend fun request(data: JsonObject): JsonObject?
}

/** One call attempt. The object itself is the attempt's identity. */
@CallingProviderApi
public interface ProviderCall {
    /** This attempt's identity and opaque data. Both phones see the same callId. */
    public val context: ProviderCallContext

    /**
     * Starts as Ongoing and ends exactly once in Ended or Failed, which is then retained.
     * A finished call never becomes Ongoing again, and rejects further commands with INVALID_STATE.
     */
    public val state: StateFlow<ProviderCallState>

    public suspend fun accept(): CommandResult
    public suspend fun reject(reason: RejectReason = RejectReason.DECLINED): CommandResult
    public suspend fun hangup(): CommandResult
    /** Ends the call because core decided to, such as [CallEndReason.REFUSED], and tells the other phone [reason]. */
    public suspend fun end(reason: CallEndReason): CommandResult
    /** Fails the call with [error] because core decided to, and tells the other phone, as a hang-up does. */
    public suspend fun fail(error: CallingError): CommandResult
    /** Mutes or unmutes local microphone audio. Accept it from ringing on (OUTGOING, INCOMING) and keep the choice until audio starts. */
    public suspend fun setMicrophoneMuted(muted: Boolean): CommandResult
    /**
     * Plays the sound on [route]: see [CallAudio.select]. Accept the earpiece and the speaker from ringing on
     * (OUTGOING, INCOMING) and keep the choice until audio starts; accept other routes once listed in
     * [ProviderCallState.Ongoing.audioDevices]. Report the choice in [ProviderCallState.Ongoing.audioRoute] at once.
     */
    public suspend fun selectAudioRoute(route: AudioRoute): CommandResult
    /**
     * Core is ringing this incoming call: it passed core's busy checks. Tell the caller if the provider can,
     * so the caller can show that the phone is ringing. Called once, on the SDK's dispatcher.
     */
    public fun ringing() {}
    /**
     * Puts the call on hold, or takes it off: no audio either way while held. Core calls it while the user is on
     * a phone call, from IN_CALL or RECONNECTING. A provider that can't hold keeps this default and the call carries on.
     */
    public suspend fun setOnHold(onHold: Boolean): CommandResult =
        CommandResult.Rejected(CallingError(CallingErrorCode.PROVIDER_FAILURE, "This provider can't hold calls."))
    /**
     * True when the call's microphone keeps recording while the call is on hold, because the provider can only
     * mute it. Core then doesn't take the call's own recording for another app's when it decides to resume.
     */
    public val recordsWhileOnHold: Boolean get() = false
    /**
     * How the call sounded and how its network held, for the call's [CallSummary]. Core reads it once, after the
     * call finished, so set it before [state] turns Ended or Failed. Null when the provider measured nothing.
     */
    public val quality: CallQuality? get() = null
    /**
     * The provider's own numbers for the finished call, for [CallSummary.providerStats]. The provider owns the keys
     * and says what they mean in its guide. Read with [quality]. Null when there are none.
     */
    public val providerStats: JsonObject? get() = null
    /**
     * The same numbers as [quality], so far, while the call is in progress, for [LokalCallingSdk.liveCallQuality].
     * The provider sets a new value whenever it learns something, about every two seconds at best. Null until it
     * measured something. Core follows it only until the call finishes.
     */
    public val liveQuality: StateFlow<CallQuality?> get() = NoLiveQuality
    /**
     * The same numbers as [providerStats], so far, while the call is in progress, for
     * [LokalCallingSdk.liveProviderStats]. Set with [liveQuality]. Null until there are any.
     */
    public val liveProviderStats: StateFlow<JsonObject?> get() = NoLiveStats
    // Optional features will be nullable properties with a default of null, so existing providers keep compiling.
}

/** One provider attempt's identity and opaque data. [callId] identifies the attempt on both phones. */
@CallingProviderApi
public data class ProviderCallContext(
    val callId: String,
    val providerData: JsonObject,
    /** Caller-supplied data carried with the invitation, unchanged and unverified. */
    val metadata: JsonObject? = null,
    /** What the call carries, from the invitation. */
    val callType: CallType = CallType.AUDIO,
    /** How the caller asked to be shown, from the invitation: their call data's `title` and `image_url`. */
    val caller: Caller = Caller(),
)

/** Why an incoming call is refused. Busy lets the caller's side report [CallEndReason.BUSY]. */
@CallingProviderApi
public enum class RejectReason { DECLINED, BUSY }

/** One attempt's lifecycle. Durations are whole seconds since it first entered IN_CALL; zero if it never connected. */
@CallingProviderApi
public sealed interface ProviderCallState {
    @CallingProviderApi
    public data class Ongoing(
        val phase: CallPhase,
        /** Whether local microphone audio is muted. */
        val microphoneMuted: Boolean = false,
        /** When the attempt first entered IN_CALL, in epoch milliseconds. See [CallState.connectedAtMillis]. */
        val connectedAtMillis: Long? = null,
        /** What the other phone is doing. See [PeerStatus]. */
        val peer: PeerStatus = PeerStatus.NONE,
        /** The call is on hold: see [ProviderCall.setOnHold]. */
        val onHold: Boolean = false,
        /** Where the sound plays: the chosen route until the audio starts, then the actual one. See [CallState.audioRoute]. */
        val audioRoute: AudioRoute = AudioRoute.EARPIECE,
        /** Where the sound can play now. Empty when the provider can't list devices: core then offers the earpiece and the speaker. */
        val audioDevices: List<AudioDevice> = emptyList(),
    ) : ProviderCallState

    @CallingProviderApi
    public data class Ended(val reason: CallEndReason = CallEndReason.UNKNOWN, val durationSeconds: Int = 0) : ProviderCallState

    @CallingProviderApi
    public data class Failed(val error: CallingError, val durationSeconds: Int = 0) : ProviderCallState
}

/**
 * Marks what only provider modules use: the types a provider implements and the calls that register one. Apps never
 * use these, and they may change in a minor version. The SDK's own modules opt in once, in the root build file.
 */
@RequiresOptIn(
    message = "For calling provider modules only. Apps get providers by adding the provider dependency.",
    level = RequiresOptIn.Level.ERROR,
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY)
public annotation class CallingProviderApi

/** For a provider that measures nothing during a call. */
private val NoLiveQuality: StateFlow<CallQuality?> = MutableStateFlow(null)
private val NoLiveStats: StateFlow<JsonObject?> = MutableStateFlow(null)

/**
 * How wrong a phone's clock may be when a ring's expiry is checked, in milliseconds. A clock set by hand can be a
 * minute off, and a call that never rings is worse than one that rings a little late.
 */
@CallingProviderApi
public const val RING_CLOCK_ALLOWANCE_MILLIS: Long = 60_000
