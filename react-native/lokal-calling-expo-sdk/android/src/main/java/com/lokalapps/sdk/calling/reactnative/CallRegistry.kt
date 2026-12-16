package com.lokalapps.sdk.calling.reactnative

import com.lokalapps.sdk.calling.CallHandle
import com.lokalapps.sdk.calling.CallingError
import com.lokalapps.sdk.calling.CallingErrorCode
import com.lokalapps.sdk.calling.CommandResult
import com.lokalapps.sdk.calling.LokalCallingSdk
import com.lokalapps.sdk.core.reactnative.objects.JsObjects
import expo.modules.kotlin.records.Record
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch

internal const val CALL_STATE_CHANGE_EVENT = "onCallStateChange"
internal const val CALLER_CHANGE_EVENT = "onCallerChange"
internal const val CALL_RELEASED_EVENT = "onCallReleased"

/**
 * The calls JS knows, by handle ID, in Core's [JsObjects]. While a call is live, its state and caller go to JS as
 * events. Once it has ended and it's no longer [LokalCallingSdk.currentCall], the registry lets it go, and tells JS to
 * drop its object.
 */
internal class CallRegistry(private val scope: CoroutineScope, private val send: (event: String, body: Record) -> Unit) {
    private val lock = Any()
    private val handles = JsObjects<CallHandle>()
    /** Calls that ended, waiting to stop being the current call. */
    private val finished = HashSet<String>()

    init {
        scope.launch { LokalCallingSdk.currentCall.collect { releaseFinished() } }
    }

    /** The handle as JS first gets it, registered on first sight. */
    fun record(handle: CallHandle): CallHandleRecord = CallHandleRecord().also { record ->
        record.id = handles.id(handle) { id -> watch(id, handle) }
        record.context = handle.context.toBridgeRecord()
        record.state = handle.state.value.toBridgeRecord()
        record.caller = handle.caller.value.toBridgeRecord()
    }

    /** Null once the call has ended and the registry let it go. */
    fun get(id: String): CallHandle? = handles.get(id)

    /** A command on a call the registry let go: it ended, so the command can't apply, as the SDK says for any ended call. */
    fun released(id: String): CommandResult =
        CommandResult.Rejected(CallingError(CallingErrorCode.INVALID_STATE, "The call has ended, and its handle $id was released."))

    private fun watch(id: String, handle: CallHandle) {
        val caller = scope.launch {
            handle.caller.collect { caller ->
                send(CALLER_CHANGE_EVENT, CallerChangeRecord().also { it.handle = id; it.caller = caller.toBridgeRecord() })
            }
        }
        scope.launch {
            handle.state.transformWhile { state -> emit(state); !state.status.isFinished }.collect { state ->
                send(CALL_STATE_CHANGE_EVENT, CallStateChangeRecord().also { it.handle = id; it.state = state.toBridgeRecord() })
            }
            caller.cancel()
            synchronized(lock) { finished += id }
            releaseFinished()
        }
    }

    private fun releaseFinished() {
        val released = synchronized(lock) {
            val current = LokalCallingSdk.currentCall.value
            finished.filter { handles.get(it) !== current }.onEach { id ->
                finished -= id
                handles.release(id)
            }
        }
        released.forEach { id -> send(CALL_RELEASED_EVENT, CallReleasedRecord().also { it.handle = id }) }
    }
}
