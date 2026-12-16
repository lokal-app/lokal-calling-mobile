package com.lokalapps.sdk.calling.internal.runtime

import com.lokalapps.sdk.calling.*
import com.lokalapps.sdk.core.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.concurrent.Volatile

/**
 * The app's [CallStepHandler], asked when the user accepts. With [CallStepMode.PARALLEL] it runs alongside the
 * provider's answer; with [CallStepMode.SEQUENTIAL] the provider answers only after GO. STOP ends the call as REFUSED;
 * a throw, or no answer in time, fails it. After GO, a call that ends before it connects is reported as NOT_CONNECTED.
 */
internal class AcceptCheck(private val scope: CoroutineScope) {
    @Volatile var handler: CallStepHandler? = null

    /** Whether accepting a call with [settings] waits for the handler. */
    fun waits(settings: CallingSettings) = handler != null && settings.callStepMode == CallStepMode.SEQUENTIAL

    /** The user accepted [call]: asks the handler, if one is set. A call waiting for it is answered after GO. */
    fun accepted(call: RuntimeCall, timeoutMillis: Long) {
        val check = handler
        if (check == null) {
            // The handler was removed after the call started waiting for it: answer as if it had said GO.
            if (call.waitingForCheck) scope.launch { call.answerAfterCheck() }
            return
        }
        scope.launch {
            Log.i { "Asking the app's accept check: callId=${call.callId}" }
            val answer = try {
                withTimeout(timeoutMillis) { check.onStep(CallStep(call.context, CallStep.Kind.ACCEPT)) }
            } catch (_: TimeoutCancellationException) {
                Log.w { "The accept check didn't answer within ${timeoutMillis}ms; failing the call: callId=${call.callId}" }
                call.failAs(CallingError(CallingErrorCode.TIMEOUT, "The accept check didn't answer within ${timeoutMillis}ms."))
                return@launch
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w { "The accept check threw; failing the call: callId=${call.callId}, error=$e" }
                call.failAs(CallingError(CallingErrorCode.PROVIDER_FAILURE, "The accept check failed: $e"))
                return@launch
            }
            Log.i { "The accept check answered $answer: callId=${call.callId}" }
            when (answer) {
                StepAnswer.STOP -> call.endAs(CallEndReason.REFUSED)
                StepAnswer.GO -> {
                    call.answerAfterCheck()
                    reportIfNeverConnected(check, call, timeoutMillis)
                }
            }
        }
    }

    /** After GO: waits for [call] to end, and tells the handler if it never connected. */
    private suspend fun reportIfNeverConnected(check: CallStepHandler, call: RuntimeCall, timeoutMillis: Long) {
        val end = call.state.first { it.status !is CallStatus.Ongoing }.status
        if (call.connected) return
        val step = CallStep(call.context, CallStep.Kind.NOT_CONNECTED, (end as? CallStatus.Ended)?.reason, (end as? CallStatus.Failed)?.error)
        Log.i { "The accepted call never connected; telling the app's check: callId=${call.callId}, reason=${step.reason}, error=${step.error}" }
        try {
            withTimeout(timeoutMillis) { check.onStep(step) }
        } catch (_: TimeoutCancellationException) {
            Log.w { "The step check didn't answer NOT_CONNECTED within ${timeoutMillis}ms: callId=${call.callId}" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w { "The step check threw on NOT_CONNECTED: callId=${call.callId}, error=$e" }
        }
    }
}
