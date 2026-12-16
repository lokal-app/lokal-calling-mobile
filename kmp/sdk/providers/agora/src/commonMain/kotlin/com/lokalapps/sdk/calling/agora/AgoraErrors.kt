package com.lokalapps.sdk.calling.agora

import com.lokalapps.sdk.calling.CallingError
import com.lokalapps.sdk.calling.CallingErrorCode
import com.lokalapps.sdk.calling.agora.common.reportUnexpected
import com.lokalapps.sdk.core.logging.Log
import kotlin.concurrent.Volatile

/**
 * Turns Agora's numeric codes into SDK errors, keeping Agora's code as `providerCode`.
 * A wrong or expired token becomes CREDENTIAL_FAILURE, so the app knows to fetch fresh data and connect again.
 * The numbers are the same on Android and iOS.
 */
internal object AgoraErrors {
    // Signaling login errors.
    private const val SIGNALING_INVALID_TOKEN = -10005
    private const val SIGNALING_TOKEN_EXPIRED = -10009
    /** The same refusals at sign-in: invalid App ID (-10003), invalid user ID (-10006), rejected (-10012), not authorized (-10015), wrong App ID (-10016), Signaling not enabled (-10022). */
    private val SIGNALING_REFUSED = setOf(-10003, -10006, -10012, -10015, -10016, -10022)
    // Why the signaling link failed.
    private const val LINK_INVALID_TOKEN = 16
    private const val LINK_TOKEN_EXPIRED = 17
    private const val LINK_SAME_USER_SIGNED_IN = 27
    private const val LINK_REMOVED_BY_SERVER = 28
    /** Agora refused this app or user: not authorized (4), login rejected (5), wrong App ID (18), invalid user ID (20), Signaling not enabled (33). */
    private val LINK_REFUSED = setOf(4, 5, 18, 20, 33)
    // Signaling message errors.
    /** The link is down, so Agora refuses the message at once (RtmErrorCode.NOT_CONNECTED). It doesn't queue it. */
    private const val SIGNALING_NOT_CONNECTED = -10025
    private const val SIGNALING_PUBLISH_TIMEOUT = -11026
    private const val SIGNALING_RECEIVER_OFFLINE = -11033
    // Why the audio connection failed.
    private const val AUDIO_INVALID_TOKEN = 8
    private const val AUDIO_TOKEN_EXPIRED = 9
    /**
     * Audio SDK errors that mean the call can never join: refused, a bad App ID, channel or account, or banned.
     * Others are only logged: a dropped connection (111, 112) has the call's reconnect window, and a dead call is
     * ended by that window, the media timer or a FAILED connection state.
     */
    private val AUDIO_ERRORS_THAT_END_THE_CALL = setOf(17, 101, 102, 121, 123, 134)
    // Why local audio capture failed.
    private const val LOCAL_AUDIO_NO_PERMISSION = 2
    private const val LOCAL_AUDIO_DEVICE_BUSY = 3
    private const val LOCAL_AUDIO_INTERRUPTED = 8

    fun signalingLoginFailed(code: Int): CallingError = when (code) {
        SIGNALING_INVALID_TOKEN, SIGNALING_TOKEN_EXPIRED -> tokenError("Signaling", code)
        in SIGNALING_REFUSED -> refused(code)
        else -> CallingError(CallingErrorCode.PROVIDER_FAILURE, "Signaling sign-in failed.", code.toString())
    }

    fun signalingLinkFailed(reason: Int): CallingError = when (reason) {
        LINK_INVALID_TOKEN, LINK_TOKEN_EXPIRED -> tokenError("Signaling", reason)
        LINK_SAME_USER_SIGNED_IN -> CallingError(CallingErrorCode.SIGNED_IN_ELSEWHERE, "Signed in on another device.", reason.toString())
        LINK_REMOVED_BY_SERVER -> CallingError(CallingErrorCode.CONNECTION_LOST, "Removed by the Agora server.", reason.toString())
        in LINK_REFUSED -> refused(reason)
        else -> CallingError(CallingErrorCode.CONNECTION_LOST, "Signaling disconnected.", reason.toString())
    }

