package com.lokalapps.sdk.calling.internal.runtime

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.calling.internal.phonecalls.*
import com.lokalapps.sdk.core.logging.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.transformWhile

/**
 * The calls outside this SDK, a phone call or another app's: whether one holds the phone, and holding the SDK's own
 * call while the user is on one. [elapsedMillis] is the monotonic clock.
 */
internal class OtherCalls(private val phoneCalls: PhoneCalls, private val elapsedMillis: () -> Long) {
    /** When a call last ended here. Its audio may still be recording for a moment after. */
    private var ownCallEndedAt: Long? = null

    /** A call of the SDK's own just ended. */
    fun ownCallEnded() { ownCallEndedAt = elapsedMillis() }

    /** Whether a call outside this SDK holds the phone. Right after a call here, its own audio may still be recording. */
    fun active(): Boolean {
        val ended = ownCallEndedAt
        return phoneCalls.active(ownAudioEnding = ended != null && elapsedMillis() - ended < OWN_AUDIO_ENDING_MILLIS)
    }

    /**
     * Holds [call] while the user is on another answered call, a phone call or another app's, and resumes it after,
     * so taking one doesn't end it. Watches until the call ends. No time limit: either side can still hang up.
     */
    suspend fun holdDuring(call: RuntimeCall, providerCall: ProviderCall) {
        val held = MutableStateFlow(false)
        // What the watcher is told: the call's microphone is off. A provider that records while held keeps it on.
        val microphoneOff = MutableStateFlow(false)
        call.state.combine(phoneCalls.answered(microphoneOff)) { state, answered -> state to answered }
            // Stops once the call ends, which also stops watching other calls.
            .transformWhile { (state, answered) ->
                val phase = (state.status as? CallStatus.Ongoing)?.phase ?: return@transformWhile false
                emit((phase == CallPhase.IN_CALL || phase == CallPhase.RECONNECTING) && answered)
                true
            }
            .distinctUntilChanged()
            // Stops too if the provider can't hold the call.
            .takeWhile { onPhone ->
                if (onPhone == held.value) return@takeWhile true
                Log.i { "${if (onPhone) "Another call was answered; holding" else "The other call ended; resuming"} the call: callId=${call.callId}" }
                val result = call.hold(onPhone)
                if (result is CommandResult.Accepted) {
                    held.value = onPhone
                    microphoneOff.value = onPhone && !providerCall.recordsWhileOnHold
                }
                else Log.w { "The provider couldn't hold the call; it carries on: callId=${call.callId}, result=$result" }
                result is CommandResult.Accepted
            }
            .collect()
    }
}

/** How long after a call ends here its audio may still be recording. Agora's engine takes about 250 ms to release. */
private const val OWN_AUDIO_ENDING_MILLIS = 2_000L
