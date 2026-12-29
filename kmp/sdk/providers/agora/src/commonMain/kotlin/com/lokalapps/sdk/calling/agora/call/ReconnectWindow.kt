package com.lokalapps.sdk.calling.agora.call

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.core.logging.Log

/**
 * The wait for a dropped connection to come back. One window covers both phones: it starts with the first
 * drop and ends once neither is reconnecting. [timing] holds when the drop started, and [timers] the
 * [TimerKind.RECONNECT] timer. The coordinator sets who is reconnecting on the call, and ends the call.
 */
internal class ReconnectWindow(private val timing: CallTiming, private val timers: CallTimers) {
    /** A connection dropped: wait up to the reconnect window, from the drop, unless already waiting. */
    fun start(callId: String, window: Long?, alreadyWaited: Long = 0) {
        if (timing.recovering) return
        window ?: return
        timing.startRecovery(alreadyWaited)
        Log.i { "Waiting up to ${window}ms for the connection to come back: callId=$callId" }
        timers.start(TimerKind.RECONNECT, (window - alreadyWaited).coerceAtLeast(0), callId)
    }

    /** Stops waiting once neither phone is reconnecting. */
    fun done(call: AgoraActiveCall?) {
        if (!timing.recovering || call?.reconnecting == true || call?.peerReconnecting == true) return
        Log.i { "The connection came back after ${timing.recoveryMillis()}ms: callId=${call?.callId}" }
        timing.recovered()
        timers.cancel(TimerKind.RECONNECT)
    }

    /** The window ran out. Returns why the call is lost, or null when [call] isn't the one that was waiting. */
    fun ranOut(call: AgoraActiveCall?, callId: String?): CallingError? =
        call?.takeIf { it.callId == callId && it.phase == CallPhase.RECONNECTING }?.let {
            CallingError(CallingErrorCode.CONNECTION_LOST,
                if (it.reconnecting) "Audio connection lost." else "The other phone lost its connection.")
        }
}
