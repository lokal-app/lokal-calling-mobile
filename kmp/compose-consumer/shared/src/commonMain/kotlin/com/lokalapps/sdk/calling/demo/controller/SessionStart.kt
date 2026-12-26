package com.lokalapps.sdk.calling.demo.controller

/**
 * Tells a call of this session from one that began before the last connect or disconnect. A call ended by a
 * disconnect sends its summary after it, at no set moment, so the summary bar asks here before it shows one.
 */
internal class SessionStart(private val now: () -> Long) {
    private var at = Long.MIN_VALUE

    /** A connect or a disconnect: every call begun up to now is the old session's. */
    fun restart() { at = now() }

    /** Whether a call that began at [callStartedAt], by the phone's clock, is this session's. */
    fun has(callStartedAt: Long) = callStartedAt > at
}
