package com.lokalapps.sdk.calling.internal.telecom

import android.telecom.DisconnectCause
import com.lokalapps.sdk.calling.CallDirection
import com.lokalapps.sdk.calling.CallEndReason
import com.lokalapps.sdk.calling.CallHandle
import com.lokalapps.sdk.calling.CallPhase
import com.lokalapps.sdk.calling.CallState
import com.lokalapps.sdk.calling.CallStatus
import com.lokalapps.sdk.core.logging.Log
import kotlinx.coroutines.flow.first

/** What Telecom can be told about one call. Each returns null, or why Telecom refused. */
internal interface TelecomControl {
    suspend fun answer(): String?
    suspend fun setActive(): String?
    suspend fun setInactive(): String?
    /** [cause] is one of `DisconnectCause`'s codes. */
    suspend fun disconnect(cause: Int): String?
}

/**
 * Tells Telecom what happens to [call]: answered or connected, held and resumed, and ended. A refusal is logged and
 * the call goes on: Telecom only mirrors the call.
 */
internal class TelecomFollower(private val call: CallHandle, private val control: TelecomControl) {
    private val incoming = call.context.direction == CallDirection.INCOMING
    private var connected = false
    private var heldInTelecom = false

    /** Telecom held or resumed the call itself, so it isn't told of that change. */
    fun heldBySystem(onHold: Boolean) { heldInTelecom = onHold }

    /** Follows the call until it ends. */
    suspend fun run() { call.state.first { step(it) } }

    /** Returns whether the call has ended. */
    private suspend fun step(state: CallState): Boolean {
        val status = state.status
        if (status !is CallStatus.Ongoing) {
            tell("disconnect") { control.disconnect(telecomEndCause(status, incoming, connected)) }
            return true
        }
        if (!connected && (status.phase == CallPhase.IN_CALL || status.phase == CallPhase.RECONNECTING)) {
            connected = true
            if (incoming) tell("answer") { control.answer() } else tell("setActive") { control.setActive() }
        }
        if (connected && state.onHold != heldInTelecom) {
            // Telecom sends no resume of its own when the other call ends, so it's told of each change made here.
            heldInTelecom = state.onHold
            if (state.onHold) tell("setInactive") { control.setInactive() } else tell("setActive") { control.setActive() }
        }
        return false
    }

    private suspend fun tell(step: String, action: suspend () -> String?) {
        val refused = action()
        if (refused == null) Log.i { "Telecom told: $step, callId=${call.callId}" }
        else Log.w { "Telecom refused: $step, callId=${call.callId}, error=$refused" }
    }
}

/**
 * The cause Telecom is given for a call that ended with [status]. Telecom takes only local, remote, missed and
 * rejected. [connected] says the call was answered.
 */
internal fun telecomEndCause(status: CallStatus, incoming: Boolean, connected: Boolean): Int {
    val reason = (status as? CallStatus.Ended)?.reason ?: return DisconnectCause.REMOTE
    return when (reason) {
        CallEndReason.LOCAL_HANGUP -> if (incoming && !connected) DisconnectCause.REJECTED else DisconnectCause.LOCAL
        CallEndReason.DECLINED -> if (incoming) DisconnectCause.REJECTED else DisconnectCause.REMOTE
        CallEndReason.NO_ANSWER, CallEndReason.CANCELLED -> when {
            incoming -> DisconnectCause.MISSED
            reason == CallEndReason.CANCELLED -> DisconnectCause.LOCAL
            else -> DisconnectCause.REMOTE
        }
        CallEndReason.DISPOSED -> DisconnectCause.LOCAL
        else -> DisconnectCause.REMOTE
    }
}
