package com.lokalapps.sdk.calling

import kotlinx.serialization.json.JsonObject

public sealed interface CommandResult {
    /** Acknowledges the command; state and events report its outcome. */
    public data object Accepted : CommandResult
    /** This command failed; call failure is reported separately through state and lifecycle events. */
    public data class Rejected(val error: CallingError) : CommandResult
}

/** Common failure categories. Providers retain their specific reason in CallingError.providerCode. */
public enum class CallingErrorCode {
    /**
     * The request or provider configuration is invalid, or the app isn't set up for the microphone (Lokal Core's
     * UNAVAILABLE: Android's manifest lacks RECORD_AUDIO, or iOS lacks NSMicrophoneUsageDescription or Core's module).
     */
    INVALID_CONFIGURATION,
    /** The selected provider is not registered. */
    UNSUPPORTED_PROVIDER,
    /** The provider is included but currently cannot be used. */
    PROVIDER_UNAVAILABLE,
    /**
     * A required OS permission is missing: the user refused the prompt, or the OS won't ask any more. Offer it with
     * Lokal Core's `Permissions.request`, which shows the dialog or opens the settings page, whichever is left.
     */
    PERMISSION_REQUIRED,
    /** Local call or provider resources are occupied; remote busy is a call end reason. */
    PROVIDER_BUSY,
    /** A provider operation failed without a more specific common category. */
    PROVIDER_FAILURE,
    /** An established connection was lost. */
    CONNECTION_LOST,
    /** The same user signed in on another device, which closed this connection. Don't reconnect automatically: that signs the other device out. */
    SIGNED_IN_ELSEWHERE,
    /** Obtaining, validating or renewing credentials failed. */
    CREDENTIAL_FAILURE,
    /** An operation exceeded its deadline. */
    TIMEOUT,
    /** The provider session has closed. */
    DISPOSED,
    /** The command is invalid for the current call or session state. */
    INVALID_STATE,
}

/** Handle [code] programmatically; [message] is explanatory and [providerCode] is opaque. */
public data class CallingError(val code: CallingErrorCode, val message: String, val providerCode: String? = null)

/** App-facing lifecycle events. Subscribe before starting a call; each handle retains its identity and latest state. */
public sealed interface CallingEvent {
    public val handle: CallHandle
    public val context: CallContext get() = handle.context
    // Convenience accessors preserve event correlation without storing identity at another level.
    public val callId: String get() = context.callId
    public val call: Call get() = context.call
    public val metadata: JsonObject? get() = context.metadata

    public data class IncomingCall(override val handle: CallHandle) : CallingEvent {
        /** Who is calling, for your ringing screen: [CallHandle.caller] now. It may change while the call rings. */
        public val caller: Caller get() = handle.caller.value
    }

    /** The call request was sent to the other side, which may be ringing now. Delivery is not confirmed. */
    public data class OutgoingCall(override val handle: CallHandle) : CallingEvent

    /** Provider reports the media session connected, not proof of audible audio. */
    public data class CallConnected(override val handle: CallHandle) : CallingEvent

    public data class CallEnded(
        override val handle: CallHandle,
        val reason: CallEndReason,
        /** Whole elapsed seconds since this local attempt first entered IN_CALL; zero if it never connected. */
        val durationSeconds: Int = 0,
    ) : CallingEvent

    public data class CallFailed(
        override val handle: CallHandle,
        val error: CallingError,
        /** Whole elapsed seconds since this local attempt first entered IN_CALL; zero if it never connected. */
        val durationSeconds: Int = 0,
    ) : CallingEvent
}
