package com.lokalapps.sdk.calling.demo.controller

/**
 * Tells a call of this session from one that the app saw before the last connect or disconnect. A call ended by a
 * disconnect sends its summary after it, at no set moment, so the summary bar asks here before it shows one.
 * It goes by call ID, not by time: the phone's clock can be changed during a call.
 */
internal class SessionStart {
    private val seen = mutableSetOf<String>()
    private val earlier = mutableSetOf<String>()

    /** The app saw this call: it became the current call, or sent an event. */
    fun saw(callId: String) { seen += callId }

    /** A connect or a disconnect: every call seen up to now is an earlier session's. */
    fun restart() { earlier += seen; seen.clear() }

    /** Whether the call is this session's. */
    fun has(callId: String) = callId !in earlier
}
