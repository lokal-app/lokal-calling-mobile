package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.calling.agora.*
import com.lokalapps.sdk.calling.agora.common.*
import com.lokalapps.sdk.calling.agora.media.*
import com.lokalapps.sdk.core.logging.Log

/**
 * Why the current call is on hold, and the wait for the microphone to come back after another call. The call is
 * held while any cause remains. The coordinator owns the call's state: [active] reads the call, [audioJoined] says
 * whether this phone has joined its audio, and [onHoldChanged] is called when the call goes on or off hold.
 */
internal class CallHolds(
    private val transport: AgoraTransport,
    private val timers: CallTimers,
    private val active: () -> AgoraActiveCall?,
    private val audioJoined: () -> Boolean,
    private val onHoldChanged: (call: AgoraActiveCall, held: Boolean) -> Unit,
) {
    /** Why the call is on hold: another call (core asks), or a taken microphone (Agora says). Empty when it isn't. */
    private val holds = mutableSetOf<HoldCause>()
    private enum class HoldCause { PHONE_CALL, MICROPHONE }
    /** True for a moment after a microphone hold was lifted without Agora's word. A microphone failure that ends the call is then reported. */
    private var microphoneSettling = false
    /** The microphone is the only cause now, and [TimerKind.MICROPHONE_HELD] is running or has fired. */
    private var microphoneOnly = false
    /** Agora's last reason for a failed microphone on this call. */
    private var lastMicrophoneReason: Int? = null
    /** Core lifted a hold for another call at least once on this call. */
    private var resumedAfterOtherCall = false

    /** Core's hold of [call] for another call, a phone call or another app's. */
    fun setOnHold(call: AgoraActiveCall, onHold: Boolean): CommandResult {
        Log.i { "${if (onHold) "Holding" else "Resuming"} the call for another call: callId=${call.callId}" }
        // On first, so the call sends sound as soon as it resumes. Agora may not start it again by itself.
        // Each resume starts its own wait, so an earlier one can't lift a hold that a later refusal set.
        timers.cancel(TimerKind.MICROPHONE_BACK)
        if (!onHold) resumedAfterOtherCall = true
        if (onHold) {
            // Held again: nothing to turn on.
        } else if (!setMicrophoneOn(call.callId, true)) {
            // The call stays on hold, without sound, until the microphone comes back or the user hangs up.
            hold(HoldCause.MICROPHONE, true)
        } else if (HoldCause.MICROPHONE in holds) {
            // Agora took the microphone back, but it doesn't always say so after it was turned off and on.
            timers.start(TimerKind.MICROPHONE_BACK, MICROPHONE_BACK_WAIT_MILLIS, call.callId)
        }
        val result = hold(HoldCause.PHONE_CALL, onHold)
        // Off while held, so Android gives the microphone to the other call's app even with this app in front.
        if (onHold && result is CommandResult.Accepted) setMicrophoneOn(call.callId, false)
        return result
    }

    /**
     * Agora says the active call's microphone failed. A busy or interrupted one holds the call. For any other
     * [reason] this returns the error the call ends with.
     */
    fun microphoneFailed(callId: String, reason: Int): CallingError? {
        lastMicrophoneReason = reason
        // A phone call takes the microphone, and Android may report that as any reason, not only busy.
        if (AgoraErrors.microphoneRecovers(reason) || HoldCause.PHONE_CALL in holds) {
            Log.i { "The microphone is busy or interrupted ($reason): callId=$callId" }
            timers.cancel(TimerKind.MICROPHONE_BACK)
            hold(HoldCause.MICROPHONE, true)
            return null
        }
        Log.w { "The microphone failed ($reason): callId=$callId" }
        // The hold was just lifted without Agora's word that the microphone was back, and it wasn't.
        if (microphoneSettling) {
            reportUnexpected("microphone_failed_after_resume", mapOf("call_id" to callId, "code" to reason.toString())) {
                "The microphone failed right after the call resumed without Agora's word: callId=$callId, reason=$reason"
            }
        }
        return AgoraErrors.localAudioFailed(reason)
    }

    /** Agora says the active call's microphone is back. */
    fun microphoneBack(callId: String) {
        if (HoldCause.MICROPHONE !in holds) return
        Log.i { "The microphone is back: callId=$callId" }
        timers.cancel(TimerKind.MICROPHONE_BACK)
        hold(HoldCause.MICROPHONE, false)
    }

    /** The wait for the microphone ran out on the active call. With no other cause left, the call resumes anyway. */
    fun microphoneWaitOver(callId: String) {
        if (holds != setOf(HoldCause.MICROPHONE)) return
        Log.i { "Agora didn't say the microphone is back; resuming the call anyway: callId=$callId" }
        // Only once the call did resume: a refused resume leaves it held, and nothing to report later.
        if (hold(HoldCause.MICROPHONE, false) is CommandResult.Accepted) {
            microphoneSettling = true
            timers.start(TimerKind.MICROPHONE_SETTLING, MICROPHONE_SETTLING_MILLIS, callId)
        }
    }

    /** The time in which a microphone failure is reported is over. */
    fun settled() { microphoneSettling = false }

    /**
     * The active call has been held for the microphone alone for a long time: no other call holds it, and it has no
     * sound. Seen on iPhones under CallKit, after the user swaps back from a held phone call.
     */
    fun microphoneHeldLong(callId: String) {
        if (holds != setOf(HoldCause.MICROPHONE)) return
        val keys = mapOf(
            "call_id" to callId, "code" to lastMicrophoneReason?.toString().orEmpty(),
            "after_other_call" to resumedAfterOtherCall.toString(),
        )
        reportUnexpected("microphone_hold_stuck", keys) {
            "The call is still held for the microphone alone: callId=$callId, reason=$lastMicrophoneReason, " +
                "afterOtherCall=$resumedAfterOtherCall"
        }
    }

    /** The call is over. */
    fun reset() {
        holds.clear(); microphoneSettling = false; microphoneOnly = false
        lastMicrophoneReason = null; resumedAfterOtherCall = false
    }

    /** Turns the microphone on or off once the audio has joined. Returns false if Agora refused. */
    private fun setMicrophoneOn(callId: String, on: Boolean): Boolean {
        if (!audioJoined()) return true
        val result = transport.setMicrophoneOn(on)
        if (result !is CommandResult.Rejected) return true
        val name = if (on) "on" else "off"
        reportUnexpected("microphone_${name}_rejected", mapOf("call_id" to callId, "code" to result.error.providerCode.orEmpty())) {
            "Couldn't turn the microphone $name: callId=$callId, error=${result.error}"
        }
        return false
    }

    /**
     * Adds or removes a [cause]. The call is held while any cause remains: no audio either way, no time limit.
     * A microphone hold keeps the microphone open, so Agora can still say when it's free. A hold for another call
     * also turns it off ([setOnHold]).
     */
    private fun hold(cause: HoldCause, on: Boolean): CommandResult {
        val call = active() ?: return CommandResult.Accepted
        val result = change(call, cause, on)
        // Each time the microphone becomes the only cause, the wait starts once. More failures don't restart it.
        val only = holds == setOf(HoldCause.MICROPHONE)
        if (only != microphoneOnly) {
            microphoneOnly = only
            if (only) timers.start(TimerKind.MICROPHONE_HELD, MICROPHONE_HELD_REPORT_MILLIS, call.callId)
            else timers.cancel(TimerKind.MICROPHONE_HELD)
        }
        return result
    }

    private fun change(call: AgoraActiveCall, cause: HoldCause, on: Boolean): CommandResult {
        if (on) holds += cause else holds -= cause
        val held = holds.isNotEmpty()
        if (held == call.onHold) return CommandResult.Accepted
        if (audioJoined()) {
            val result = transport.setOnHold(held, call.microphoneMuted)
            if (result is CommandResult.Rejected) { if (on) holds -= cause else holds += cause; return result }
        }
        Log.i { "Call ${if (held) "on hold" else "off hold"}: callId=${call.callId}, causes=$holds" }
        onHoldChanged(call, held)
        return CommandResult.Accepted
    }

    private companion object {
        /** How long a call waits, after another call ends, for Agora to say the microphone is back. Then it resumes anyway. */
        const val MICROPHONE_BACK_WAIT_MILLIS = 6_000L
        /** How long after that a microphone failure that ends the call is reported as a non-fatal. */
        const val MICROPHONE_SETTLING_MILLIS = 10_000L
        /** How long a call is held for the microphone alone before that is reported. Longer than the wait above. */
        const val MICROPHONE_HELD_REPORT_MILLIS = 8_000L
    }
}
