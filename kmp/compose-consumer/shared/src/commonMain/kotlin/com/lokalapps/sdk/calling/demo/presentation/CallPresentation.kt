package com.lokalapps.sdk.calling.demo.presentation

import com.lokalapps.sdk.calling.demo.providers.DemoProviders
import com.lokalapps.sdk.calling.demo.sdk.*

import com.lokalapps.sdk.calling.*

/** The status line under the screen for the current call, or for the connection when there's no call. */
internal fun CallState.displayMessage(connection: ProviderConnection): String = when (val status = status) {
    is CallStatus.Failed -> status.error.message
    is CallStatus.Ongoing -> if (status.phase == CallPhase.PREPARING) "Preparing call…" else "Audio calls use this device's setup."
    is CallStatus.Ended -> when (status.reason) {
        CallEndReason.NO_ANSWER -> "No answer."
        CallEndReason.DECLINED -> "Call declined."
        CallEndReason.BUSY -> "Partner is busy."
        CallEndReason.UNREACHABLE -> "Partner can't be reached right now."
        CallEndReason.ANSWERED_ELSEWHERE -> "Someone else answered."
        CallEndReason.REFUSED -> "The backend refused the call."
        CallEndReason.ENDED_BY_SERVER -> "The backend ended the call."
        else -> "Call ended."
    }
    CallStatus.Idle -> connection.error?.message ?: when {
        connection.state == ConnectionState.RECONNECTING -> "Reconnecting to ${DemoProviders.selected.name}… A call made now waits for it."
        connection.connecting -> "Connecting to ${DemoProviders.selected.name}…"
        connection.ready -> "Ready to call your test partner."
        else -> "Connect both devices to start."
    }
}

/**
 * The call header's subtitle for [phase]. [seconds]: the call's clock, from `rememberCallSeconds`.
 * [peer]: what the other phone said: ringing, reconnecting, or on hold for a phone call.
 * [onHold]: this phone is on a phone call, so the call is on hold.
 */
internal fun phaseText(phase: CallPhase, seconds: Int, peer: PeerStatus = PeerStatus.NONE, onHold: Boolean = false) = when (phase) {
    CallPhase.PREPARING -> "Preparing call…"
    CallPhase.OUTGOING -> if (peer == PeerStatus.RINGING) "Ringing…" else "Calling…"
    CallPhase.INCOMING -> "Incoming audio call"
    CallPhase.CONNECTING -> "Connecting audio…"
    CallPhase.RECONNECTING -> "${if (peer == PeerStatus.RECONNECTING) "Waiting for the other person…" else "Reconnecting…"} · ${clock(seconds)}"
    CallPhase.IN_CALL -> "${clock(seconds)} · ${when { onHold -> "on hold: you're on a phone call"; peer == PeerStatus.ON_HOLD -> "on hold: they're on a phone call"; else -> "in call" }}"
}

/** mm:ss. */
internal fun clock(seconds: Int) = "${(seconds / 60).toString().padStart(2, '0')}:${(seconds % 60).toString().padStart(2, '0')}"

/** What a value means: good, informative, a warning, bad or neutral. The UI theme picks its colours. */
internal enum class Tone { GOOD, INFO, WARN, BAD, NEUTRAL }