    fun audioConnectionFailed(reason: Int): CallingError =
        if (reason == AUDIO_INVALID_TOKEN || reason == AUDIO_TOKEN_EXPIRED) tokenError("Audio", reason)
        else CallingError(CallingErrorCode.PROVIDER_FAILURE, "Audio connection failed ($reason).", reason.toString())

    /**
     * Local audio capture stopped. No microphone permission becomes PERMISSION_REQUIRED.
     * A microphone held or interrupted by something else, such as a phone call, becomes PROVIDER_BUSY.
     */
    fun localAudioFailed(reason: Int): CallingError = when (reason) {
        LOCAL_AUDIO_NO_PERMISSION -> CallingError(CallingErrorCode.PERMISSION_REQUIRED, "Microphone permission is required.", reason.toString())
        LOCAL_AUDIO_DEVICE_BUSY, LOCAL_AUDIO_INTERRUPTED ->
            CallingError(CallingErrorCode.PROVIDER_BUSY, "The microphone is in use by another app or call.", reason.toString())
        else -> audioFailed("Microphone/audio capture failed ($reason).", reason.toString())
    }

    /** Whether local audio stopped for [reason] comes back by itself: Agora resumes it once the microphone is free. */
    fun microphoneRecovers(reason: Int): Boolean = reason == LOCAL_AUDIO_DEVICE_BUSY || reason == LOCAL_AUDIO_INTERRUPTED

    /** The error an audio SDK error [code] ends the call with, or null when it's only logged. */
    fun audioError(code: Int): CallingError? = when (code) {
        // Some SDK builds still use the legacy callback instead of FAILED with reason 8.
        110 -> tokenError("Audio", code)
        in AUDIO_ERRORS_THAT_END_THE_CALL -> audioFailed("Audio SDK error $code.", code.toString())
        else -> null
    }

    /** Audio error codes already reported in this app run. */
    @Volatile private var reportedAudioCodes = emptySet<Int>()

    /**
     * An audio error [code] the SDK doesn't end calls for. Logged each time, and reported once per code per app run,
     * to learn which ones phones see: Agora may repeat one many times during a call.
     */
    fun ignoredAudioError(code: Int, callId: String?) {
        Log.w { "Agora audio error $code, logged only: callId=$callId" }
        if (code in reportedAudioCodes) return
        reportedAudioCodes = reportedAudioCodes + code
        reportUnexpected("agora_audio_error", mapOf("error_code" to code.toString(), "call_id" to callId.orEmpty())) {
            "Agora reported audio error $code, which the SDK doesn't end calls for: callId=$callId"
        }
    }

    /** Any other audio failure: PROVIDER_FAILURE, with Agora's code when there is one. */
    fun audioFailed(message: String, providerCode: String? = null) = CallingError(CallingErrorCode.PROVIDER_FAILURE, message, providerCode)

    /** A message couldn't be delivered because the other user isn't signed in to Agora. */
    fun receiverOffline(error: CallingError): Boolean = error.providerCode == SIGNALING_RECEIVER_OFFLINE.toString()

    /** Agora refused a message because its link was down. */
    fun notConnected(error: CallingError): Boolean = error.providerCode == SIGNALING_NOT_CONNECTED.toString()

    /** Agora got no delivery report for a message in time. */
    fun publishTimedOut(error: CallingError): Boolean = error.providerCode == SIGNALING_PUBLISH_TIMEOUT.toString()

    /** Any other signaling failure: PROVIDER_FAILURE, with Agora's code when there is one. */
    fun signalingFailed(message: String, providerCode: String? = null) = CallingError(CallingErrorCode.PROVIDER_FAILURE, message, providerCode)

    /** Trying again with the same setup fails the same way, so the SDK doesn't reconnect by itself. */
    private fun refused(code: Int) = CallingError(CallingErrorCode.INVALID_CONFIGURATION,
        "Agora refused the sign-in ($code): check the App ID, the user ID, and that Signaling is enabled.", code.toString())

    private fun tokenError(what: String, code: Int) =
        CallingError(CallingErrorCode.CREDENTIAL_FAILURE, "$what token is invalid or expired.", code.toString())
}
