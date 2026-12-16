package com.lokalapps.sdk.calling.internal.ringing

import platform.CallKit.CXCall
import platform.CallKit.CXCallObserver
import platform.CallKit.CXCallObserverDelegateProtocol
import platform.darwin.NSObject

/** Native calls remain ours after an app-side handoff, until CallKit confirms they ended. */
internal class CallKitOwnership : NSObject(), CXCallObserverDelegateProtocol {
    private val calls = mutableSetOf<String>()
    private val observer by lazy { CXCallObserver().also { it.setDelegate(this, null) } }

    fun reported(uuid: String) {
        observer
        calls += uuid
    }

    fun owns(uuid: String): Boolean = uuid in calls
    fun ended(uuid: String) { calls -= uuid }
    fun reset() { calls.clear() }

    override fun callObserver(callObserver: CXCallObserver, callChanged: CXCall) {
        if (callChanged.hasEnded) ended(callChanged.UUID.UUIDString)
    }
}
