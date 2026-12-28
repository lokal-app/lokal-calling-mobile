package com.lokalapps.sdk.calling.demo.backend

import com.lokalapps.sdk.calling.CallEndReason
import com.lokalapps.sdk.calling.CallStatus
import com.lokalapps.sdk.calling.CallingErrorCode
import com.lokalapps.sdk.calling.CallingProvider
import kotlin.random.Random

/** How the demo's backend picks the provider for each call. A real backend decides this; the SDK never does. */
sealed interface CallRouting {
    /** Every call on [provider]. */
    data class Only(val provider: CallingProvider) : CallRouting

    /** An A/B split: [agoraPercent] of calls on Agora, 0 to 100, and the rest on Stream. */
    data class Split(val agoraPercent: Int) : CallRouting
}

/** The routing in a few words, for the screens and the timeline. */
internal val CallRouting.label: String get() = when (this) {
    is CallRouting.Only -> "${provider.code} only"
    is CallRouting.Split -> "split: $agoraPercent% agora, ${100 - agoraPercent}% stream"
}

/** A call the caller's phone saw finish: whether it ever connected, and how it ended. */
internal data class FinishedCall(val callId: String, val connected: Boolean, val status: CallStatus)

/**
 * The part of a backend that picks a call's provider, and makes the backup call when one fails. A call belongs to
 * one provider for its whole life, so a backup is a new call with a new call ID. Main thread only.
 */
internal class CallRouter(
    var routing: CallRouting = CallRouting.Only(CallingProvider.AGORA),
    /** Whether a call that fails on its provider is made again, as a new call, on the other one. */
    var backup: Boolean = false,
    /** A number from 0 to 99 for each split call. */
    private val roll: () -> Int = { Random.nextInt(100) },
) {
    private class Attempt(val provider: CallingProvider, val isBackup: Boolean)

    /** The latest calls this backend made, by call ID. */
    private val attempts = linkedMapOf<String, Attempt>()

    /** The provider for the new call [callId]. */
    fun newCall(callId: String): CallingProvider {
        val provider = when (val routing = routing) {
            is CallRouting.Only -> routing.provider
            is CallRouting.Split -> if (roll() < routing.agoraPercent) CallingProvider.AGORA else CallingProvider.STREAM
        }
        remember(callId, Attempt(provider, isBackup = false))
        return provider
    }

    /**
     * The provider for [newCallId], the backup of the call that [finished], or null when it gets none. Only a call
     * this backend made, that failed before it connected, with backup on. A backup call gets no backup of its own.
     */
    fun backupCall(finished: FinishedCall, newCallId: String): CallingProvider? {
        if (!backup) return null
        val failed = attempts[finished.callId] ?: return null
        if (failed.isBackup || finished.connected || !failedOnProvider(finished.status)) return null
        require(newCallId != finished.callId) { "A backup call needs a new call ID." }
        val other = CallingProvider.entries.first { it != failed.provider }
        remember(newCallId, Attempt(other, isBackup = true))
        return other
    }

    private fun remember(callId: String, attempt: Attempt) {
        attempts[callId] = attempt
        if (attempts.size > REMEMBERED_CALLS) attempts.remove(attempts.keys.first())
    }

    private companion object {
        const val REMEMBERED_CALLS = 20

        /** Failures another provider may not have. The phone's own, such as a refused microphone, aren't here. */
        val PROVIDER_FAILURES = setOf(
            CallingErrorCode.PROVIDER_FAILURE, CallingErrorCode.PROVIDER_UNAVAILABLE, CallingErrorCode.UNSUPPORTED_PROVIDER,
            CallingErrorCode.CONNECTION_LOST, CallingErrorCode.CREDENTIAL_FAILURE, CallingErrorCode.TIMEOUT,
        )

        /** Whether the call ended because its provider let it down, not because of what either person did. */
        fun failedOnProvider(status: CallStatus): Boolean = when (status) {
            is CallStatus.Failed -> status.error.code in PROVIDER_FAILURES
            // The provider couldn't reach the other phone. The other provider may.
            is CallStatus.Ended -> status.reason == CallEndReason.UNREACHABLE
            else -> false
        }
    }
}
