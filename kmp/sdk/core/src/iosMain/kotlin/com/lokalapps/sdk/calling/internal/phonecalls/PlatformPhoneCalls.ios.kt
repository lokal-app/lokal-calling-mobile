package com.lokalapps.sdk.calling.internal.phonecalls

import com.lokalapps.sdk.calling.internal.ringing.*
import com.lokalapps.sdk.core.logging.Log

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import platform.CallKit.CXCall
import platform.CallKit.CXCallObserver
import platform.CallKit.CXCallObserverDelegateProtocol
import platform.darwin.NSObject

internal actual val platformPhoneCalls: PhoneCalls get() = IosPhoneCalls

/**
 * CallKit sees mobile calls and other apps' CallKit calls, such as WhatsApp's, ringing or in progress.
 * Needs no permission. Skips the calls this SDK shows through CallKit.
 */
private object IosPhoneCalls : PhoneCalls {
    private val observer by lazy { CXCallObserver() }

    // CallKit leaves out the SDK's own calls, so a call that just ended here never counts.
    override fun active(ownAudioEnding: Boolean): Boolean = others(observer).any { !it.hasEnded }

    // CallKit says so itself, whatever the SDK's call does.
    override fun answered(held: StateFlow<Boolean>): Flow<Boolean> = callbackFlow {
        val watcher = CallWatcher { trySend(answered(it)) }
        trySend(answered(watcher.observer))
        // Also keeps the watcher alive while collected: its observer holds it weakly.
        awaitClose { watcher.stop() }
    }.distinctUntilChanged()

    private fun answered(observer: CXCallObserver): Boolean = others(observer).any { it.hasConnected && !it.hasEnded }

    private fun others(observer: CXCallObserver): List<CXCall> =
        observer.calls.filterIsInstance<CXCall>().filter { !IosIncomingCallAlerts.owns(it.UUID) }
}

/** An observer of its own, whose delegate CallKit tells about each call change, on the main queue. An observer has one delegate. */
private class CallWatcher(private val changed: (CXCallObserver) -> Unit) : NSObject(), CXCallObserverDelegateProtocol {
    val observer = CXCallObserver().also { it.setDelegate(this, null) }
    override fun callObserver(callObserver: CXCallObserver, callChanged: CXCall) {
        Log.d { "Native phone call changed: uuid=${callChanged.UUID.UUIDString}, owned=${IosIncomingCallAlerts.owns(callChanged.UUID)}, connected=${callChanged.hasConnected}, ended=${callChanged.hasEnded}" }
        changed(callObserver)
    }
    fun stop() = observer.setDelegate(null, null)
}
