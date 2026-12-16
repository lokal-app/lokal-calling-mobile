package com.lokalapps.sdk.calling

/** A step of a call that the app's [CallStepHandler] hears about. */
public data class CallStep(
    /** The call: its ID, provider data and metadata. */
    val call: CallContext,
    val kind: Kind,
    /** [Kind.NOT_CONNECTED] only: why the call ended, when it ended rather than failed. */
    val reason: CallEndReason? = null,
    /** [Kind.NOT_CONNECTED] only: why the call failed, when it failed. */
    val error: CallingError? = null,
) {
    public enum class Kind {
        /**
         * The user accepted the call. Tell your backend and answer: [StepAnswer.GO] lets the call go on;
         * [StepAnswer.STOP] ends it as [CallEndReason.REFUSED] on both phones. The backend's [CallStepMode] says
         * whether the SDK answers the call at once or waits for this answer first.
         */
        ACCEPT,

        /**
         * A call whose [ACCEPT] got [StepAnswer.GO] ended before both phones had audio: the join failed, the audio
         * took too long, or the other side ended it. Tell your backend, so it can close the call. The answer is
         * ignored: the call has already ended.
         */
        NOT_CONNECTED,
    }
}

/** The app's answer to a [CallStep]. */
public enum class StepAnswer { GO, STOP }

/** When the SDK answers an accepted call: with the app's [CallStepHandler], or after it. The backend's `call_step_mode`. */
public enum class CallStepMode(
    /** The value in the backend's settings. */
    public val code: String,
) {
    /**
     * The SDK answers and joins the audio at once, and asks the handler at the same time. The default. The audio
     * starts sooner, but a call the backend refuses may connect for a moment.
     */
    PARALLEL("parallel"),

    /**
     * The SDK waits for the handler's [StepAnswer.GO] before it answers. Meanwhile the call shows
     * [CallPhase.CONNECTING] here, and keeps ringing on the caller's phone. A refused call never connects.
     */
    SEQUENTIAL("sequential");

    public companion object {
        /** The mode for a backend value, or null for one this SDK doesn't know. */
        public fun fromCode(code: String): CallStepMode? = entries.firstOrNull { it.code == code }
    }
}

/**
 * The app's check of a call's steps with its backend: see [CallStep.Kind]. Set it with
 * [LokalCallingSdk.setCallStepHandler].
 *
 * The backend's `call_step_mode` ([CallStepMode]) says whether an accept waits for it.
 * A throw, or no answer within the backend's `call_step_timeout_millis` (10 s by default), fails an accepted call.
 * When the SDK stops waiting, it cancels this function: don't catch the cancellation.
 */
public fun interface CallStepHandler {
    public suspend fun onStep(step: CallStep): StepAnswer
}
